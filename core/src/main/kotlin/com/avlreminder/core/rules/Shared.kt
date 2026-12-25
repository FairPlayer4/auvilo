package com.avlreminder.core.rules

import com.avlreminder.core.model.AtTimes
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** A checklist point as both persons see it; [id] is the same on both phones. */
data class SharedItem(val id: String, val title: String)

/** A shared occurrence is done: when, and whether only the minimum. */
data class SharedDone(val at: Instant, val minimum: Boolean = false)

/**
 * The shared part of a reminder as it is on this phone (design.md 18): what has to be done when,
 * and what this person did. Occurrences are named by their [Termin].
 */
data class SharedReminder(
    val title: String,
    val why: String?,
    val schedule: Schedule,
    val items: List<SharedItem> = emptyList(),
    /** Only what this person did; never what the other one did. */
    val done: Map<Termin, SharedDone> = emptyMap(),
    /** Points this person ticked, per termin; never those of the other one. */
    val itemsDone: Map<Termin, Map<String, Instant>> = emptyMap(),
    /** For a one-off or a deadline: which round it is. */
    val round: Termin.Round? = null,
)

/** [state] with what is needed to tell "taken back" from "no longer known here". */
data class SharedLocal(
    val state: SharedReminder,
    /** The termins with an occurrence on this phone. */
    val known: Set<Termin>,
    val open: Termin?,
    val openId: Long?,
    /** Every termin from this day on that has an occurrence here is in [known]; earlier ones may just be too old. */
    val knownFrom: LocalDate = LocalDate.MIN,
)

/** What the other phone put together with ours; null fields could not be read and change nothing. */
data class SharedRemote(
    val title: String? = null,
    /** Empty: there is no "Warum". */
    val why: String? = null,
    val schedule: Schedule? = null,
    val items: List<SharedItem> = emptyList(),
    /** Done by the other person, by termin. */
    val done: Map<Termin, SharedDone> = emptyMap(),
    /** Termins the other person did and took back. */
    val cleared: Set<Termin> = emptySet(),
    /** Points the other person ticked. */
    val itemsDone: Map<Termin, Map<String, Instant>> = emptyMap(),
    /** The round that belongs to [schedule]. */
    val round: Termin.Round? = null,
    /** With [schedule]: the termin that was open over there; who accepts begins with it. */
    val from: Termin.Slot? = null,
)

/** All points of a list are done, by both persons together; [byMe]: the last one here. */
data class SharedListDone(val firstAt: Instant, val lastAt: Instant, val byMe: Boolean)

/** Not compared since [day]; [thisWeek]: its weekday alone says which one. */
data class SharedStalled(val day: LocalDate, val thisWeek: Boolean)

/** One change of this phone that the other one has to learn. */
sealed interface SharedChange {
    data class Title(val text: String) : SharedChange
    data class Why(val text: String?) : SharedChange

    /** [from]: the open termin, so that nobody accepts one that was done before sharing. */
    data class Takt(val schedule: Schedule, val round: Termin.Round? = null, val from: Termin.Slot? = null) : SharedChange
    data class Item(val item: SharedItem, val position: Int) : SharedChange
    data class ItemGone(val id: String) : SharedChange
    data class Done(val termin: Termin, val done: SharedDone) : SharedChange
    data class NotDone(val termin: Termin) : SharedChange
    data class ItemDone(val termin: Termin, val id: String, val at: Instant) : SharedChange
    data class ItemNotDone(val termin: Termin, val id: String) : SharedChange
}

/** Rules of a shared reminder (design.md 18). */
object Shared {
    /** Occurrences older than this are not compared any more. */
    const val KEEP_DAYS = 60L

    /** So far the other phone's clock may be ahead for its completion to be waited for. */
    private val CLOCK_AHEAD = Duration.ofDays(1)

    /** So long nothing is said about comparisons that do not work. */
    private val STALLED_AFTER = Duration.ofDays(1)

