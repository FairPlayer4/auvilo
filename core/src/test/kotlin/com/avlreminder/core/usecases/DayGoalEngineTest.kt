package com.avlreminder.core.usecases

import com.avlreminder.core.FakeRepository
import com.avlreminder.core.ZONE
import com.avlreminder.core.at
import com.avlreminder.core.model.Character
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.DayTarget
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.PostponePeriod
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.core.ports.AlarmKind
import com.avlreminder.core.reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.rules.DayGoalAnswer
import com.avlreminder.core.rules.DayResult
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.SkipReasons
import com.avlreminder.core.rules.Stats
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.scenarios.Simulation
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun w(from: Int, until: Int) = TimeWindow(LocalTime.of(from, 0), LocalTime.of(until, 0))
private val CREME = Schedule.DayGoal(count = 5, minimum = 3, gapMinutes = 180, windows = listOf(w(7, 22)))
private val PAUSE = CREME.copy(windows = listOf(w(7, 12), w(14, 22)))

/** Tagesziel im Ablauf der Engine (Anf. 7.37, design.md 10.3). 2026-10-26 ist ein Montag. */
class DayGoalEngineTest {
    private val sim = Simulation(at(26, 6))
    private val engine get() = sim.engine
    private val repo: FakeRepository get() = sim.repo

    private suspend fun creme(goal: Schedule.DayGoal = CREME, edit: (Reminder) -> Reminder = { it }): Long =
        sim.create(edit(reminder(goal, created = at(26, 6)).copy(title = "Creme", strictness = Strictness.NORMAL)))

    private suspend fun open(id: Long): Occurrence = repo.openOccurrence(id)!!
    private suspend fun done(id: Long, at: Instant) = sim.act(id, at) { Action.Complete(minimumOnly = false) }
    private suspend fun status(id: Long) = engine.dayGoals().single { it.first.id == id }.second
    private suspend fun view(id: Long) = engine.alarmView(open(id).id)!!
    private suspend fun act(id: Long, action: Action) = engine.act(open(id).id, action)

    @Test
    fun `erst still, dann Alarm, dann ist ein Mal verloren und es ist wieder still`() = runTest {
        val id = creme()
        sim.runUntil(at(26, 13, 5))
        assertEquals(
            listOf(
                "Mo 07:00 Creme SILENT", "Mo 09:30 Creme FULLSCREEN", "Mo 10:00 Creme SILENT",
                "Mo 12:30 Creme FULLSCREEN", "Mo 13:00 Creme SILENT",
            ),
            sim.rings.filter { r -> listOf("07:00", "09:30", "10:00", "12:30", "13:00").any { it in r } },
        )
        assertTrue(sim.rings.none { "10:1" in it || "11:" in it }) { "${sim.rings}" }
        assertEquals(3, status(id).plan.possible(sim.clock.now))
        sim.checkInvariants()
    }

    @Test
    fun `nach dem Erledigen kommt das nächste Mal einen Abstand später, nach dem Ziel morgen`() = runTest {
        val id = creme()
        listOf(7, 10, 13, 16).forEach { done(id, at(26, it, 10)) }
        assertEquals(at(26, 19, 10), open(id).currentAt)
        assertEquals(4, status(id).plan.done)
        done(id, at(26, 19, 30))
        assertEquals(at(27, 7), open(id).currentAt)
        assertEquals("5 von 5 · geschafft", Digests.day(status(id), sim.clock.now))
        // Noch einmal, obwohl das Ziel erreicht ist: zählt heute, nicht morgen.
        done(id, at(26, 21))
        assertEquals(6, status(id).plan.done)
        assertEquals(at(27, 7), open(id).currentAt)
        assertEquals(DayTarget(5, 3), repo.lastDone(id)!!.dayTarget)
        assertEquals(listOf(DayResult.GOAL), Stats.of(repo.reminder(id)!!, repo.recentResolved(id, 50), sim.clock.now, ZONE).days!!.map { it.result })
        sim.checkInvariants()
    }

    @Test
    fun `der stille Hinweis stellt keinen Wecker, erst der Alarm`() = runTest {
        val id = creme()
        assertEquals(AlarmKind.EXACT, sim.alarms.set[open(id).id]!!.second)
        sim.runUntil(at(26, 7, 1))
        assertEquals(at(26, 9, 30), sim.alarms.set[open(id).id]!!.first)
        assertEquals(AlarmKind.ALARM_CLOCK, sim.alarms.set[open(id).id]!!.second)
        sim.runUntil(at(26, 9, 59))
        // Kurz vor „spätestens“ zeigt der nächste Alarm nur noch still, was verloren ist.
        assertEquals(at(26, 10), sim.alarms.set[open(id).id]!!.first)
        assertEquals(AlarmKind.EXACT, sim.alarms.set[open(id).id]!!.second)
    }

