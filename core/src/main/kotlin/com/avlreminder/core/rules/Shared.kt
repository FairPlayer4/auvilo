package com.avlreminder.core.rules

import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** A checklist point as both persons see it; [id] is the same on both phones. */
data class SharedItem(val id: String, val title: String)

/** A shared occurrence is done: when, and whether only the minimum. */
data class SharedDone(val at: Instant, val minimum: Boolean = false)

/**
 * The shared part of a reminder as it is on this phone (design.md 18): what has to be done when,
 * and what this person did. Occurrences are named by their termin ([Shared.termin]).
 */
data class SharedReminder(
    val title: String,
    val why: String?,
    val schedule: Schedule,
    val items: List<SharedItem> = emptyList(),
    /** Only what this person did; never what the other one did. */
    val done: Map<LocalDateTime, SharedDone> = emptyMap(),
    /** Points done per termin, whoever did them. */
    val itemsDone: Map<LocalDateTime, Map<String, Instant>> = emptyMap(),
)

/** [state] with what is needed to tell "taken back" from "no longer known here". */
data class SharedLocal(
    val state: SharedReminder,
    /** The termins with an occurrence on this phone. */
    val known: Set<LocalDateTime>,
    val open: LocalDateTime?,
    val openId: Long?,
)

/** What the other phone put together with ours; null fields could not be read and change nothing. */
data class SharedRemote(
    val title: String? = null,
    /** Empty: there is no "Warum". */
    val why: String? = null,
    val schedule: Schedule? = null,
    val items: List<SharedItem> = emptyList(),
    /** Done by the other person, by termin. */
    val done: Map<LocalDateTime, SharedDone> = emptyMap(),
    /** Termins that were done and taken back. */
    val cleared: Set<LocalDateTime> = emptySet(),
    val itemsDone: Map<LocalDateTime, Map<String, Instant>> = emptyMap(),
)

/** One change of this phone that the other one has to learn. */
sealed interface SharedChange {
    data class Title(val text: String) : SharedChange
    data class Why(val text: String?) : SharedChange
    data class Takt(val schedule: Schedule) : SharedChange
    data class Item(val item: SharedItem, val position: Int) : SharedChange
    data class ItemGone(val id: String) : SharedChange
    data class Done(val termin: LocalDateTime, val done: SharedDone) : SharedChange
    data class NotDone(val termin: LocalDateTime) : SharedChange
    data class ItemDone(val termin: LocalDateTime, val id: String, val at: Instant) : SharedChange
    data class ItemNotDone(val termin: LocalDateTime, val id: String) : SharedChange
}

/** Rules of a shared reminder (design.md 18). */
object Shared {
    /** Occurrences older than this are not compared any more. */
    const val KEEP_DAYS = 60L

    /** So far the other phone's clock may be ahead for its completion to be waited for. */
    private val CLOCK_AHEAD = Duration.ofDays(1)

    /** At most so many resolved occurrences are compared: [KEEP_DAYS] with the most times a day. */
    const val KEEP_COUNT = KEEP_DAYS.toInt() * Validation.MAX_TIMES

    /** So long before a shared termin the phone asks whether the other person did it already. */
    val FETCH_BEFORE: Duration = Duration.ofMinutes(10)

    /**
     * Why [reminder] cannot be shared; null if it can. KRITISCH: places are private, so a reminder
     * with a place never leaves the phone (E-B3d-1).
     */
    fun problem(reminder: Reminder, hasOpen: Boolean): String? = when {
        reminder.arrival != null || reminder.schedule == Schedule.OnArrival -> "Reminder mit Ort lassen sich nicht teilen, denn Orte bleiben privat."
        reminder.prepFor != null -> "Aufgaben zur Vorbereitung lassen sich nicht teilen."
        !reminder.active -> "Pausierte Reminder lassen sich nicht teilen."
        !hasOpen -> "Dieser Reminder hat keinen Termin mehr."
        else -> null
    }

    /**
     * The name of [occurrence] on both phones: its planned local time; for a deadline the deadline,
     * because the windows ring at different times.
     */
    fun termin(schedule: Schedule, occurrence: Occurrence, zone: ZoneId): LocalDateTime =
        if (schedule is Schedule.Deadline) schedule.due.truncatedTo(ChronoUnit.MINUTES)
        else occurrence.dueAt.atZone(zone).toLocalDateTime().truncatedTo(ChronoUnit.MINUTES)

