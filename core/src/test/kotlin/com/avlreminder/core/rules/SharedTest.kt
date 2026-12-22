package com.avlreminder.core.rules

import com.avlreminder.core.ZONE
import com.avlreminder.core.at
import com.avlreminder.core.model.Arrival
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.reminder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.LocalTime

class SharedTest {
    private val daily = reminder(Schedule.Daily(LocalTime.of(18, 0)))
    private val monday = LocalDateTime.of(2026, 10, 26, 18, 0)

    private fun done(id: Long, day: Int, resolution: Resolution = Resolution.GOAL, month: Int = 10) = Occurrence(
        id = id, reminderId = 1, dueAt = at(day, 18, month = month), state = OccurrenceState.DONE, resolution = resolution,
        resolvedAt = at(day, 18, 5, month = month),
    )

    private fun open(id: Long, day: Int) = Occurrence(id = id, reminderId = 1, dueAt = at(day, 18))

    private fun local(vararg occurrences: Occurrence) = Shared.local(daily, occurrences.toList(), emptyList(), at(28, 12), ZONE)

    // KRITISCH (E-B3d-1): a place never leaves the phone.
    @Test
    fun `reminders with a place, paused ones and those without a termin cannot be shared`() {
        assertNull(Shared.problem(daily, hasOpen = true))
        assertTrue("Ort" in Shared.problem(daily.copy(arrival = Arrival(1)), true)!!)
        assertTrue("Ort" in Shared.problem(daily.copy(schedule = Schedule.OnArrival), true)!!)
        assertNotNull(Shared.problem(daily.copy(active = false), true))
        assertNotNull(Shared.problem(daily.copy(prepFor = 2), true))
        assertNotNull(Shared.problem(daily, hasOpen = false))
    }

    @Test
    fun `the first time everything is sent, then only what changed`() {
        val now = local(open(1, 28))
        assertEquals(
            listOf(SharedChange.Title("Katzenbrunnen"), SharedChange.Why(null), SharedChange.Takt(daily.schedule)),
            Shared.changes(null, now),
        )
        assertTrue(Shared.changes(now.state, now).isEmpty())
        assertEquals(
            listOf(SharedChange.Done(LocalDateTime.of(2026, 10, 28, 18, 0), SharedDone(at(28, 18, 5)))),
            Shared.changes(now.state, local(done(1, 28), open(2, 29))),
        )
    }

    // KRITISCH: an occurrence too old to compare is not "taken back"; one open again is.
    @Test
    fun `only an occurrence known as open again is taken back`() {
        val base = local(done(1, 26), done(2, 27), open(3, 28)).state
        assertEquals(2, base.done.size)
        assertTrue(Shared.changes(base, local(open(3, 28))).isEmpty())
        val reopened = local(open(1, 26))
        assertEquals(setOf(SharedChange.NotDone(monday), SharedChange.NotDone(monday.plusDays(1))), Shared.changes(base, reopened).toSet())
    }

    @Test
    fun `old occurrences and those of the other person are not part of it`() {
        val old = done(1, 26, month = 7)
        val byOther = done(2, 26, Resolution.BY_OTHER)
        val state = local(old, byOther, open(3, 28)).state
        assertTrue(state.done.isEmpty())
        assertEquals(setOf(monday, LocalDateTime.of(2026, 10, 28, 18, 0)), local(old, byOther, open(3, 28)).known)
    }

    // The proof is private: whether one was missing does not go to the other person.
    @Test
    fun `without proof it is just done`() {
        val state = local(done(1, 26, Resolution.NO_PROOF), done(2, 27, Resolution.MINIMUM), open(3, 28)).state
        assertEquals(listOf(false, true), state.done.toSortedMap().values.map { it.minimum })
    }