    @Test
    fun `still wird es genau an spätestens, nicht erst mit der nächsten Runde`() = runTest {
        // It rings 9:35, 9:45, 9:55; the round after that would be 10:05.
        val id = creme(CREME.copy(warnMinutes = 25))
        sim.runUntil(at(26, 9, 56))
        assertEquals(at(26, 10), sim.alarms.set[open(id).id]!!.first)
        sim.runUntil(at(26, 10, 6))
        assertTrue("Mo 10:00 Creme SILENT" in sim.rings) { "${sim.rings}" }
        assertTrue(sim.rings.none { "10:05" in it }) { "${sim.rings}" }
    }

    @Test
    fun `die Ruhephase räumt den Hinweis weg und holt ihn danach wieder`() = runTest {
        val id = creme(PAUSE)
        done(id, at(26, 7, 10))
        sim.runUntil(at(26, 11, 59))
        val o = open(id).id
        assertTrue(o in sim.showing)
        sim.runUntil(at(26, 12, 1))
        assertFalse(o in sim.showing)
        assertEquals(OccurrenceState.PLANNED, open(id).state)
        assertEquals(at(26, 14), open(id).currentAt)
        assertEquals(o, open(id).id)
        sim.runUntil(at(26, 14, 1))
        assertTrue(o in sim.showing)
        sim.checkInvariants()
    }

    @Test
    fun `am Ende des letzten Zeitraums ist höchstens ein Mal verpasst`() = runTest {
        val id = creme()
        done(id, at(26, 7, 10))
        sim.runUntil(at(26, 22, 1))
        assertEquals(1, repo.recentResolved(id, 50).count { it.resolution == Resolution.MISSED })
        assertEquals(at(27, 7), open(id).currentAt)
        assertEquals("1 von 5 · heute nicht mehr", Digests.day(status(id), sim.clock.now))
        assertTrue(sim.showing.isEmpty())
        sim.checkInvariants()
    }

    @Test
    fun `Handy über Nacht aus - gestern verpasst, heute geht es sofort weiter`() = runTest {
        val id = creme()
        sim.runUntil(at(26, 8))
        sim.clock.now = at(27, 8)
        engine.sync()
        assertEquals(listOf(Resolution.MISSED), repo.recentResolved(id, 50).map { it.resolution })
        assertEquals(at(27, 8), open(id).currentAt)
        assertEquals(0, status(id).plan.done)
        assertFalse(status(id).ended)
        sim.checkInvariants()
    }

    @Test
    fun `Handy in der Ruhephase und darüber hinaus aus - es zeigt sich gleich wieder`() = runTest {
        val id = creme(PAUSE)
        sim.runUntil(at(26, 11))
        sim.clock.now = at(26, 15)
        engine.sync()
        assertEquals(at(26, 15, 2), open(id).currentAt)
        sim.runUntil(at(26, 15, 5))
        assertTrue(open(id).id in sim.showing)
        assertTrue(repo.recentResolved(id, 50).isEmpty())
    }

    // --- Shifting ----------------------------------------------------------------------------

    @Test
    fun `Schieben ist frei, solange kein Mal verloren geht, sonst zählt es gegen das Limit des Tages`() = runTest {
        val id = creme { it.copy(postponeLimit = 1) }
        sim.runUntil(at(26, 7, 1))
        assertInstanceOf(TransitionResult.Ok::class.java, act(id, Action.Postpone(at(26, 8))))
        assertEquals(0, open(id).postponeCount)
        assertEquals(EventType.SNOOZED, repo.events(open(id).id).last().type)
        sim.runUntil(at(26, 8, 1))
        // Einen Abstand weiter kostet jetzt ein Mal.
        val targets = view(id).postponeTargets(sim.clock.now, ZONE)
        assertEquals(listOf(PostponeTarget.Kind.PLUS_30, PostponeTarget.Kind.PLUS_60, PostponeTarget.Kind.SKIP_ONE), targets.map { it.kind })
        assertEquals(listOf(null, null, 4), targets.map { it.possible })
        assertInstanceOf(TransitionResult.Ok::class.java, act(id, Action.Postpone(targets.last().at)))
        assertEquals(1, open(id).postponeCount)
        assertEquals(EventType.POSTPONED, repo.events(open(id).id).last().type)
        // Das Limit ist aufgebraucht: Kostenloses geht weiter, auch für das nächste Mal des Tages.
        done(id, at(26, 11, 10))
        sim.runUntil(at(26, 14, 11))
        assertEquals(0, open(id).postponeCount)
        assertEquals(listOf(true, true, false), view(id).postponeTargets(sim.clock.now, ZONE).map { it.allowed })
        assertInstanceOf(TransitionResult.Rejected::class.java, act(id, Action.Postpone(at(26, 17, 11))))
        assertInstanceOf(TransitionResult.Ok::class.java, act(id, Action.Postpone(at(26, 14, 41))))
        // Morgen gilt es neu.
        listOf(Triple(26, 14, 45), Triple(26, 17, 50), Triple(26, 20, 55)).forEach { (d, h, m) -> done(id, at(d, h, m)) }
        sim.runUntil(at(27, 8, 1))
        assertEquals(listOf(true, true, true), view(id).postponeTargets(sim.clock.now, ZONE).map { it.allowed })
    }

