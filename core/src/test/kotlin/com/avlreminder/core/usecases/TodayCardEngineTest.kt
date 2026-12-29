package com.avlreminder.core.usecases

import com.avlreminder.core.FakeAlarms
import com.avlreminder.core.FakeRepository
import com.avlreminder.core.MutableClock
import com.avlreminder.core.at
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Evidence
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalTime

/** The cards of "Heute" (Anf. 7.38 UX7, UX8): ticking off and back, and the buttons of a due one. */
class TodayCardEngineTest {
    private val clock = MutableClock(at(26, 8))
    private val repo = FakeRepository()
    private val alarms = FakeAlarms()
    private val engine = ReminderEngine(repo, alarms, clock)

    private val daily = reminder(Schedule.Daily(LocalTime.of(18, 0)))
    private val list = daily.copy(checklist = listOf(ChecklistItem(title = "A"), ChecklistItem(title = "B"), ChecklistItem(title = "C")))

    private suspend fun create(r: Reminder): Long = (engine.save(r) as SaveResult.Saved).id
    private suspend fun open(id: Long) = repo.openOccurrence(id)!!
    private suspend fun items(id: Long) = repo.reminder(id)!!.checklist.map { it.id }
    private suspend fun tick(id: Long, item: Long) = engine.act(open(id).id, Action.CheckItem(item))
    private suspend fun ring(id: Long): Long = open(id).let { o ->
        clock.now = o.currentAt
        engine.onAlarm(o.id)
        o.id
    }

    @Test
    fun `ticked off before it is due it stays as planned, and taken back nothing is left of it`() = runTest {
        val id = create(list)
        val before = open(id)
        val (a, b) = items(id)
        clock.now = at(26, 9)
        tick(id, a)
        clock.now = at(26, 10)
        tick(id, b)
        assertEquals(OccurrenceState.PLANNED, open(id).state)
        assertEquals(at(26, 18), alarms.set[before.id]!!.first)
        assertTrue(engine.untickItem(before.id, a))
        assertEquals(listOf(b), repo.itemsDone(before.id).map { it.itemId })
        // "After done" now counts from the point that is left.
        assertEquals(at(26, 10), open(id).firstProgressAt)
        assertTrue(engine.untickItem(before.id, b))
        assertEquals(before, open(id))
        assertEquals(at(26, 18), alarms.set[before.id]!!.first)
        assertFalse(engine.untickItem(before.id, b))
    }

    @Test
    fun `due it stays due, the next round comes as after the tick`() = runTest {
        val id = create(list)
        val o = ring(id)
        clock.now = at(26, 18, 5)
        tick(id, items(id).first())
        val round = alarms.set[o]!!.first
        clock.now = at(26, 18, 6)
        assertTrue(engine.untickItem(o, items(id).first()))
        assertEquals(OccurrenceState.DUE, open(id).state)
        assertEquals(round, alarms.set[o]!!.first)
        assertTrue(repo.itemsDone(o).isEmpty())
    }

    @Test
    fun `a point with a proof and one of a finished occurrence are not taken back`() = runTest {
        val proof = create(list.copy(proof = ProofSpec.PHOTO))
        val first = items(proof).first()
        engine.act(open(proof).id, Action.CheckItem(first, Evidence(photoPath = "p.jpg")))
        assertFalse(engine.untickItem(open(proof).id, first))

        val id = create(list)
        val o = open(id).id
        items(id).forEach { engine.act(o, Action.CheckItem(it)) }
        assertEquals(Resolution.GOAL, repo.occurrence(o)!!.resolution)
        assertFalse(engine.untickItem(o, items(id).last()))
        assertEquals(3, repo.itemsDone(o).size)
        assertFalse(engine.untickItem(999, 1))
    }

    private suspend fun card(r: Reminder): CardAnswers = engine.alarmView(ring(create(r)))!!.card

    @Test
    fun `a due card offers what its notification does`() = runTest {
        assertEquals(CardAnswers(done = true, snooze = listOf(10)), card(daily.copy(snoozeMinutes = listOf(10))))
        assertEquals(CardAnswers(done = true, proof = true, snooze = listOf(5, 20)), card(daily.copy(proof = ProofSpec.PHOTO, snoozeMinutes = listOf(5, 20))))
        // A list is ticked off point by point.
        assertFalse(card(list).done)
        // A stock ends with a session of the goal duration or its last point (C10i), not here.
        val stock = card(list.copy(checklistKind = ChecklistKind.STOCK, session = SessionSpec(goalMinutes = 45)))
        assertTrue(stock.start)
        assertFalse(stock.done)
        assertEquals(CardAnswers(start = true, done = true, snooze = listOf(10)), card(daily.copy(session = SessionSpec(), snoozeMinutes = listOf(10))))
    }

    @Test
    fun `nothing before it is due, while a session runs or once it is done`() = runTest {
        val id = create(daily.copy(session = SessionSpec()))
        assertEquals(CardAnswers(), engine.alarmView(open(id).id)!!.card)
        val o = ring(id)
        engine.start(o)
        assertEquals(CardAnswers(), engine.alarmView(o)!!.card)
        engine.act(o, Action.Complete(minimumOnly = false))
        assertEquals(CardAnswers(), engine.alarmView(o)!!.card)
        assertNull(engine.alarmView(999))
    }

    @Test
    fun `taken back after a proof, done needs no new one`() = runTest {
        val id = create(daily.copy(proof = ProofSpec.PHOTO))
        val o = ring(id)
        engine.act(o, Action.Complete(minimumOnly = false, evidence = Evidence(photoPath = "p.jpg")))
        engine.reopen(o)
        assertEquals(o, ring(id))
        assertEquals(CardAnswers(done = true, proof = false, snooze = listOf(10)), engine.alarmView(o)!!.card)
    }
}