    /** The point's id for the other phone; a new one has none yet and gets it before it is sent. */
    fun idOf(item: ChecklistItem): String = item.sharedId ?: "neu-${item.id}"

    /** The shared part of [reminder]. [occurrences]: the open one and the last resolved ones. */
    fun local(reminder: Reminder, occurrences: List<Occurrence>, itemsDone: List<ItemDone>, now: Instant, zone: ZoneId): SharedLocal {
        val from = now.minus(Duration.ofDays(KEEP_DAYS))
        // The newest occurrence stands for its termin: a one-off moved away and back has two.
        val newest = compareBy<Occurrence>({ it.isOpen }, { it.resolvedAt ?: Instant.MIN }, { it.id })
        val open = occurrences.filter { it.isOpen }.minByOrNull { it.id }
        // Several windows of one deadline share its termin; an older deadline has none any more.
        val candidates = if (reminder.schedule is Schedule.Deadline) listOfNotNull(occurrences.maxWithOrNull(newest)) else occurrences
        val byTermin = candidates.filter { it.isOpen || it.dueAt >= from }
            .groupBy { termin(reminder.schedule, it, zone) }.mapValues { (_, list) -> list.maxWith(newest) }
        val ids = reminder.checklist.associate { it.id to idOf(it) }
        val done = itemsDone.groupBy { it.occurrenceId }
        return SharedLocal(
            SharedReminder(
                title = reminder.title, why = reminder.why, schedule = reminder.schedule,
                items = reminder.checklist.map { SharedItem(idOf(it), it.title) },
                // The proof stays private: without it the other person just sees "erledigt".
                done = byTermin.filterValues { it.isOwnDone }.mapValues { (_, o) ->
                    SharedDone(o.firstProgressAt ?: o.resolvedAt!!, minimum = o.resolution == Resolution.MINIMUM)
                },
                itemsDone = byTermin.mapValues { (_, o) ->
                    done[o.id].orEmpty().mapNotNull { d -> ids[d.itemId]?.let { it to d.doneAt } }.toMap()
                }.filterValues { it.isNotEmpty() },
            ),
            known = byTermin.keys, open = open?.let { termin(reminder.schedule, it, zone) }, openId = open?.id,
        )
    }

    /**
     * What changed here since [base] (null: nothing sent yet), to be sent to the other phone.
     *
     * KRITISCH: "Done" is taken back only if this phone knows the termin as open again – not
     * because it grew old, or the reminder was moved. Otherwise the other phone would ring again
     * for something that is done.
     */
    fun changes(base: SharedReminder?, local: SharedLocal): List<SharedChange> = buildList {
        val now = local.state
        if (base?.title != now.title) add(SharedChange.Title(now.title))
        if (base == null || base.why.orEmpty() != now.why.orEmpty()) add(SharedChange.Why(now.why))
        if (base?.schedule != now.schedule && now.schedule != Schedule.OnArrival) add(SharedChange.Takt(now.schedule))

        val before = base?.items.orEmpty()
        now.items.forEachIndexed { i, item -> if (before.getOrNull(i) != item) add(SharedChange.Item(item, i)) }
        val ids = now.items.map { it.id }.toSet()
        before.filter { it.id !in ids }.forEach { add(SharedChange.ItemGone(it.id)) }

        val doneBefore = base?.done.orEmpty()
        now.done.forEach { (termin, done) -> if (doneBefore[termin] != done) add(SharedChange.Done(termin, done)) }
        (doneBefore.keys - now.done.keys).filter { takenBack(it, local) }.forEach { add(SharedChange.NotDone(it)) }

        val itemsBefore = base?.itemsDone.orEmpty()
        now.itemsDone.forEach { (termin, items) ->
            items.forEach { (id, at) -> if (id !in itemsBefore[termin].orEmpty()) add(SharedChange.ItemDone(termin, id, at)) }
        }
        itemsBefore.filterKeys { takenBack(it, local) }.forEach { (termin, items) ->
            // With the point its progress is gone on both phones.
            (items.keys - now.itemsDone[termin].orEmpty().keys).filter { it in ids }.forEach { add(SharedChange.ItemNotDone(termin, it)) }
        }
    }