    @Test
    fun `das Limit pro Woche gilt über die Tage`() = runTest {
        val id = creme { it.copy(postponeLimit = 1, postponePeriod = PostponePeriod.WEEK) }
        sim.runUntil(at(26, 8, 1))
        act(id, Action.Postpone(at(26, 11, 1)))
        sim.runUntil(at(27, 8, 1))
        assertFalse(view(id).postponeTargets(sim.clock.now, ZONE).last().allowed)
    }

    @Test
    fun `Später kostet kurz vor spätestens ein Mal`() = runTest {
        val id = creme { it.copy(postponeLimit = 0) }
        sim.runUntil(at(26, 9, 45))
        assertTrue(10 in view(id).snooze)
        sim.runUntil(at(26, 9, 55))
        assertEquals(emptyList<Int>(), view(id).snooze)
        assertInstanceOf(TransitionResult.Rejected::class.java, act(id, Action.Snooze(Duration.ofMinutes(10))))
        repo.saveReminder(repo.reminder(id)!!.copy(postponeLimit = null))
        assertInstanceOf(TransitionResult.Ok::class.java, act(id, Action.Snooze(Duration.ofMinutes(10))))
        assertEquals(1, open(id).postponeCount)
        assertEquals(4, view(id).day!!.possible(sim.clock.now.plus(Duration.ofMinutes(10))))
    }

    @Test
    fun `in eine Ruhephase schieben heißt an ihr Ende, nach dem letzten Zeitraum geht es nicht`() = runTest {
        val id = creme(PAUSE)
        done(id, at(26, 7, 10))
        sim.runUntil(at(26, 11, 30))
        val targets = view(id).postponeTargets(sim.clock.now, ZONE)
        // 12:00, 12:30 und 14:30: die ersten beiden sind 14:00.
        assertEquals(listOf(at(26, 14), at(26, 14, 30)), targets.map { it.at })
        act(id, Action.Postpone(at(26, 13)))
        assertEquals(at(26, 14), open(id).currentAt)
        assertInstanceOf(TransitionResult.Rejected::class.java, act(id, Action.Postpone(at(26, 22))))
        assertInstanceOf(TransitionResult.Rejected::class.java, act(id, Action.Postpone(at(26, 11))))
        assertNull(view(id).shiftTo(at(26, 11), sim.clock.now))
        assertEquals(PostponeTarget.Kind.TIME, view(id).shiftTo(at(26, 15), sim.clock.now)!!.kind)
    }

    @Test
    fun `vorab geschoben zählt ab der geplanten Zeit`() = runTest {
        val id = creme()
        done(id, at(26, 7, 10))
        sim.clock.now = at(26, 8)
        val targets = engine.alarmView(open(id).id, early = true)!!.postponeTargets(at(26, 8), ZONE)
        assertEquals(listOf(at(26, 10, 40), at(26, 11, 10), at(26, 13, 10)), targets.map { it.at })
        assertEquals(listOf(null, null, 4), targets.map { it.possible })
    }

    // --- "Heute nicht mehr" ---------------------------------------------------------------------

    @Test
    fun `Heute nicht mehr beendet den Tag und lässt sich zurücknehmen`() = runTest {
        val id = creme()
        listOf(7, 10).forEach { done(id, at(26, it, 10)) }
        val o = sim.act(id, at(26, 13, 20)) { Action.Skip("krank") }.id
        assertEquals(at(27, 7), open(id).currentAt)
        assertTrue(status(id).ended)
        // Der Termin von morgen lässt sich nicht für heute beenden.
        assertInstanceOf(TransitionResult.Rejected::class.java, act(id, Action.Skip("krank")))
        assertInstanceOf(TransitionResult.Ok::class.java, engine.reopen(o))
        assertEquals(at(26, 13, 30), open(id).currentAt)
        assertFalse(status(id).ended)
        sim.checkInvariants()
    }

