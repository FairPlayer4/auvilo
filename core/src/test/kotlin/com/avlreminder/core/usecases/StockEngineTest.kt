package com.avlreminder.core.usecases

import com.avlreminder.core.at
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.WeeklyGoal
import com.avlreminder.core.reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.AlarmLevel
import com.avlreminder.core.rules.SessionAnswer
import com.avlreminder.core.rules.SkipReasons
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.scenarios.Simulation
import com.avlreminder.core.ZONE
import com.avlreminder.core.FakeRepository
import java.time.Duration
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Checkliste als Vorrat im Ablauf der Engine (Anf. 7.13 C10, design.md 8.1). 2026-10-26 ist ein Montag. */
class StockEngineTest {
    private val sim = Simulation(at(26, 8))
    private val engine get() = sim.engine
    private val repo: FakeRepository get() = sim.repo

    /** Doku at 18:00 with A, B, C; every 10 min asked, at most 90 min, goal 45 min. */
    private suspend fun doku(edit: (Reminder) -> Reminder = { it }): Long = sim.create(
        edit(
            reminder().copy(
                title = "Doku", session = SessionSpec(goalMinutes = 45, minimumMinutes = 10), checklistKind = ChecklistKind.STOCK,
                checklist = listOf("A", "B", "C").map { ChecklistItem(title = it) },
            ),
        ),
    )

    private suspend fun ids(id: Long) = repo.reminder(id)!!.checklist.map { it.id }
    private suspend fun worked(id: Long) = engine.stock(id)!!.items.map { it.worked.toMinutes() }
    private suspend fun session(o: Long) = engine.alarmView(o)!!.session!!

    @Test
    fun `eine Sitzung mit Wechsel – Zeit je Punkt, fertige kommen nicht wieder, angefangene stehen oben`() = runTest {
        val id = doku()
        val (a, b, c) = ids(id)
        val o = sim.act(id, at(26, 18)) { Action.Start(listOf(b, a)) }.id
        assertEquals(b, session(o).current)
        sim.act(id, at(26, 18, 20)) { Action.Focus(a) }
        assertEquals(a, session(o).current)
        // B done although A is worked on: A goes on.
        sim.act(id, at(26, 18, 25)) { Action.CheckItem(b) }
        assertEquals(a, session(o).current)
        val done = sim.act(id, at(26, 18, 46)) { Action.Complete(minimumOnly = false) }
        assertEquals(Resolution.GOAL, done.resolution)
        assertEquals(listOf(26L, 20L, 0L), worked(id))
        assertTrue(repo.work.none { it.endedAt == null })
        // The end of the session does not tick the points left.
        assertEquals(listOf(b), repo.done.map { it.itemId })

        val next = sim.open(id)
        assertEquals(at(27, 18), next.dueAt)
        assertEquals(listOf(a, c), engine.alarmView(next.id)!!.stock!!.open.map { it.id })
        // Without a choice the session starts with the one begun (C10b).
        sim.act(id, at(27, 18, 1)) { Action.Start() }
        assertEquals(listOf(a), sim.open(id).picked)
    }

    @Test
    fun `Punkt fertig – weiter mit dem naechsten gewaehlten, danach mit keinem`() = runTest {
        val id = doku()
        val (a, b, c) = ids(id)
        val o = sim.act(id, at(26, 18)) { Action.Start(listOf(a, c)) }.id
        sim.act(id, at(26, 18, 5)) { Action.CheckItem(a) }
        assertEquals(c, session(o).current)
        sim.act(id, at(26, 18, 12)) { Action.CheckItem(c) }
        assertNull(session(o).current)
        assertEquals(listOf(5L, 0L, 7L), worked(id))
        // The one offered now is the open one not chosen (C10i).
        assertEquals(b, engine.alarmView(o)!!.stock!!.suggested!!.id)
        assertTrue(sim.open(id).isRunning)
    }

