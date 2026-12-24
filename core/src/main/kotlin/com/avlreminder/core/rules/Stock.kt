package com.avlreminder.core.rules

import com.avlreminder.core.model.AtTimes
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.ItemWork
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import java.time.Duration
import java.time.Instant

/** Where one point of a stock stands (Anf. 7.13 C10d): open, begun with its time so far, or done. */
data class StockItem(
    val item: ChecklistItem,
    val done: Boolean = false,
    /** The time worked on it over all sessions. */
    val worked: Duration = Duration.ZERO,
    /** In how many sessions. */
    val sessions: Int = 0,
    val lastWorkAt: Instant? = null,
    /** The newest "Wo stehst du, was kommt als Nächstes?" (C10g), text and audio of the same session. */
    val note: String? = null,
    val noteAudio: String? = null,
    /** It is being worked on right now: its time goes on. */
    val running: Boolean = false,
) {
    val id: Long get() = item.id
    val title: String get() = item.title
    val begun: Boolean get() = !done && sessions > 0
}

/** The whole stock (C10f). */
data class StockView(
    /** All points in the order of the list. */
    val items: List<StockItem>,
    /** The time worked, also on points done. */
    val worked: Duration,
    /** When it was read; the time of a [StockItem.running] point goes on from here. */
    val at: Instant,
) {
    val doneCount: Int get() = items.count { it.done }
    val total: Int get() = items.size

    /**
     * The open points as they are offered (C10b, C10d): begun ones first, the last worked on at the
     * top, then the others in the order of the list.
     */
    val open: List<StockItem>
        get() = items.filter { !it.done }.let { open ->
            open.filter { it.begun }.sortedByDescending { it.lastWorkAt } + open.filter { !it.begun }
        }

    /** The one to start with if nothing is chosen; null: the list is empty. */
    val suggested: StockItem? get() = open.firstOrNull()

    val isEmpty: Boolean get() = items.all { it.done }

    fun item(id: Long): StockItem? = items.firstOrNull { it.id == id }

    /** The time on [item] at [now], for a screen that stays open. */
    fun workedUntil(item: StockItem, now: Instant): Duration =
        if (item.running && now > at) item.worked + Duration.between(at, now) else item.worked
}

/**
 * A checklist as a stock for sessions (Anf. 7.13 C10, design.md 8.1): points done do not come back,
 * what counts is the time in sessions. Begun counts: a point keeps its time and comes first next time.
 */
object Stock {
    /** "Ich starte in 30 / 60 min" (C10c). */
    val START_LATER = listOf(30, 60)

    /** A point worked on in so many sessions without being done: "Punkt teilen?" (C10h). */
    const val SPLIT_AFTER = 3

    /** All points together, with those done; the open ones are limited like every checklist. */
    const val MAX_ITEMS = 200

    /** Why "Fertig" is refused before the goal duration (C10i). */
    const val GOAL_OPEN = "Ziel-Dauer noch nicht erreicht"

    /**
     * The points done for good among all [rows] of the reminder. KRITISCH: not those of the rounds
     * before the list became a stock; it would start out empty.
     */
    fun done(reminder: Reminder, rows: List<ItemDone>): List<ItemDone> =
        rows.filter { row -> reminder.stockSince.let { it == null || row.doneAt >= it } }

    /** [done]: all rows of the reminder, as [done] takes them. */
    fun view(reminder: Reminder, done: List<ItemDone>, work: List<ItemWork>, now: Instant): StockView {
        val doneIds = done(reminder, done).map { it.itemId }.toSet()
        val byItem = work.groupBy { it.itemId }
        val items = reminder.checklist.map { item ->
            val pieces = byItem[item.id].orEmpty().sortedBy { it.startedAt }
            val note = pieces.lastOrNull { it.note != null || it.noteAudio != null }
            StockItem(
                item = item, done = item.id in doneIds, worked = pieces.total(now), sessions = pieces.map { it.occurrenceId }.distinct().size,
                lastWorkAt = pieces.lastOrNull()?.startedAt, note = note?.note, noteAudio = note?.noteAudio,
                running = pieces.any { it.endedAt == null },
            )
        }
        return StockView(items, items.fold(Duration.ZERO) { sum, i -> sum + i.worked }, now)
    }

    /** When "Ich starte in [minutes] min" tapped at [now] rings (C10c). */
    fun startAt(now: Instant, minutes: Int): Instant = now.plus(Duration.ofMinutes(minutes.toLong()))

    /** The finished pieces of a session per point, for the history (C10f). */
    fun workedPerItem(work: List<ItemWork>): Map<Long, Duration> =
        work.groupBy { it.itemId }.mapValues { (_, pieces) -> pieces.filter { it.endedAt != null }.let { it.total(Instant.EPOCH) } }

    private fun List<ItemWork>.total(now: Instant): Duration =
        fold(Duration.ZERO) { sum, w -> sum + Duration.between(w.startedAt, w.endedAt ?: now).coerceAtLeast(Duration.ZERO) }

    /** No point is open any more: the reminder rests (C10a). */
    fun isEmpty(reminder: Reminder, done: Set<Long>): Boolean = reminder.checklist.all { it.id in done }

    /** Of the chosen points those that are open, each once; empty without a stock. */
    fun pick(reminder: Reminder, chosen: List<Long>, done: Set<Long>): List<Long> {
        if (!reminder.isStock) return emptyList()
        val open = reminder.checklist.map { it.id }.filter { it !in done }.toSet()
        return chosen.filter { it in open }.distinct()
    }

    /**
     * When a piece of work ends that is closed at [now]. KRITISCH: never after the maximum duration;
     * a phone switched off over night would otherwise credit the night to the point.
     */
    fun workEnd(spec: SessionSpec?, startedAt: Instant?, now: Instant): Instant =
        if (spec == null || startedAt == null) now else minOf(now, Sessions.maxAt(spec, startedAt))

    /** "Punkt teilen?" (C10h): not done after many sessions, and not answered with "Nein danke". */
    fun askSplit(item: StockItem): Boolean = !item.done && !item.item.keepWhole && item.sessions >= SPLIT_AFTER

    /** The points worked on in these pieces of a session that are not done: each may get a note (C10g). */
    fun toNote(view: StockView, work: List<ItemWork>): List<StockItem> =
        work.map { it.itemId }.distinct().mapNotNull { view.item(it) }.filter { !it.done }

    /** What keeps the settings of a stock from being saved; empty if nothing. */
    fun problems(reminder: Reminder): List<String> = buildList {
        val session = reminder.session
        if (session == null) add("Vorrat nur mit „Sitzung mit Timer“")
        // Without it nothing but an empty list would be the goal (F1).
        else if (session.goalMinutes == null) add("Vorrat braucht eine Ziel-Dauer der Sitzung")
        // Once done, a one-off has no next time to go on with the list.
        if (reminder.schedule !is AtTimes && reminder.schedule !is Schedule.AfterDone) add("Vorrat nur mit wiederkehrenden Terminen")
        if (reminder.checklist.size > MAX_ITEMS) add("Höchstens $MAX_ITEMS Punkte im Vorrat, auch erledigte")
    }

    /** As [Validation.MAX_ITEMS] for every checklist, but only the open points count. */
    fun tooManyOpen(reminder: Reminder, done: Set<Long>): String? =
        "Höchstens ${Validation.MAX_ITEMS} offene Punkte im Vorrat".takeIf { reminder.isStock && reminder.checklist.count { it.id !in done } > Validation.MAX_ITEMS }
}