    @Test
    fun `Zurücknehmen am Rand der Ruhephase und nach dem Tagesende`() = runTest {
        val id = creme(PAUSE)
        val o = done(id, at(26, 11, 55)).id
        assertInstanceOf(TransitionResult.Ok::class.java, engine.reopen(o))
        assertEquals(at(26, 14), open(id).currentAt)
        assertEquals(0, status(id).plan.done)
        val late = done(id, at(26, 21, 55)).id
        assertInstanceOf(TransitionResult.Rejected::class.java, engine.reopen(late))
        assertEquals(1, status(id).plan.done)
    }

    // --- Together with the rest --------------------------------------------------------------

    @Test
    fun `Notaus am Tagesende ist neutral`() = runTest {
        val sim = Simulation(at(26, 6), AlertSettings(alarmsPausedFrom = at(26, 5), alarmsPausedUntil = at(27, 6)))
        val id = sim.create(reminder(CREME, created = at(26, 6)).copy(title = "Creme"))
        sim.runUntil(at(26, 22, 5))
        assertEquals(SkipReasons.EMERGENCY, sim.repo.recentResolved(id, 5).single().note)
        assertTrue(sim.rings.all { "SILENT" in it })
    }

    @Test
    fun `eine Checkliste gibt einen Punkt pro Mal ab`() = runTest {
        val id = creme { it.copy(checklist = listOf("A", "B").map { t -> ChecklistItem(title = t) }) }
        val (a, _) = repo.reminder(id)!!.checklist.map { it.id }
        sim.act(id, at(26, 7, 5)) { Action.CheckItem(a) }
        assertEquals(1, status(id).plan.done)
        assertEquals("B", view(id).nextItem!!.title)
        assertFalse(view(id).canDeferRest)
        assertInstanceOf(TransitionResult.Rejected::class.java, act(id, Action.DeferRest(at(27, 7))))
    }

    @Test
    fun `keine Blocker-Nachfrage und nicht teilbar`() = runTest {
        val id = creme()
        repo.saveReminder(repo.reminder(id)!!.copy(character = Character.OVERCOME))
        repeat(4) { i ->
            sim.runUntil(at(26 + i, 7, 5))
            act(id, Action.Snooze(Duration.ofMinutes(10)))
            sim.runUntil(at(26 + i, 7, 20))
            assertFalse(view(id).askBlocker)
        }
        assertEquals(Shared.DAY_GOAL, Shared.problem(repo.reminder(id)!!, hasOpen = true))
        assertEquals(Shared.DAY_GOAL, Shared.notWhileShared(repo.reminder(id)!!))
        assertNull(Shared.notWhileShared(reminder()))
    }

    // --- Changing it --------------------------------------------------------------------------

    @Test
    fun `ein geänderter Takt gilt sofort, auch wenn es schon klingelte`() = runTest {
        val id = creme()
        listOf(7, 10).forEach { done(id, at(26, it, 10)) }
        sim.runUntil(at(26, 13, 20))
        val before = open(id)
        engine.save(repo.reminder(id)!!.copy(schedule = CREME.copy(count = 2, minimum = null)))
        assertEquals(SkipReasons.SCHEDULE_CHANGED, repo.occurrence(before.id)!!.note)
        // Mit dem neuen Ziel ist heute schon geschafft.
        assertEquals(at(27, 7), open(id).currentAt)
        assertEquals(DayTarget(2, null), open(id).dayTarget)
        assertEquals(DayResult.GOAL, Stats.of(repo.reminder(id)!!, repo.recentResolved(id, 50), sim.clock.now, ZONE).days!!.single().result)
        // Wieder höher: heute geht es weiter.
        engine.save(repo.reminder(id)!!.copy(schedule = CREME))
        assertEquals(at(26, 13, 20), open(id).currentAt)
        assertEquals(CREME.target, open(id).dayTarget)
        sim.checkInvariants()
    }

    @Test
    fun `ohne geänderten Takt bleibt das Geschobene geschoben`() = runTest {
        val id = creme()
        done(id, at(26, 7, 10))
        sim.clock.now = at(26, 8)
        act(id, Action.Postpone(at(26, 11)))
        engine.save(repo.reminder(id)!!.copy(title = "Salbe"))
        assertEquals(at(26, 11), open(id).currentAt)
    }