    @Test
    fun `Liste in der Sitzung leer – Ziel, danach ruht der Reminder, neue Punkte planen wieder`() = runTest {
        val id = doku { it.copy(checklist = listOf(ChecklistItem(title = "A"))) }
        val a = ids(id).single()
        sim.act(id, at(26, 18)) { Action.Start() }
        val done = sim.act(id, at(26, 18, 10)) { Action.CheckItem(a) }
        assertEquals(OccurrenceState.DONE to Resolution.GOAL, done.state to done.resolution)
        assertNull(repo.openOccurrence(id))
        // A sync, as after every start of the app, plans nothing either.
        sim.phoneOff(at(27, 20))
        assertNull(repo.openOccurrence(id))

        assertInstanceOf(SaveResult.Saved::class.java, engine.addItems(id, listOf(" D ", "")))
        assertEquals(listOf("A", "D"), repo.reminder(id)!!.checklist.map { it.title })
        assertEquals(at(28, 18), sim.open(id).dueAt)
        assertInstanceOf(SaveResult.Invalid::class.java, engine.addItems(id, listOf("  ")))
    }

    // KRITISCH (F4): neutral, und die Uhrzeit von heute gilt noch.
    @Test
    fun `letzter Punkt ausserhalb der Sitzung – Termin neutral ausgelassen, neue Punkte klingeln noch heute`() = runTest {
        val id = doku { it.copy(checklist = listOf(ChecklistItem(title = "A"))) }
        val o = sim.open(id).id
        sim.runUntil(at(26, 10))
        assertInstanceOf(TransitionResult.Ok::class.java, engine.act(o, Action.CheckItem(ids(id).single())))
        val closed = repo.occurrence(o)!!
        assertEquals(Resolution.SKIPPED to SkipReasons.LIST_EMPTY, closed.resolution to closed.note)
        assertNull(repo.openOccurrence(id))
        sim.checkInvariants()

        sim.runUntil(at(26, 11))
        engine.addItems(id, listOf("B"))
        assertEquals(at(26, 18), sim.open(id).dueAt)
    }

    @Test
    fun `verklickt – der Punkt ist wieder offen und der Reminder geht weiter`() = runTest {
        val id = doku { it.copy(checklist = listOf(ChecklistItem(title = "A"))) }
        val a = ids(id).single()
        engine.act(sim.open(id).id, Action.CheckItem(a))
        assertNull(repo.openOccurrence(id))
        assertTrue(engine.reopenItem(id, a))
        assertEquals(at(26, 18), sim.open(id).dueAt)
        assertFalse(engine.reopenItem(id, a))
        sim.checkInvariants()
    }

    @Test
    fun `Punkt ausserhalb der Sitzung – fertig, der Termin bleibt und wird am Tagesende verpasst (F3)`() = runTest {
        val id = doku()
        val a = ids(id).first()
        sim.act(id, at(26, 18, 5)) { Action.CheckItem(a) }
        val o = sim.open(id)
        assertEquals(at(26, 18), o.dueAt)
        assertTrue(o.id in sim.alarms.set)
        sim.runUntil(at(27, 8))
        assertEquals(Resolution.MISSED, repo.occurrence(o.id)!!.resolution)
        assertEquals(setOf(a), engine.alarmView(sim.open(id).id)!!.done)
    }

    @Test
    fun `ohne Antwort am Ende – Minimum nur mit einem Punkt dieser Sitzung, Zeit hoechstens die maximale Dauer`() = runTest {
        val id = doku()
        val (a, b) = ids(id)
        val first = sim.act(id, at(26, 18)) { Action.Start(listOf(a)) }.id
        sim.act(id, at(26, 18, 10)) { Action.CheckItem(a) }
        sim.act(id, at(26, 18, 10)) { Action.Focus(b) }
        // Phone off over night, right after the last reminder rang.
        sim.runUntil(at(26, 19, 30))
        sim.phoneOff(at(27, 8))
        assertEquals(Resolution.MINIMUM, repo.occurrence(first)!!.resolution)
        assertEquals(listOf(10L, 80L, 0L), worked(id))

        // A done yesterday is no achievement of today.
        val second = sim.act(id, at(27, 18)) { Action.Start(listOf(b)) }.id
        sim.runUntil(at(27, 20))
        assertEquals(Resolution.MISSED, repo.occurrence(second)!!.resolution)
    }