    /**
     * Known here, or after the open one: taking back an earlier occurrence removes the later ones
     * (done in advance). A one-off or a deadline has only one; a later termin is just the old time.
     */
    private fun takenBack(termin: LocalDateTime, local: SharedLocal): Boolean =
        termin in local.known ||
            (local.state.schedule !is Schedule.Once && local.state.schedule !is Schedule.Deadline && local.open != null && termin > local.open)

    /**
     * Which completion of the other person closes the open [occurrence] here: the one of the same
     * termin. "Nach Erledigung" counts from the completion, so the termins can drift apart (one
     * missed a day): there also one after which it would only be due later. [lastDoneAt]: what is
     * known already does not count again. KRITISCH: neither does a time that is still to come (the
     * other clock is ahead, or it is made up): it would close one termin after the other.
     */
    fun closing(schedule: Schedule, occurrence: Occurrence, done: Map<LocalDateTime, SharedDone>, lastDoneAt: Instant?, now: Instant, zone: ZoneId): Pair<LocalDateTime, SharedDone>? {
        val termin = termin(schedule, occurrence, zone)
        done[termin]?.let { return termin to it }
        if (schedule !is Schedule.AfterDone) return null
        return done.entries.filter { (_, d) ->
            val next = d.at.atZone(zone).toLocalDate().plusDays(schedule.intervalDays.toLong()).atTime(schedule.time).atZone(zone).toInstant()
            d.at <= now && (lastDoneAt == null || d.at > lastDoneAt) && next > occurrence.dueAt
        }.maxByOrNull { it.value.at }?.toPair()
    }

    /** A completion that counts later, once its time has come: the other clock is a little ahead. */
    fun laterDone(schedule: Schedule, done: Map<LocalDateTime, SharedDone>, now: Instant): Boolean =
        schedule is Schedule.AfterDone && done.values.any { it.at > now && it.at <= now.plus(CLOCK_AHEAD) }

    /**
     * The form shows the reminder as it was when it was opened ([shown]); the other person may have
     * changed it since ([now]). KRITISCH: only what was changed in the form ([edited]) counts, the
     * rest stays as it is now. Otherwise saving would undo the other person's change on both phones.
     */
    fun saved(shown: Reminder, edited: Reminder, now: Reminder): Reminder {
        val before = shown.checklist.associateBy { it.id }
        val current = now.checklist.associateBy { it.id }
        val kept = edited.checklist.mapNotNull { item ->
            when {
                // Written in the form, or changed there.
                item.id == 0L || item.title != before[item.id]?.title -> item
                else -> current[item.id]
            }
        }
        return edited.copy(
            title = if (edited.title == shown.title) now.title else edited.title,
            why = if (edited.why == shown.why) now.why else edited.why,
            schedule = if (edited.schedule == shown.schedule) now.schedule else edited.schedule,
            checklist = if (edited.checklist == shown.checklist) now.checklist else kept + now.checklist.filter { it.id !in before },
        )
    }

    /** The session or the proof screen is open: nothing closes it from outside (7.11 D7). */
    fun busy(occurrence: Occurrence, now: Instant): Boolean =
        occurrence.isRunning || (occurrence.state != OccurrenceState.PLANNED && occurrence.pausedUntil?.let { it > now } == true)

    /** When to ask next before one of the open [occurrences] of shared reminders; null: none ahead. */
    fun nextFetch(occurrences: List<Occurrence>, now: Instant): Instant? =
        occurrences.filter { it.state == OccurrenceState.PLANNED }.map { it.currentAt.minus(FETCH_BEFORE) }.filter { it > now }.minOrNull()

    /** The detail of the event of [Action.DoneByOther]; [terminOf] reads it back. */
    fun detail(termin: LocalDateTime): String = "${Resolution.BY_OTHER.name} $termin"

    fun terminOf(detail: String?): LocalDateTime? =
        detail?.takeIf { it.startsWith(Resolution.BY_OTHER.name + " ") }?.let { d -> runCatching { LocalDateTime.parse(d.substringAfter(' ')) }.getOrNull() }
}