    @Test
    fun `aus täglich wird ein Tagesziel und umgekehrt`() = runTest {
        val id = sim.create(reminder(Schedule.Daily(LocalTime.of(7, 0)), created = at(26, 6)))
        done(id, at(26, 7, 5))
        engine.save(repo.reminder(id)!!.copy(schedule = CREME))
        assertEquals(at(26, 10, 5), open(id).currentAt)
        assertEquals(1, status(id).plan.done)
        sim.runUntil(at(26, 10, 6))
        engine.save(repo.reminder(id)!!.copy(schedule = Schedule.Daily(LocalTime.of(20, 0))))
        assertEquals(at(26, 20), open(id).currentAt)
        assertNull(open(id).dayTarget)
        assertTrue(engine.dayGoals().isEmpty())
        sim.checkInvariants()
    }

    @Test
    fun `nach einer Pause geht es neu los, die Pause ist neutral`() = runTest {
        val id = creme()
        listOf(7, 10, 13, 16, 19).forEach { done(id, at(26, it, 5)) }
        sim.runUntil(at(27, 7, 5))
        engine.setActive(id, false)
        sim.clock.now = at(29, 9)
        engine.setActive(id, true)
        assertEquals(at(29, 9), open(id).currentAt)
        assertFalse(status(id).ended)
        val streak = Stats.streak(repo.reminder(id)!!, repo.recentResolved(id, 50), at(30, 6), ZONE)!!
        assertEquals(1, streak.current)
        sim.checkInvariants()
    }

    // --- "Passt das Ziel noch?" -----------------------------------------------------------------

    private suspend fun badWeek(): Long {
        val id = creme()
        listOf(7, 10, 13, 16, 19).forEach { done(id, at(26, it, 5)) }
        for (day in 27..29) done(id, at(day, 7, 5)).also { done(id, at(day, 10, 10)) }
        sim.runUntil(at(30, 6))
        return id
    }

    @Test
    fun `nach drei verfehlten Tagen fragt die Karte, jede Antwort gibt vierzehn Tage Ruhe`() = runTest {
        val id = badWeek()
        val hint = engine.dayGoalHints().single()
        assertEquals(listOf(3, 4, 2), listOf(hint.failed, hint.of, hint.usual))
        assertInstanceOf(SaveResult.Saved::class.java, engine.answerDayGoal(id, DayGoalAnswer.LOWER))
        assertEquals(CREME.copy(count = 2, minimum = 2), repo.reminder(id)!!.schedule)
        assertEquals(at(30, 6).plus(Duration.ofDays(14)), repo.reminder(id)!!.hintQuietUntil)
        assertTrue(engine.dayGoalHints().isEmpty())
        assertInstanceOf(SaveResult.Invalid::class.java, engine.answerDayGoal(id, DayGoalAnswer.KEEP))
    }

    @Test
    fun `die anderen Antworten`() = runTest {
        val id = badWeek()
        val before = repo.reminder(id)!!
        suspend fun answer(answer: DayGoalAnswer): Reminder {
            repo.saveReminder(before)
            assertInstanceOf(SaveResult.Saved::class.java, engine.answerDayGoal(id, answer))
            return repo.reminder(id)!!.also { assertNotNull(it.hintQuietUntil) }
        }
        assertEquals(60, (answer(DayGoalAnswer.WARN).schedule as Schedule.DayGoal).warnMinutes)
        assertEquals(Strictness.STRICT, answer(DayGoalAnswer.STRICTER).strictness)
        assertEquals(before.schedule, answer(DayGoalAnswer.TIMES).schedule)
        assertEquals(before, answer(DayGoalAnswer.KEEP).copy(hintQuietUntil = null))
        assertNotEquals(before, repo.reminder(id))
    }

    @Test
    fun `die Übersicht hat eine Zeile je Tagesziel`() = runTest {
        val id = creme()
        done(id, at(26, 7, 5))
        sim.runUntil(at(26, 8))
        val today = Overview.today(repo.reminders(), repo.occurrences.values.toList(), sim.clock.now, ZONE)
        val lines = Digests.goalLines(engine.dayGoals(), sim.clock.now)
        assertEquals(listOf("Creme: 1 von 5 · nächstes ab 10:05"), lines)
        assertEquals(Digest("Heute: 1 Reminder", lines), Digests.morning(today, ZONE, lines))
        assertEquals(lines, Digests.evening(today, emptyList(), sim.clock.now, ZONE, lines).lines)
        sim.runUntil(at(26, 10, 6))
        val due = Overview.today(repo.reminders(), repo.occurrences.values.toList(), sim.clock.now, ZONE)
        assertEquals(emptyList<String>(), Digests.morning(due, ZONE).lines)
    }
}