    @Test
    fun `zur Ziel-Dauer fragt die Sitzung nach und bietet erst dann Fertig an (C10i)`() = runTest {
        val id = doku()
        val o = sim.act(id, at(26, 18)) { Action.Start() }.id
        sim.runUntil(at(26, 18, 44).minusSeconds(1))
        val before = engine.alarmView(o)!!
        assertEquals(listOf(SessionAnswer.STILL_ON, SessionAnswer.MINIMUM), before.sessionAnswers)
        assertFalse(before.quickDone)
        assertInstanceOf(TransitionResult.Rejected::class.java, engine.act(o, Action.Complete(minimumOnly = false)))
        // The screen stays open and shows it by itself.
        assertEquals(SessionAnswer.DONE, before.sessionAnswers(at(26, 18, 45)).first())
        assertEquals(before.sessionAnswers, before.sessionAnswers(at(26, 18, 43)))
        sim.runUntil(at(26, 18, 45))
        assertEquals("Mo 18:45 Doku BANNER", sim.rings.last())
        val at45 = engine.alarmView(o)!!
        assertEquals(SessionAnswer.DONE, at45.sessionAnswers.first())
        assertTrue(at45.quickDone)
    }

    @Test
    fun `Zusage – still bis zum Start, dann mit der Auswahl, eine weitere zaehlt als Verschieben (C10c)`() = runTest {
        val id = doku { it.copy(postponeLimit = 1) }
        val (_, b) = ids(id)
        sim.runUntil(at(26, 18))
        val o = sim.open(id).id
        val view = engine.alarmView(o)!!
        assertEquals(listOf(30, 60), view.startLater)
        assertEquals(1, view.postponesLeft)
        assertInstanceOf(TransitionResult.Ok::class.java, engine.startLater(o, 30, listOf(b)))
        assertEquals(at(26, 18, 30), sim.alarms.set[o]!!.first)
        assertEquals(1, engine.alarmView(o)!!.postponesLeft)

        sim.runUntil(at(26, 18, 30))
        assertEquals("Mo 18:30 Doku FULLSCREEN", sim.rings.last())
        val again = engine.alarmView(o)!!
        assertTrue(again.occurrence.startPromised)
        assertEquals(listOf(b), again.chosen.map { it.id })
        assertInstanceOf(TransitionResult.Ok::class.java, engine.startLater(o, 30))
        sim.runUntil(at(26, 19))
        // Used up: neither another promise nor "Später", only starting, skipping or a miss.
        val last = engine.alarmView(o)!!
        assertEquals(emptyList<Int>(), last.startLater)
        assertEquals(emptyList<Int>(), last.snooze)
        assertInstanceOf(TransitionResult.Rejected::class.java, engine.startLater(o, 30))
        // Started without a new choice it takes the promised one.
        assertInstanceOf(TransitionResult.Ok::class.java, engine.start(o))
        assertEquals(b, session(o).current)
        assertEquals(listOf(EventType.SNOOZED, EventType.POSTPONED), repo.events(o).map { it.type }.filter { it == EventType.SNOOZED || it == EventType.POSTPONED })
    }

    @Test
    fun `Zusage hoechstens bis zum Ende des Tages, auch zu einer Uhrzeit`() = runTest {
        val id = doku { it.copy(schedule = Schedule.Daily(LocalTime.of(22, 15))) }
        sim.runUntil(at(26, 22, 15))
        val o = sim.open(id).id
        val view = engine.alarmView(o)!!
        assertEquals(listOf(30), view.startLater)
        assertInstanceOf(TransitionResult.Rejected::class.java, engine.startLater(o, 60))
        assertEquals(at(26, 22, 50), view.startAt(LocalTime.of(22, 50), at(26, 22, 15), ZONE))
        assertNull(view.startAt(LocalTime.of(23, 0), at(26, 22, 15), ZONE))
        assertNull(view.startAt(LocalTime.of(8, 0), at(26, 22, 15), ZONE))
    }