    @Test
    fun `points are compared by their shared id`() {
        val list = daily.copy(checklist = listOf(ChecklistItem(1, "Küche", "a"), ChecklistItem(2, "Bad", "b")))
        val o = open(1, 28)
        val termin = LocalDateTime.of(2026, 10, 28, 18, 0)
        val item = ItemDone(1, occurrenceId = 1, itemId = 1, doneAt = at(28, 11))
        val base = Shared.local(list, listOf(o), listOf(item), at(28, 12), ZONE)
        assertEquals(mapOf(termin to mapOf("a" to at(28, 11))), base.state.itemsDone)

        val unchecked = Shared.local(list, listOf(o), emptyList(), at(28, 12), ZONE)
        assertEquals(listOf(SharedChange.ItemNotDone(termin, "a")), Shared.changes(base.state, unchecked))
        // Moved up: only the positions that changed are sent; the progress of a removed point is not.
        val moved = Shared.local(list.copy(checklist = listOf(ChecklistItem(2, "Bad", "b"))), listOf(o), emptyList(), at(28, 12), ZONE)
        assertEquals(listOf(SharedChange.Item(SharedItem("b", "Bad"), 0), SharedChange.ItemGone("a")), Shared.changes(base.state, moved))
        // A new point has no id yet, but is seen as a change.
        val new = Shared.local(list.copy(checklist = list.checklist + ChecklistItem(9, "Flur")), listOf(o), listOf(item), at(28, 12), ZONE)
        assertEquals(1, Shared.changes(base.state, new).size)
    }

    // KRITISCH: the other person changed it while the form was open; saving keeps both changes.
    @Test
    fun `saving the form keeps what the other person changed meanwhile`() {
        val shown = reminder().copy(id = 1, title = "Bad", why = "Besuch", checklist = listOf(ChecklistItem(1, "Spiegel"), ChecklistItem(2, "Boden"), ChecklistItem(3, "Müll")))
        val now = shown.copy(
            title = "Bad putzen", schedule = Schedule.Daily(LocalTime.of(20, 0)),
            checklist = listOf(ChecklistItem(1, "Spiegel und Glas"), ChecklistItem(2, "Boden"), ChecklistItem(4, "Dusche")),
        )
        // Nothing of the shared part changed in the form.
        assertEquals(now.copy(goal = "ganz"), Shared.saved(shown, shown.copy(goal = "ganz"), now))
        // Changed in the form: that counts, also the point that is gone meanwhile only if it was changed.
        val edited = shown.copy(title = "Badezimmer", why = null, checklist = listOf(ChecklistItem(3, "Müll"), ChecklistItem(1, "Spiegel"), ChecklistItem(0, "Lampe")))
        val saved = Shared.saved(shown, edited, now)
        assertEquals("Badezimmer", saved.title)
        assertNull(saved.why)
        assertEquals(now.schedule, saved.schedule)
        assertEquals(listOf("Spiegel und Glas", "Lampe", "Dusche"), saved.checklist.map { it.title })
        val renamed = shown.copy(checklist = shown.checklist.map { if (it.id == 3L) it.copy(title = "Mülleimer") else it })
        assertEquals(listOf("Spiegel und Glas", "Boden", "Mülleimer", "Dusche"), Shared.saved(shown, renamed, now).checklist.map { it.title })
        val moved = shown.copy(schedule = Schedule.Daily(LocalTime.of(7, 0)))
        assertEquals(moved.schedule, Shared.saved(shown, moved, now).schedule)
    }

    @Test
    fun `the phone asks ten minutes before the next termin`() {
        val at = open(1, 28).copy(currentAt = at(28, 18, 30))
        assertEquals(at(28, 18, 20), Shared.nextFetch(listOf(at, open(2, 29)), at(28, 12)))
        assertEquals(at(29, 17, 50), Shared.nextFetch(listOf(at, open(2, 29)), at(28, 18, 20)))
        assertNull(Shared.nextFetch(listOf(at.copy(state = OccurrenceState.DUE)), at(28, 12)))
    }

    @Test
    fun `the detail of the event keeps the termin`() {
        assertEquals(monday, Shared.terminOf(Shared.detail(monday)))
        assertNull(Shared.terminOf("GOAL"))
        assertNull(Shared.terminOf(null))
        assertNull(Shared.terminOf("BY_OTHER kaputt"))
    }
}
