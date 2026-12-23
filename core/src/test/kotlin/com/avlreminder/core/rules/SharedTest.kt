package com.avlreminder.core.rules

import java.time.Instant
import java.time.LocalDate
import com.avlreminder.core.ZONE
import com.avlreminder.core.at
import com.avlreminder.core.model.Arrival
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import com.avlreminder.core.reminder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.LocalTime

class SharedTest {
    private val daily = reminder(Schedule.Daily(LocalTime.of(18, 0)))
    private val monday = slot(26)

    private fun slot(day: Int, number: Int = 1, month: Int = 10) = Termin.Slot(LocalDate.of(2026, month, day), number)

    private fun done(id: Long, day: Int, resolution: Resolution = Resolution.GOAL, month: Int = 10) = Occurrence(
        id = id, reminderId = 1, dueAt = at(day, 18, month = month), state = OccurrenceState.DONE, resolution = resolution,
        resolvedAt = at(day, 18, 5, month = month), termin = slot(day, month = month),
    )

    private fun open(id: Long, day: Int) = Occurrence(id = id, reminderId = 1, dueAt = at(day, 18), termin = slot(day))

    private fun local(vararg occurrences: Occurrence) = Shared.local(daily, occurrences.toList(), emptyList(), at(28, 12))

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
            listOf(SharedChange.Title("Katzenbrunnen"), SharedChange.Why(null), SharedChange.Takt(daily.schedule, from = slot(28))),
            Shared.changes(null, now),
        )
        assertTrue(Shared.changes(now.state, now).isEmpty())
        assertEquals(
            listOf(SharedChange.Done(slot(28), SharedDone(at(28, 18, 5)))),
            Shared.changes(now.state, local(done(1, 28), open(2, 29))),
        )
    }

    // KRITISCH: an occurrence too old to compare is not "taken back"; one open again is, and so is one
    // that is gone (taken back and moved to a time already past).
    @Test
    fun `taken back is what is no longer done here, not what is too old`() {
        val base = local(done(1, 26), done(2, 27), open(3, 28)).state
        assertEquals(2, base.done.size)
        val old = base.copy(done = mapOf(slot(28, month = 8) to SharedDone(at(28, 18, month = 8))), itemsDone = mapOf(slot(28, month = 8) to mapOf("a" to at(28, 18, month = 8))))
        assertTrue(Shared.changes(old, local(open(3, 28))).isEmpty())
        assertEquals(setOf(SharedChange.NotDone(monday), SharedChange.NotDone(slot(27))), Shared.changes(base, local(open(3, 28))).toSet())
        val reopened = local(open(1, 26))
        assertEquals(setOf(SharedChange.NotDone(monday), SharedChange.NotDone(slot(27))), Shared.changes(base, reopened).toSet())
    }

    @Test
    fun `old occurrences and those of the other person are not part of it`() {
        val old = done(1, 26, month = 7)
        val byOther = done(2, 26, Resolution.BY_OTHER)
        val state = local(old, byOther, open(3, 28)).state
        assertTrue(state.done.isEmpty())
        assertEquals(setOf(monday, slot(28)), local(old, byOther, open(3, 28)).known)
    }

    // The proof is private: whether one was missing does not go to the other person.
    @Test
    fun `without proof it is just done`() {
        val state = local(done(1, 26, Resolution.NO_PROOF), done(2, 27, Resolution.MINIMUM), open(3, 28)).state
        assertEquals(listOf(false, true), listOf(monday, slot(27)).map { state.done.getValue(it).minimum })
    }

    @Test
    fun `points are compared by their shared id`() {
        val list = daily.copy(checklist = listOf(ChecklistItem(1, "Küche", "a"), ChecklistItem(2, "Bad", "b")))
        val o = open(1, 28)
        val termin = slot(28)
        val item = ItemDone(1, occurrenceId = 1, itemId = 1, doneAt = at(28, 11))
        val base = Shared.local(list, listOf(o), listOf(item), at(28, 12))
        assertEquals(mapOf(termin to mapOf("a" to at(28, 11))), base.state.itemsDone)

        val unchecked = Shared.local(list, listOf(o), emptyList(), at(28, 12))
        assertEquals(listOf(SharedChange.ItemNotDone(termin, "a")), Shared.changes(base.state, unchecked))
        // Moved up: only the positions that changed are sent; the progress of a removed point is not.
        val moved = Shared.local(list.copy(checklist = listOf(ChecklistItem(2, "Bad", "b"))), listOf(o), emptyList(), at(28, 12))
        assertEquals(listOf(SharedChange.Item(SharedItem("b", "Bad"), 0), SharedChange.ItemGone("a")), Shared.changes(base.state, moved))
        // A new point has no id yet, but is seen as a change.
        val new = Shared.local(list.copy(checklist = list.checklist + ChecklistItem(9, "Flur")), listOf(o), listOf(item), at(28, 12))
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
        for (t in listOf(monday, slot(27, 3), Termin.Round(4))) assertEquals(t, Shared.terminOf(Shared.detail(t)))
        assertNull(Shared.terminOf("GOAL"))
        assertNull(Shared.terminOf(null))
        assertNull(Shared.terminOf("BY_OTHER kaputt"))
    }

    // KRITISCH (E-B3e-1): what the other person ticked is never sent as one's own.
    @Test
    fun `points ticked by the other person are not part of it`() {
        val list = daily.copy(checklist = listOf(ChecklistItem(1, "Küche", "a"), ChecklistItem(2, "Bad", "b")))
        val rows = listOf(ItemDone(1, 1, itemId = 1, doneAt = at(28, 11)), ItemDone(2, 1, itemId = 2, doneAt = at(28, 11), byOther = true))
        val state = Shared.local(list, listOf(open(1, 28)), rows, at(28, 12)).state
        assertEquals(mapOf(slot(28) to mapOf("a" to at(28, 11))), state.itemsDone)
    }

    // From before schema 15: they were never shared, so nobody else knows them.
    @Test
    fun `occurrences without a name stay out of it`() {
        val local = local(done(1, 26).copy(termin = null), open(3, 28))
        assertTrue(local.state.done.isEmpty())
        assertEquals(setOf(slot(28)), local.known)
    }

    @Test
    fun `a new round is a change although the time is the same`() {
        val once = daily.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 10, 28, 18, 0)))
        fun state(round: Int) = Shared.local(once, listOf(open(1, 28).copy(termin = Termin.Round(round))), emptyList(), at(28, 12))
        assertEquals(listOf(SharedChange.Takt(once.schedule, Termin.Round(2))), Shared.changes(state(1).state, state(2)))
        assertTrue(Shared.changes(state(2).state, state(2)).isEmpty())
        assertNull(local(open(1, 28)).state.round)
    }

    // --- Which completion closes the open occurrence (E-B3e-3) ----------------------------------

    /** The one of the 26th, due at 18:00; [to]: postponed to that day at 20:00. */
    private fun mine(to: Int = 26) = open(1, 26).copy(currentAt = at(to, 20))

    private fun closing(occurrence: Occurrence, now: Instant, vararg done: Pair<Termin, Instant>, schedule: Schedule = daily.schedule) =
        Shared.closing(schedule, occurrence, done.associate { it.first to SharedDone(it.second) }, null, now, ZONE)?.first

    @Test
    fun `the same termin closes it, also in advance`() {
        assertEquals(monday, closing(mine(), at(26, 9), monday to at(26, 8)))
        assertNull(closing(mine(), at(26, 9)))
        assertNull(closing(mine().copy(termin = null), at(26, 9), monday to at(26, 8)))
    }

    @Test
    fun `postponed it closes with a later termin, at most of the day it was postponed to`() {
        val done = at(27, 9)
        assertEquals(slot(27), closing(mine(to = 27), done, slot(27) to done))
        assertEquals(slot(27), closing(mine(to = 28), done, slot(28) to done, slot(27) to done))
        assertNull(closing(mine(to = 27), done, slot(28) to done))
        assertNull(closing(mine(), done, slot(27) to done))
    }

    @Test
    fun `their postponed termin closes it only if this one was due already`() {
        val now = at(26, 19)
        assertEquals(slot(25), closing(mine(), now, slot(25) to at(26, 18)))
        // Before it was due it was just the old one.
        assertNull(closing(mine(), now, slot(25) to at(26, 17, 59)))
        // KRITISCH: a time still to come does not count yet.
        assertNull(closing(mine(), now, slot(25) to at(26, 19, 1)))
        assertTrue(Shared.laterDone(daily.schedule, mine(), mapOf(slot(25) to SharedDone(at(26, 19, 1))), now))
        assertFalse(Shared.laterDone(daily.schedule, mine(), mapOf(slot(27) to SharedDone(at(26, 19, 1))), now))
        assertFalse(Shared.laterDone(daily.schedule, mine(), mapOf(slot(25) to SharedDone(at(28, 19, 1))), now))
    }

    @Test
    fun `with several times a day only the same termin counts`() {
        val twice = Schedule.Daily(listOf(LocalTime.of(8, 0), LocalTime.of(18, 0)))
        val evening = mine(to = 27).copy(termin = slot(26, 2))
        assertNull(closing(evening, at(27, 19), slot(27, 1) to at(27, 8), slot(25, 2) to at(27, 8), slot(26, 1) to at(26, 19), schedule = twice))
        assertEquals(slot(26, 2), closing(evening, at(27, 19), slot(26, 2) to at(26, 8), schedule = twice))
    }

    @Test
    fun `a round closes only with the same round`() {
        val once = Schedule.Once(LocalDateTime.of(2026, 10, 26, 18, 0))
        val o = mine(to = 27).copy(termin = Termin.Round(2))
        assertNull(closing(o, at(27, 19), Termin.Round(1) to at(26, 19), Termin.Round(3) to at(26, 19), schedule = once))
        assertEquals(Termin.Round(2), closing(o, at(27, 19), Termin.Round(2) to at(26, 19), schedule = once))
    }

    // --- A list done by both --------------------------------------------------------------------

    @Test
    fun `the list belongs to the person with the last tick`() {
        val (a, b, c) = listOf(at(26, 8), at(26, 9), at(26, 10))
        val items = setOf("k", "b")
        assertEquals(SharedListDone(a, b, byMe = true), Shared.listDone(items, mapOf("b" to b), mapOf("k" to a)))
        assertEquals(SharedListDone(a, b, byMe = false), Shared.listDone(items, mapOf("k" to a), mapOf("b" to b)))
        // Ticked by both the first tick counts: the second one changed nothing.
        assertEquals(SharedListDone(a, b, byMe = false), Shared.listDone(items, mapOf("k" to a, "b" to c), mapOf("b" to b)))
        assertNull(Shared.listDone(items, mapOf("k" to a), emptyMap()))
        assertNull(Shared.listDone(emptySet(), emptyMap(), emptyMap()))
    }

    @Test
    fun `sharing begins with everything but the past`() {
        val list = daily.copy(checklist = listOf(ChecklistItem(1, "Küche", "a"), ChecklistItem(2, "Bad", "b")))
        val ticks = listOf(ItemDone(occurrenceId = 1, itemId = 1, doneAt = at(27, 18), withProof = true), ItemDone(occurrenceId = 2, itemId = 2, doneAt = at(28, 9), withProof = true))
        val now = Shared.local(list, listOf(done(1, 27), open(2, 28)), ticks, at(28, 12))
        val sent = Shared.changes(Shared.beginning(now), now)
        assertEquals(
            listOf(
                SharedChange.Title("Katzenbrunnen"), SharedChange.Takt(daily.schedule, from = slot(28)),
                SharedChange.Item(SharedItem("a", "Küche"), 0), SharedChange.Item(SharedItem("b", "Bad"), 1), SharedChange.ItemDone(slot(28), "b", at(28, 9)),
            ),
            sent.filter { it !is SharedChange.Why },
        )
    }

    // KRITISCH (backend E-B3e-4): after every change, whether sent once or twice, nothing is left to send.
    @Test
    fun `what the log has of this phone counts as sent`() {
        val list = daily.copy(checklist = listOf(ChecklistItem(1, "Küche", "a"), ChecklistItem(2, "Bad", "b"), ChecklistItem(3, "Flur", "c")))
        fun tick(occurrence: Long, item: Long) = ItemDone(occurrenceId = occurrence, itemId = item, doneAt = at(28, 9), withProof = true)
        val states = listOf(
            Shared.local(list, listOf(open(2, 28)), listOf(tick(2, 1)), at(28, 12)),
            Shared.local(list.copy(title = "Neu", why = "Darum", checklist = list.checklist.reversed()), listOf(done(1, 27), open(2, 28)), listOf(tick(2, 2)), at(28, 12)),
            Shared.local(list.copy(checklist = list.checklist.drop(1)), listOf(open(2, 28)), emptyList(), at(28, 12)),
            Shared.local(list.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 10, 29, 9, 0)), checklist = emptyList()), listOf(open(2, 28).copy(termin = Termin.Round(2))), emptyList(), at(28, 12)),
        )
        for (before in states) for (after in states) {
            val sent = Shared.changes(before.state, after)
            val once = Shared.sent(before.state, sent)
            assertEquals(emptyList<SharedChange>(), Shared.changes(once, after))
            assertEquals(once, Shared.sent(once, sent), "read twice")
            // Only the first of it arrived: the rest is still to be sent.
            for (n in 0..sent.size) {
                val part = Shared.sent(before.state, sent.take(n))
                assertEquals(emptyList<SharedChange>(), Shared.changes(Shared.sent(part, Shared.changes(part, after)), after))
            }
        }
    }

    @Test
    fun `a comparison that fails is mentioned after a day`() {
        assertNull(Shared.stalledSince(at(26, 18), at(27, 18), ZONE))
        val monday = LocalDate.of(2026, 10, 26)
        assertEquals(SharedStalled(monday, thisWeek = true), Shared.stalledSince(at(26, 18), at(27, 18, 1), ZONE))
        // The day of this phone, not that of UTC.
        assertEquals(LocalDate.of(2026, 10, 27), Shared.stalledSince(at(27, 0, 30), at(29, 9), ZONE)?.day)
        // On the next Monday "Montag" would be today.
        assertEquals(true, Shared.stalledSince(at(26, 18), at(1, 23, month = 11), ZONE)?.thisWeek)
        assertEquals(false, Shared.stalledSince(at(26, 18), at(2, 0, 5, month = 11), ZONE)?.thisWeek)
    }

    @Test
    fun `a comparison without news is written down once an hour`() {
        assertTrue(Shared.noteSynced(null, at(26, 18)))
        assertFalse(Shared.noteSynced(at(26, 18), at(26, 18, 59)))
        assertTrue(Shared.noteSynced(at(26, 18), at(26, 19)))
    }
}
