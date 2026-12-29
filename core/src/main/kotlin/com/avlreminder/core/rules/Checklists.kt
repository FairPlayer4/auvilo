package com.avlreminder.core.rules

import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.severalADay

/** What tapping a point on a card of "Heute" does (Anf. 7.13 C11). */
enum class PointTap {
    /** Ticks it off right away, or takes that back. */
    TICK, UNTICK,
    /** Opens the alarm screen: a proof to give, or a time that would be done by it before it is due. */
    SCREEN,
    NONE,
}

/** A point of a checklist on a card. */
data class CardPoint(val item: ChecklistItem, val done: Boolean, val tap: PointTap)

/** The points a card shows, and how many it does not; [openHidden] of them are still to do. */
data class CardPoints(val shown: List<CardPoint>, val hidden: Int, val openHidden: Int)

object Checklists {
    /** So many open points a card shows before "+2 weitere". */
    const val CARD_POINTS = 3

    /**
     * What a tap does to a point of the open [occurrence] that is not done. A stock is worked on in
     * sessions, a running session has its own screen. Several times a day one point is the whole
     * time (VS1): only a due one is done that easily, and a day goal asks about its gap first.
     */
    fun tap(reminder: Reminder, occurrence: Occurrence): PointTap = when {
        reminder.isStock || occurrence.isRunning || !occurrence.isOpen -> PointTap.NONE
        reminder.proof.needsEvidence || reminder.schedule is Schedule.DayGoal -> PointTap.SCREEN
        reminder.schedule.severalADay && occurrence.state == OccurrenceState.PLANNED -> PointTap.SCREEN
        else -> PointTap.TICK
    }

    /**
     * May [done] be taken back? Only what one tap did: not a point with a proof, not one of the other
     * person of a shared reminder, not one of an earlier time of the day.
     */
    fun canUntick(reminder: Reminder, occurrence: Occurrence, done: ItemDone): Boolean =
        tap(reminder, occurrence) == PointTap.TICK && !done.byOther && done.occurrenceId == occurrence.id

    /** All points for the card of the open [occurrence]; [done] as [doneByOccurrence] gives them. */
    fun points(reminder: Reminder, occurrence: Occurrence, done: List<ItemDone>): List<CardPoint> {
        val rows = done.associateBy { it.itemId }
        val open = tap(reminder, occurrence)
        return reminder.checklist.map { item ->
            val row = rows[item.id] ?: return@map CardPoint(item, done = false, tap = open)
            CardPoint(item, done = true, tap = if (canUntick(reminder, occurrence, row)) PointTap.UNTICK else PointTap.NONE)
        }
    }

    /** The open points of a stock in the order they are offered, only to look at (C10). */
    fun points(stock: StockView): List<CardPoint> = stock.open.map { CardPoint(it.item, done = false, tap = PointTap.NONE) }

    /**
     * What the card shows of [points]: the first [CARD_POINTS] open ones, or [all]; those done come
     * last. [kept]: tapped just now, they stay where they are – otherwise the next point would slide
     * under the finger, and a misclick could not be taken back. A single one left is shown, too: "+1
     * weiterer" would take the same space.
     */
    fun card(points: List<CardPoint>, kept: Set<Long> = emptySet(), all: Boolean = false): CardPoints {
        val (here, end) = points.partition { !it.done || it.item.id in kept }
        val ordered = here + end
        if (all) return CardPoints(ordered, 0, 0)
        var open = 0
        val shown = here.takeWhile { it.done || ++open <= CARD_POINTS }
        val hidden = ordered.drop(shown.size)
        return if (hidden.size <= 1) CardPoints(ordered, 0, 0) else CardPoints(shown, hidden.size, hidden.count { !it.done })
    }

    /**
     * Several times a day a checklist runs over the times, one item each (VS1): the items done
     * since the list was last complete. [done] are all items done for the reminder, in order.
     */
    fun round(checklist: List<ChecklistItem>, done: List<ItemDone>): List<ItemDone> {
        val ids = checklist.map { it.id }.toSet()
        var round = mutableListOf<ItemDone>()
        for (d in done) {
            if (d.itemId !in ids || round.any { it.itemId == d.itemId }) continue
            round += d
            if (round.size == ids.size) round = mutableListOf()
        }
        return round
    }

    /**
     * The done items the screens show per occurrence: those of each occurrence, and for the open
     * occurrence of a list over several times a day its [round] over all occurrences instead.
     */
    fun doneByOccurrence(
        reminders: List<Reminder>,
        open: List<Occurrence>,
        resolved: List<Occurrence>,
        done: List<ItemDone>,
    ): Map<Long, List<ItemDone>> {
        val reminderOf = (open + resolved).associate { it.id to it.reminderId }
        val rounds = open.mapNotNull { o ->
            val reminder = reminders.firstOrNull { it.id == o.reminderId }?.takeIf { it.checklist.isNotEmpty() && it.schedule.severalADay }
                ?: return@mapNotNull null
            o.id to round(reminder.checklist, done.filter { reminderOf[it.occurrenceId] == reminder.id })
        }
        return done.groupBy { it.occurrenceId } + rounds
    }
}