    @Test
    fun `Zusage bei jedem Reminder mit Sitzung, nicht vorab und nicht ohne Sitzung (F2)`() = runTest {
        val id = sim.create(reminder().copy(title = "Training", session = SessionSpec()))
        val plain = sim.create(reminder().copy(title = "Brunnen"))
        assertEquals(emptyList<Int>(), engine.alarmView(sim.open(id).id, early = true)!!.startLater)
        sim.runUntil(at(26, 18))
        assertEquals(listOf(30, 60), engine.alarmView(sim.open(id).id)!!.startLater)
        assertEquals(emptyList<Int>(), engine.alarmView(sim.open(plain).id)!!.startLater)
    }

    // KRITISCH (C10c): mindestens so streng wie der Reminder, auch wenn die Woche schon erreicht ist.
    @Test
    fun `der Alarm der Zusage klingelt auch bei erreichtem Wochenziel`() = runTest {
        val id = doku { it.copy(strictness = Strictness.STRICT, weeklyGoal = WeeklyGoal(target = 1, max = 3)) }
        val a = ids(id).first()
        sim.act(id, at(26, 18)) { Action.Start(listOf(a)) }
        sim.act(id, at(26, 18, 50)) { Action.Complete(minimumOnly = false) }
        sim.runUntil(at(27, 18))
        assertEquals("Di 18:00 Doku SILENT", sim.rings.last())
        engine.startLater(sim.open(id).id, 30)
        sim.runUntil(at(27, 18, 30))
        assertEquals("Di 18:30 Doku ${AlarmLevel.FULLSCREEN_LOUD}", sim.rings.last())
    }

    @Test
    fun `Abbruch zurueckgenommen – der Punkt laeuft weiter`() = runTest {
        val id = doku()
        val (a, b) = ids(id)
        val o = sim.act(id, at(26, 18)) { Action.Start(listOf(a, b)) }.id
        sim.act(id, at(26, 18, 10)) { Action.Focus(b) }
        engine.act(o, Action.Abort)
        assertTrue(repo.work.none { it.endedAt == null })
        sim.runUntil(at(26, 18, 12))
        assertInstanceOf(TransitionResult.Ok::class.java, engine.reopen(o))
        assertEquals(b, session(o).current)
        sim.act(id, at(26, 18, 50)) { Action.Complete(minimumOnly = false) }
        assertEquals(listOf(10L, 40L, 0L), worked(id))
    }

    @Test
    fun `Fertig zurueckgenommen – der letzte Punkt ist wieder offen, die Zeit bleibt`() = runTest {
        val id = doku { it.copy(checklist = listOf(ChecklistItem(title = "A"))) }
        val a = ids(id).single()
        val o = sim.act(id, at(26, 18)) { Action.Start() }.id
        sim.act(id, at(26, 18, 10)) { Action.CheckItem(a) }
        sim.runUntil(at(26, 18, 11))
        assertInstanceOf(TransitionResult.Ok::class.java, engine.reopen(o))
        assertEquals(listOf(a), engine.stock(id)!!.open.map { it.id })
        assertEquals(listOf(10L), worked(id))
        sim.checkInvariants()
    }

    @Test
    fun `waehrend der Sitzung kommen Punkte dazu, keiner geht und die Zeiten bleiben`() = runTest {
        val id = doku()
        sim.act(id, at(26, 18)) { Action.Start() }
        val stored = repo.reminder(id)!!
        assertInstanceOf(SaveResult.Saved::class.java, engine.addItems(id, listOf("D")))
        assertEquals(4, repo.reminder(id)!!.checklist.size)
        assertInstanceOf(SaveResult.Invalid::class.java, engine.save(repo.reminder(id)!!.let { it.copy(checklist = it.checklist.drop(1)) }))
        assertInstanceOf(SaveResult.Invalid::class.java, engine.save(stored.copy(schedule = Schedule.Daily(LocalTime.NOON))))
        assertTrue(sim.open(id).isRunning)
    }

