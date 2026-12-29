package com.avlreminder.core.rules

import com.avlreminder.core.at
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.core.reminder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalTime

/** Checklists over several times a day (VS1): which items the screens show as done. */
class ChecklistsTest {
    private val items = listOf(ChecklistItem(1, "Wohnzimmer"), ChecklistItem(2, "Küche"), ChecklistItem(3, "Bad"))
    private val threeTimes = reminder(Schedule.Daily(listOf(LocalTime.of(8, 0), LocalTime.of(12, 0), LocalTime.of(18, 0))))
        .copy(id = 1, checklist = items)
    private val once = reminder().copy(id = 2, checklist = listOf(ChecklistItem(4, "Futter"), ChecklistItem(5, "Wasser")))
    private var minute = 0L

    private fun done(occurrence: Long, item: Long) = ItemDone(occurrenceId = occurrence, itemId = item, doneAt = at(26, 8).plusSeconds(60 * minute++))
    private fun occurrence(id: Long, reminder: Long, state: OccurrenceState) = Occurrence(id = id, reminderId = reminder, dueAt = at(26, 8), state = state)

    @Test
    fun `a round starts again once every item was done, removed items do not count`() {
        val all = listOf(done(10, 1), done(10, 2), done(10, 3), done(10, 1), done(11, 99), done(11, 2))
        assertEquals(listOf(all[3], all[5]), Checklists.round(items, all))
        assertEquals(emptyList<ItemDone>(), Checklists.round(items, all.take(3)))
    }

    @Test
    fun `the open occurrence of a list over several times shows its round, the others their own items`() {
        val day1 = listOf(done(10, 1), done(10, 2), done(10, 3), done(10, 1))
        val today = done(11, 2)
        val futter = done(20, 4)
        val shown = Checklists.doneByOccurrence(
            reminders = listOf(threeTimes, once),
            open = listOf(occurrence(11, 1, OccurrenceState.DUE), occurrence(20, 2, OccurrenceState.DUE)),
            resolved = listOf(occurrence(10, 1, OccurrenceState.DONE)),
            done = day1 + today + futter,
        )
        // Item 1 from the earlier time and item 2 from now are this round; 3 is still open.
        assertEquals(listOf(day1[3], today), shown[11])
        assertEquals(day1, shown[10])
        // Once a day: only what was done in this occurrence.
        assertEquals(listOf(futter), shown[20])
    }

    // --- The points on a card of "Heute" (7.13 C11) ----------------------------------------

    private fun tap(r: com.avlreminder.core.model.Reminder, state: OccurrenceState) = Checklists.tap(r, occurrence(20, r.id, state))

    @Test
    fun `a tap ticks off what needs nothing else, everything else opens its screen or does nothing`() {
        listOf(OccurrenceState.PLANNED, OccurrenceState.DUE, OccurrenceState.ESCALATING).forEach { assertEquals(PointTap.TICK, tap(once, it)) }
        assertEquals(PointTap.NONE, tap(once, OccurrenceState.RUNNING))
        assertEquals(PointTap.NONE, tap(once, OccurrenceState.DONE))
        assertEquals(PointTap.SCREEN, tap(once.copy(proof = ProofSpec.PHOTO), OccurrenceState.DUE))
        assertEquals(PointTap.NONE, tap(once.copy(checklistKind = ChecklistKind.STOCK, proof = ProofSpec.PHOTO), OccurrenceState.DUE))
        // One point is the whole time: not before it is due, and never past the gap of a day goal.
        assertEquals(PointTap.TICK, tap(threeTimes, OccurrenceState.DUE))
        assertEquals(PointTap.SCREEN, tap(threeTimes, OccurrenceState.PLANNED))
        val dayGoal = once.copy(schedule = Schedule.DayGoal(5, null, 60, listOf(TimeWindow(LocalTime.of(8, 0), LocalTime.of(20, 0)))))
        assertEquals(PointTap.SCREEN, tap(dayGoal, OccurrenceState.DUE))
    }

    @Test
    fun `only an own point of this occurrence done by a tap can be taken back`() {
        val o = occurrence(20, 2, OccurrenceState.DUE)
        val points = Checklists.points(once, o, listOf(done(20, 4)))
        assertEquals(listOf(true to PointTap.UNTICK, false to PointTap.TICK), points.map { it.done to it.tap })
        assertEquals(PointTap.NONE, Checklists.points(once, o, listOf(done(20, 4).copy(byOther = true))).first().tap)
        assertEquals(PointTap.NONE, Checklists.points(once.copy(proof = ProofSpec.PHOTO), o, listOf(done(20, 4))).first().tap)
        // Done at an earlier time of the day.
        assertEquals(PointTap.NONE, Checklists.points(threeTimes, occurrence(11, 1, OccurrenceState.DUE), listOf(done(10, 1))).first().tap)
    }

    private fun card(done: Set<Long>, count: Int, kept: Set<Long> = emptySet(), all: Boolean = false): CardPoints =
        Checklists.card((1L..count).map { CardPoint(ChecklistItem(it, "P$it"), it in done, PointTap.TICK) }, kept, all)
    private val CardPoints.ids get() = shown.map { it.item.id }

    @Test
    fun `a card shows three open points and counts the rest, done ones last`() {
        val card = card(done = setOf(1), count = 6)
        assertEquals(listOf(2L, 3L, 4L), card.ids)
        assertEquals(3 to 2, card.hidden to card.openHidden)
        val all = card(done = setOf(1), count = 6, all = true)
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L, 1L), all.ids)
        assertEquals(0, all.hidden)
        // Only done ones are left out.
        assertEquals(2 to 0, card(done = setOf(1, 2), count = 5).let { it.hidden to it.openHidden })
    }

    @Test
    fun `a single point more is shown instead of being counted`() {
        assertEquals(listOf(1L, 2L, 3L, 4L), card(done = emptySet(), count = 4).ids)
        assertEquals(listOf(2L, 3L, 4L, 1L), card(done = setOf(1), count = 4).ids)
        assertEquals(listOf(1L, 2L, 3L), card(done = emptySet(), count = 5).ids)
    }

    @Test
    fun `points tapped just now keep their place and do not use up the three`() {
        val card = card(done = setOf(1, 2), count = 8, kept = setOf(1, 2))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), card.ids)
        assertEquals(3, card.hidden)
    }

    @Test
    fun `of a stock the open points in the order they are offered, only to look at`() {
        val stock = StockView(
            listOf(
                StockItem(items[0], done = true), StockItem(items[1]),
                StockItem(items[2], sessions = 1, lastWorkAt = at(25, 8)),
            ),
            java.time.Duration.ZERO, at(26, 8),
        )
        assertEquals(listOf(3L to PointTap.NONE, 2L to PointTap.NONE), Checklists.points(stock).map { it.item.id to it.tap })
    }
}