    /** So exactly the last comparison that worked is known. */
    private val SYNCED_EVERY = Duration.ofHours(1)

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
        // Ticks are compared per termin; those of a stock stay for good (F6).
        reminder.isStock -> STOCK
        reminder.schedule is Schedule.DayGoal -> DAY_GOAL
        !reminder.active -> "Pausierte Reminder lassen sich nicht teilen."
        !hasOpen -> "Dieser Reminder hat keinen Termin mehr."
        else -> null
    }

    /** A stock is not shared yet, and a shared reminder cannot become one (F6, 2026-12-24). */
    const val STOCK = "Checklisten als Vorrat lassen sich noch nicht teilen."

    /** Two phones would count on their own (7.37 F5, 2026-12-25). */
    const val DAY_GOAL = "Reminder mit Tagesziel lassen sich noch nicht teilen."

    /** What a reminder that is shared already cannot become; null if [reminder] is fine. */
    fun notWhileShared(reminder: Reminder): String? = when {
        reminder.isStock -> STOCK
        reminder.schedule is Schedule.DayGoal -> DAY_GOAL
        else -> null
    }

    /** The point's id for the other phone; a new one has none yet and gets it before it is sent. */
    fun idOf(item: ChecklistItem): String = item.sharedId ?: "neu-${item.id}"

    /**
     * The shared part of [reminder]. [occurrences]: the open one and the last resolved ones; those
     * without a name are from before sharing and stay out of it.
     */
    fun local(reminder: Reminder, occurrences: List<Occurrence>, itemsDone: List<ItemDone>, now: Instant): SharedLocal {
        val from = now.minus(Duration.ofDays(KEEP_DAYS))
        // The newest occurrence stands for its termin: the windows of a deadline share one, and a
        // time changed to later that day opens it again.
        val newest = compareBy<Occurrence>({ it.isOpen }, { it.resolvedAt ?: Instant.MIN }, { it.id })
        val open = occurrences.filter { it.isOpen }.minByOrNull { it.id }
        val byTermin = occurrences.filter { it.termin != null && (it.isOpen || it.dueAt >= from) }
            .groupBy { it.termin!! }.mapValues { (_, list) -> list.maxWith(newest) }
        val once = reminder.schedule is Schedule.Once || reminder.schedule is Schedule.Deadline
        val ids = reminder.checklist.associate { it.id to idOf(it) }
        val done = itemsDone.filter { !it.byOther }.groupBy { it.occurrenceId }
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
                round = if (once) occurrences.maxWithOrNull(newest)?.termin as? Termin.Round else null,
            ),
            known = byTermin.keys, open = open?.termin, openId = open?.id,
            // Two days more: the day of a termin is one of this phone's zone.
            knownFrom = from.atZone(ZoneOffset.UTC).toLocalDate().plusDays(2),
        )
    }

    /**
     * What counts as agreed when sharing begins (backend E-B3e-5): only the past. Texts, schedule,
     * points and the open termin with its ticks still differ from it, so they are sent.
     *
     * KRITISCH: when somebody did it before is nobody else's business, and the question before
     * sharing does not mention it.
     */
    fun beginning(local: SharedLocal): SharedReminder = SharedReminder(
        title = "", why = null, schedule = Schedule.OnArrival,
        done = local.state.done, itemsDone = local.state.itemsDone.filterKeys { it != local.open },
    )

    /**
     * [base] after the own operations [sent] that the log has since then (backend E-B3e-4): what is
     * in the log is sent, whether the server's answer arrived or not. Applied twice it is the same.
     */
    fun sent(base: SharedReminder, sent: List<SharedChange>): SharedReminder {
        val items = base.items.withIndex().associateTo(mutableMapOf()) { (i, item) -> item.id to (i to item) }
        var now = base
        for (c in sent) {
            now = when (c) {
                is SharedChange.Title -> now.copy(title = c.text)
                is SharedChange.Why -> now.copy(why = c.text)
                is SharedChange.Takt -> now.copy(schedule = c.schedule, round = c.round)
                is SharedChange.Item -> now.also { items[c.item.id] = c.position to c.item }
                is SharedChange.ItemGone -> now.also { items -= c.id }
                is SharedChange.Done -> now.copy(done = now.done + (c.termin to c.done))
                is SharedChange.NotDone -> now.copy(done = now.done - c.termin)
                is SharedChange.ItemDone -> now.ticks(c.termin) { it + (c.id to c.at) }
                is SharedChange.ItemNotDone -> now.ticks(c.termin) { it - c.id }
            }
        }
        return now.copy(items = items.values.sortedWith(compareBy({ it.first }, { it.second.id })).map { it.second })
    }

    private fun SharedReminder.ticks(termin: Termin, change: (Map<String, Instant>) -> Map<String, Instant>) =
        copy(itemsDone = (itemsDone + (termin to change(itemsDone[termin].orEmpty()))).filterValues { it.isNotEmpty() })

    /**
     * What changed here since [base] (null: nothing sent yet), to be sent to the other phone.
     *
     * KRITISCH: "Done" is taken back only if it is not done here any more – not because it grew
     * old. Otherwise the other phone would ring again for something that is done.
     */
    fun changes(base: SharedReminder?, local: SharedLocal): List<SharedChange> = buildList {
        val now = local.state
        if (base?.title != now.title) add(SharedChange.Title(now.title))
        if (base == null || base.why.orEmpty() != now.why.orEmpty()) add(SharedChange.Why(now.why))
        if ((base?.schedule != now.schedule || base.round != now.round) && now.schedule != Schedule.OnArrival) {
            add(SharedChange.Takt(now.schedule, now.round, local.open as? Termin.Slot))
        }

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
     * Known here, or gone: taking back an earlier occurrence removes the later ones (done in
     * advance), and one taken back moves on when its new time has passed that day.
     */
    private fun takenBack(termin: Termin, local: SharedLocal): Boolean =
        termin in local.known || when (termin) {
            is Termin.Slot -> termin.day >= local.knownFrom
            // Also if the earlier round is done again already: the later one will get its number again.
            is Termin.Round -> local.state.round != null && termin.number > local.state.round.number
        }

    /**
     * Which completion of the other person closes the open [occurrence] here (design.md 18.2):
     *  1. the one of the same termin;
     *  2. this one is postponed: one of a later day, at the latest the day it was postponed to;
     *  3. theirs was postponed: one of an earlier day that came when this one was due already.
     * 2 and 3 only with one time a day: with several, each time is its own.
     *
     * "Nach Erledigung" counts from the completion, so the termins can drift apart (one missed a
     * day): there also one after which it would only be due later. [lastDoneAt]: what is known
     * already does not count again.
     *
     * KRITISCH: a time that is still to come does not count (the other clock is ahead, or it is
     * made up): it would close one termin after the other.
     */
    fun closing(schedule: Schedule, occurrence: Occurrence, done: Map<Termin, SharedDone>, lastDoneAt: Instant?, now: Instant, zone: ZoneId): Pair<Termin, SharedDone>? {
        val termin = occurrence.termin ?: return null
        done[termin]?.let { return termin to it }
        if (schedule is Schedule.AfterDone) {
            return done.entries.filter { (_, d) ->
                val next = d.at.atZone(zone).toLocalDate().plusDays(schedule.intervalDays.toLong()).atTime(schedule.time).atZone(zone).toInstant()
                d.at <= now && (lastDoneAt == null || d.at > lastDoneAt) && next > occurrence.dueAt
            }.maxByOrNull { it.value.at }?.toPair()
        }
        val day = onceADay(schedule, termin) ?: return null
        val postponedTo = occurrence.currentAt.atZone(zone).toLocalDate()
        val days = done.entries.mapNotNull { (t, d) -> (t as? Termin.Slot)?.let { it to d } }
        return days.filter { (t, _) -> t.day > day && t.day <= postponedTo }.minByOrNull { it.first }
            ?: days.filter { (t, d) -> t.day < day && d.at >= occurrence.dueAt && d.at <= now }.maxByOrNull { it.second.at }
    }

    /** The day of [termin] with one time a day; null otherwise. */
    private fun onceADay(schedule: Schedule, termin: Termin): LocalDate? =
        (termin as? Termin.Slot)?.day.takeIf { schedule is AtTimes && !schedule.severalADay }

    /** A completion that counts for the open [occurrence] once its time has come: the other clock is a little ahead. */
    fun laterDone(schedule: Schedule, occurrence: Occurrence, done: Map<Termin, SharedDone>, now: Instant): Boolean {
        val day = occurrence.termin?.let { onceADay(schedule, it) }
        return done.any { (t, d) ->
            d.at > now && d.at <= now.plus(CLOCK_AHEAD) &&
                (schedule is Schedule.AfterDone || (day != null && t is Termin.Slot && t.day < day && d.at >= occurrence.dueAt))
        }
    }

    /**
     * How the points of a shared list came together (design.md 18.2): [mine] and [theirs] with the
     * time of each tick. Null while one of [items] is open. The person with the last tick did the
     * list; ticked by both, the first tick of a point counts.
     */
    fun listDone(items: Set<String>, mine: Map<String, Instant>, theirs: Map<String, Instant>): SharedListDone? {
        val first = items.associateWith { id -> listOfNotNull(mine[id], theirs[id]).minOrNull() ?: return null }
        val last = first.values.maxOrNull() ?: return null
        return SharedListDone(first.values.min(), last, byMe = first.any { (id, at) -> at == last && mine[id] == last })
    }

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

    /**
     * Since which day a share has not been compared; null as long as that is no reason to say
     * anything (backend E-B3e-8). [last]: the last comparison that worked. A shorter time would
     * report every flight.
     */
    fun stalledSince(last: Instant, now: Instant, zone: ZoneId): SharedStalled? =
        last.takeIf { it.plus(STALLED_AFTER) < now }?.atZone(zone)?.toLocalDate()?.let {
            SharedStalled(it, thisWeek = it > now.atZone(zone).toLocalDate().minusDays(7))
        }

    /** The session or the proof screen is open: nothing closes it from outside (7.11 D7). */
    fun busy(occurrence: Occurrence, now: Instant): Boolean =
        occurrence.isRunning || (occurrence.state != OccurrenceState.PLANNED && occurrence.pausedUntil?.let { it > now } == true)

    /** When to ask next before one of the open [occurrences] of shared reminders; null: none ahead. */
    fun nextFetch(occurrences: List<Occurrence>, now: Instant): Instant? =
        occurrences.filter { it.state == OccurrenceState.PLANNED }.map { it.currentAt.minus(FETCH_BEFORE) }.filter { it > now }.minOrNull()

    /**
     * Whether a comparison that worked without news is written down; [last]: the one known so far.
     * Not every quarter of an hour: each write would make the next automatic backup a new one.
     */
    fun noteSynced(last: Instant?, now: Instant): Boolean = last == null || last.plus(SYNCED_EVERY) <= now

    /** The detail of the event of [Action.DoneByOther]; [terminOf] reads it back. */
    fun detail(termin: Termin): String = "${Resolution.BY_OTHER.name} $termin"

    fun terminOf(detail: String?): Termin? =
        detail?.takeIf { it.startsWith(Resolution.BY_OTHER.name + " ") }?.let { Termin.parse(it.substringAfter(' ')) }
}