    // KRITISCH: die Haken früherer Runden machen den neuen Vorrat nicht leer.
    @Test
    fun `aus einer Checkliste wird ein Vorrat – alle Punkte sind offen`() = runTest {
        val id = doku { it.copy(checklistKind = ChecklistKind.ROUND) }
        for (item in ids(id)) sim.act(id, at(26, 18)) { Action.CheckItem(item) }
        sim.runUntil(at(26, 20))
        engine.save(repo.reminder(id)!!.copy(checklistKind = ChecklistKind.STOCK))
        assertEquals(3, engine.stock(id)!!.open.size)
        assertEquals(at(27, 18), sim.open(id).dueAt)
        // Saved again, it stays the same stock.
        val first = ids(id).first()
        engine.act(sim.open(id).id, Action.CheckItem(first))
        engine.save(repo.reminder(id)!!.copy(title = "Doku 2", stockSince = null))
        assertEquals(2, engine.stock(id)!!.open.size)
    }

    @Test
    fun `Notiz zum Wiedereinstieg und Punkt teilen (C10g, C10h)`() = runTest {
        val id = doku()
        val (a, b) = ids(id)
        for (day in 26..28) {
            val o = sim.act(id, at(day, 18)) { Action.Start(listOf(a, b)) }.id
            sim.act(id, at(day, 18, 50)) { Action.Complete(minimumOnly = false) }
            assertEquals(listOf(a), engine.toNote(o).map { it.id })
            assertTrue(engine.note(o, a, " Stand $day "))
            assertFalse(engine.note(o, b, "nicht bearbeitet"))
        }
        val item = engine.stock(id)!!.item(a)!!
        assertEquals("Stand 28", item.note)
        assertEquals(3, item.sessions)
        assertTrue(com.avlreminder.core.rules.Stock.askSplit(item))
        engine.keepWhole(id, a)
        // Kept also when the form saves without knowing it.
        engine.save(repo.reminder(id)!!.let { r -> r.copy(checklist = r.checklist.map { it.copy(keepWhole = false) }) })
        assertFalse(com.avlreminder.core.rules.Stock.askSplit(engine.stock(id)!!.item(a)!!))
    }

    @Test
    fun `die Uhr zeigt den Punkt, mit dem sie startet und an dem gearbeitet wird`() = runTest {
        val id = doku()
        val (_, b) = ids(id)
        suspend fun state(): WatchState {
            val today = Overview.today(repo.reminders(), repo.occurrences.values.toList(), sim.clock.now, ZONE)
            val views = mutableListOf<AlarmView>()
            for (open in repo.openOccurrences()) engine.alarmView(open.id)?.let { views += it }
            return Watch.state(today, views, null)
        }
        assertEquals("A", state().startable.single().step)
        val o = sim.act(id, at(26, 18)) { Action.Start(listOf(b)) }.id
        val running = state().sessions.single()
        assertEquals("B", running.step)
        // "Fertig" is not possible yet, but not because of a proof.
        assertFalse(SessionAnswer.DONE in running.answers)
        assertFalse(running.proofOnPhone)
        assertNotNull(repo.occurrence(o))
    }

    @Test
    fun `mehr als 20 offene Punkte werden abgelehnt`() = runTest {
        val id = doku { it.copy(checklist = List(20) { i -> ChecklistItem(title = "P$i") }) }
        assertInstanceOf(SaveResult.Invalid::class.java, engine.addItems(id, listOf("zu viel")))
        engine.act(sim.open(id).id, Action.CheckItem(ids(id).first()))
        assertInstanceOf(SaveResult.Saved::class.java, engine.addItems(id, listOf("passt")))
        assertEquals(Duration.ZERO, engine.stock(id)!!.worked)
    }
}
