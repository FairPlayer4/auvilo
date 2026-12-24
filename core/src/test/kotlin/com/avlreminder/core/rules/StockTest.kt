package com.avlreminder.core.rules

import com.avlreminder.core.at
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.EventType
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.ItemWork
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.reminder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource

/** Checkliste als Vorrat für Sitzungen (Anf. 7.13 C10) als reine Regeln. */
class StockTest {
    @Test
    fun `Vorschlag – angefangene zuerst, die zuletzt bearbeiteten oben, dann die Reihenfolge der Liste (C10b, C10d)`() {
        val view = Stock.view(DOKU, listOf(done(3)), listOf(work(2, 24, 30), work(4, 25, 10), work(3, 23, 60)), NOW)
        assertEquals(listOf(4L, 2L, 1L), view.open.map { it.id })
        assertEquals(4L, view.suggested!!.id)
        assertEquals(1 to 4, view.doneCount to view.total)
        // The time counts also for the point that is done (C10f).
        assertEquals(Duration.ofMinutes(100), view.worked)
        assertTrue(view.item(2)!!.begun)
        assertFalse(view.item(3)!!.begun)
    }

    @Test
    fun `Zeit und Sitzungen je Punkt – mehrere Stuecke einer Sitzung zaehlen als eine, ein offenes bis jetzt`() {
        val pieces = listOf(
            work(1, 24, 10), work(1, 24, 20, hour = 19), work(1, 25, 5),
            ItemWork(occurrenceId = 26, itemId = 1, startedAt = NOW.minus(Duration.ofMinutes(7))),
        )
        val item = Stock.view(DOKU, emptyList(), pieces, NOW).item(1)!!
        assertEquals(Duration.ofMinutes(42), item.worked)
        assertEquals(3, item.sessions)
    }

    @Test
    fun `Zeit je Punkt einer Sitzung fuer den Verlauf, ein offenes Stueck zaehlt noch nicht`() {
        val t = java.time.Instant.EPOCH
        fun piece(item: Long, from: Long, to: Long?) =
            ItemWork(occurrenceId = 1, itemId = item, startedAt = t.plusSeconds(from * 60), endedAt = to?.let { t.plusSeconds(it * 60) })
        val worked = Stock.workedPerItem(listOf(piece(1, 0, 10), piece(2, 10, 15), piece(1, 15, 20), piece(3, 20, null)))
        assertEquals(mapOf(1L to 15L, 2L to 5L, 3L to 0L), worked.mapValues { it.value.toMinutes() })
        assertEquals(t.plusSeconds(1800), Stock.startAt(t, 30))
    }

    @Test
    fun `die neueste Notiz gilt, auch wenn die letzte Sitzung keine hatte (C10g)`() {
        val pieces = listOf(
            work(1, 23, 10).copy(note = "alt", noteAudio = "alt.m4a"), work(1, 24, 10).copy(note = "Kapitel 2 anfangen"), work(1, 25, 10),
        )
        val item = Stock.view(DOKU, emptyList(), pieces, NOW).item(1)!!
        assertEquals("Kapitel 2 anfangen", item.note)
        // Not mixed with the audio of another session.
        assertNull(item.noteAudio)
    }

    // KRITISCH: Aus einer bisherigen Checkliste wird kein Vorrat, der schon leer ist.
    @Test
    fun `Haken aus den Runden vor dem Vorrat zaehlen nicht`() {
        val since = DOKU.copy(stockSince = at(25, 12))
        val rows = listOf(done(1, at(24, 18)), done(2, at(25, 12)), done(3, at(25, 18)))
        assertEquals(listOf(2L, 3L), Stock.done(since, rows).map { it.itemId })
        assertEquals(listOf(1L, 4L), Stock.view(since, rows, emptyList(), NOW).open.map { it.id })
    }

    @Test
    fun `Auswahl – nur offene Punkte dieser Liste, jeder einmal, in der gewaehlten Reihenfolge`() {
        assertEquals(listOf(4L, 1L), Stock.pick(DOKU, listOf(4, 3, 99, 1, 4), done = setOf(3)))
        assertEquals(emptyList<Long>(), Stock.pick(DOKU.copy(checklistKind = ChecklistKind.ROUND), listOf(1), emptySet()))
    }

    @Test
    fun `Punkt teilen – nach drei Sitzungen, nicht fertig, nicht abgelehnt (C10h)`() {
        fun item(sessions: Int, done: Boolean = false, keep: Boolean = false) =
            StockItem(ChecklistItem(1, "X", keepWhole = keep), done = done, sessions = sessions)
        assertFalse(Stock.askSplit(item(2)))
        assertTrue(Stock.askSplit(item(3)))
        assertFalse(Stock.askSplit(item(5, done = true)))
        assertFalse(Stock.askSplit(item(5, keep = true)))
    }

    @Test
    fun `Notiz nur fuer bearbeitete Punkte, die nicht fertig sind`() {
        val pieces = listOf(work(2, 26, 10), work(3, 26, 10, hour = 19), work(2, 26, 5, hour = 20))
        assertEquals(listOf(2L), Stock.toNote(Stock.view(DOKU, listOf(done(3)), pieces, NOW), pieces).map { it.id })
    }

    // KRITISCH: Handy über Nacht aus – die Nacht zählt nicht als Arbeitszeit.
    @Test
    fun `ein Stueck Arbeit endet spaetestens mit der maximalen Dauer`() {
        assertEquals(at(26, 18, 30), Stock.workEnd(SPEC, at(26, 18), at(26, 18, 30)))
        assertEquals(at(26, 19, 30), Stock.workEnd(SPEC, at(26, 18), at(27, 8)))
        assertEquals(at(27, 8), Stock.workEnd(null, at(26, 18), at(27, 8)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("einstellungen")
    fun `was ein Vorrat braucht`(@Suppress("unused") name: String, r: Reminder, problem: String?) {
        assertEquals(listOfNotNull(problem), Validation.problems(r))
    }

    @Test
    fun `nur offene Punkte zaehlen fuer die Grenze, erledigte bleiben fuer den Verlauf`() {
        val many = DOKU.copy(checklist = (1..25L).map { ChecklistItem(it, "P$it") })
        assertEquals(emptyList<String>(), Validation.problems(many))
        assertEquals("Höchstens 20 offene Punkte im Vorrat", Stock.tooManyOpen(many, (1..4L).toSet()))
        assertNull(Stock.tooManyOpen(many, (1..5L).toSet()))
        assertNull(Stock.tooManyOpen(many.copy(checklistKind = ChecklistKind.ROUND), emptySet()))
    }

    // --- Übergänge -------------------------------------------------------------------------

    data class Expected(
        val state: OccurrenceState,
        val event: EventType,
        val resolution: Resolution? = null,
        val currentAt: Instant = DUE_AT,
        val postpones: Int = 0,
        val picked: List<Long> = emptyList(),
        val promised: Boolean = false,
    )

    @ParameterizedTest(name = "{0}")
    @MethodSource("uebergaenge")
    fun `Uebergaenge`(name: String, r: Reminder, o: Occurrence, action: Action, now: Instant, limits: Limits, expected: Expected?) {
        val result = Lifecycle.transition(r, o, action, now, limits)
        if (expected == null) {
            assertInstanceOf(TransitionResult.Rejected::class.java, result, name)
            return
        }
        val ok = assertInstanceOf(TransitionResult.Ok::class.java, result, name)
        val got = ok.occurrence
        assertEquals(expected, Expected(got.state, ok.event.type, got.resolution, got.currentAt, got.postponeCount, got.picked, got.startPromised), name)
    }

    @Test
    fun `die erste Zusage steht als Zusage im Verlauf`() {
        val ok = Lifecycle.transition(DOKU, DUE, Action.StartLater(min(30)), DUE_AT) as TransitionResult.Ok
        assertEquals("Zusage " + min(30), ok.event.detail)
    }

    @Test
    fun `der naechste nach Tagen zaehlt ab dem Ende der Sitzung, nicht ab dem ersten Punkt`() {
        val ok = Lifecycle.transition(DOKU, RUNNING, Action.CheckItem(1), min(10)) as TransitionResult.Ok
        assertNull(ok.occurrence.firstProgressAt)
        val end = Lifecycle.transition(DOKU, RUNNING, Action.Complete(minimumOnly = false), min(50)) as TransitionResult.Ok
        assertNull(end.occurrence.firstProgressAt)
    }

    @Test
    fun `die Nachfrage kommt auch zur Ziel-Dauer, bei anderen Sitzungen nur im Abstand`() {
        // Every 10 min; at 40 min the next one would be at 50, the goal is at 45.
        assertEquals(min(45), Sessions.nextCheck(DOKU, SPEC, DUE_AT, min(40)))
        assertEquals(min(50), Sessions.nextCheck(DOKU.copy(checklistKind = ChecklistKind.ROUND), SPEC, DUE_AT, min(40)))
        // Just reached, also a little early: not asked again right away.
        assertEquals(min(54), Sessions.nextCheck(DOKU, SPEC, DUE_AT, min(44)))
        assertEquals(min(90), Sessions.nextCheck(DOKU, SPEC, DUE_AT, min(85)))
        val asked = RUNNING.copy(nextCheckAt = min(40))
        assertEquals(SessionStep.Check(min(45)), Sessions.step(DOKU, asked, min(40), quiet = false, paused = false))
    }

    @Test
    fun `Fertig steht nur mit der Ziel-Dauer zur Wahl (C10i)`() {
        val before = Sessions.answers(final = false, suggestion = SessionAnswer.STILL_ON, minimum = true, done = false)
        assertEquals(listOf(SessionAnswer.STILL_ON, SessionAnswer.MINIMUM), before)
        assertFalse(Lifecycle.canComplete(DOKU, RUNNING, min(43)))
        assertTrue(Lifecycle.canComplete(DOKU, RUNNING, min(45)))
        // Not without a session, and without a stock as ever.
        assertFalse(Lifecycle.canComplete(DOKU, DUE, min(45)))
        assertTrue(Lifecycle.canComplete(DOKU.copy(checklistKind = ChecklistKind.ROUND), RUNNING, min(1)))
    }

    @Test
    fun `ein Vorrat laesst sich nicht teilen (F6)`() {
        assertEquals(Shared.STOCK, Shared.problem(DOKU, hasOpen = true))
        assertNull(Shared.problem(DOKU.copy(checklistKind = ChecklistKind.ROUND), hasOpen = true))
    }

    companion object {
        private val DUE_AT = at(26, 18)
        private val NOW = at(26, 21)
        private fun min(m: Long): Instant = DUE_AT.plus(Duration.ofMinutes(m))

        /** Every 10 min, at most 90, goal 45 min, minimum 10 min. */
        private val SPEC = SessionSpec(goalMinutes = 45, minimumMinutes = 10)
        private val DOKU = reminder().copy(
            id = 1, title = "Doku", session = SPEC, checklistKind = ChecklistKind.STOCK,
            checklist = listOf(ChecklistItem(1, "A"), ChecklistItem(2, "B"), ChecklistItem(3, "C"), ChecklistItem(4, "D")),
        )
        private val PLANNED = Occurrence(id = 26, reminderId = 1, dueAt = DUE_AT)
        private val DUE = PLANNED.copy(state = OccurrenceState.DUE, firedAt = DUE_AT)
        private val PROMISED = DUE.copy(startPromised = true, picked = listOf(2))
        private val RUNNING = DUE.copy(state = OccurrenceState.RUNNING, startedAt = DUE_AT, picked = listOf(1, 2))
        private val NONE = Limits()
        private val ALL_BUT_D = Limits(itemsDone = mapOf(1L to true, 2L to true, 3L to true))

        private fun done(item: Long, at: Instant = at(25, 18)) = ItemDone(occurrenceId = 25, itemId = item, doneAt = at)

        /** [minutes] of work in the session of [day]. */
        private fun work(item: Long, day: Int, minutes: Long, hour: Int = 18) =
            ItemWork(occurrenceId = day.toLong(), itemId = item, startedAt = at(day, hour), endedAt = at(day, hour).plus(Duration.ofMinutes(minutes)))

        @JvmStatic
        fun einstellungen() = listOf(
            arguments("vollständig", DOKU, null),
            arguments("leer: ruht, neue Punkte kommen später", DOKU.copy(checklist = emptyList()), null),
            arguments("nach Erledigung", DOKU.copy(schedule = Schedule.AfterDone(7, LocalTime.NOON)), null),
            arguments("ohne Sitzung", DOKU.copy(session = null), "Vorrat nur mit „Sitzung mit Timer“"),
            arguments("ohne Ziel-Dauer (F1)", DOKU.copy(session = SessionSpec()), "Vorrat braucht eine Ziel-Dauer der Sitzung"),
            arguments(
                "einmalig", DOKU.copy(schedule = Schedule.Once(LocalDateTime.of(LocalDate.of(2026, 10, 26), LocalTime.NOON))),
                "Vorrat nur mit wiederkehrenden Terminen",
            ),
            arguments("zu viele", DOKU.copy(checklist = List(201) { ChecklistItem(title = "P") }), "Höchstens 200 Punkte im Vorrat, auch erledigte"),
            arguments(
                "Runde wie bisher", DOKU.copy(checklistKind = ChecklistKind.ROUND, checklist = List(21) { ChecklistItem(title = "P") }),
                "Höchstens 20 Checklisten-Punkte",
            ),
        )

        @JvmStatic
        fun uebergaenge() = listOf(
            arguments("Start mit Auswahl", DOKU, DUE, Action.Start(listOf(3, 1)), min(1), NONE,
                Expected(OccurrenceState.RUNNING, EventType.STARTED, picked = listOf(3, 1))),
            arguments("Start ohne offenen Punkt: abgelehnt", DOKU, DUE, Action.Start(listOf(3)), min(1), ALL_BUT_D, null),
            arguments("Punkt außerhalb der Sitzung: Termin bleibt offen (F3)", DOKU, DUE, Action.CheckItem(1), min(1), NONE,
                Expected(OccurrenceState.DUE, EventType.ITEM_DONE)),
            arguments("letzter Punkt außerhalb der Sitzung: beendet nicht", DOKU, DUE, Action.CheckItem(4), min(1), ALL_BUT_D,
                Expected(OccurrenceState.DUE, EventType.ITEM_DONE)),
            arguments("Punkt in der Sitzung: sie läuft weiter", DOKU, RUNNING, Action.CheckItem(1), min(5), NONE,
                Expected(OccurrenceState.RUNNING, EventType.ITEM_DONE, picked = listOf(1, 2))),
            arguments("Liste in der Sitzung leer: Ziel, auch vor der Ziel-Dauer (C10i)", DOKU, RUNNING, Action.CheckItem(4), min(5), ALL_BUT_D,
                Expected(OccurrenceState.DONE, EventType.COMPLETED, Resolution.GOAL, picked = listOf(1, 2))),
            arguments("schon fertig: abgelehnt", DOKU, RUNNING, Action.CheckItem(1), min(5), ALL_BUT_D, null),
            arguments("anderer Punkt, nicht gewählt: kommt dazu (C10b)", DOKU, RUNNING, Action.Focus(4), min(5), NONE,
                Expected(OccurrenceState.RUNNING, EventType.ITEM_STARTED, picked = listOf(1, 2, 4))),
            arguments("anderer Punkt ohne Sitzung: abgelehnt", DOKU, DUE, Action.Focus(4), min(5), NONE, null),
            arguments("fertiger Punkt: nicht mehr dran", DOKU, RUNNING, Action.Focus(1), min(5), ALL_BUT_D, null),
            arguments("Fertig vor der Ziel-Dauer: abgelehnt (C10i)", DOKU, RUNNING, Action.Complete(false), min(30), NONE, null),
            arguments("Fertig mit der Ziel-Dauer", DOKU, RUNNING, Action.Complete(false), min(45), NONE,
                Expected(OccurrenceState.DONE, EventType.COMPLETED, Resolution.GOAL, picked = listOf(1, 2))),
            arguments("Teilschritt wie bisher", DOKU, RUNNING, Action.Complete(true), min(12), NONE,
                Expected(OccurrenceState.DONE, EventType.COMPLETED, Resolution.MINIMUM, picked = listOf(1, 2))),
            arguments("Erledigt ohne Sitzung: abgelehnt", DOKU, DUE, Action.Complete(false), min(5), NONE, null),
            arguments("Rest auf morgen gibt es nicht", DOKU, DUE, Action.DeferRest(at(27, 18)), min(5), NONE, null),

            // C10c, für jeden Reminder mit Sitzung (F2)
            arguments("Zusage: still bis zum Start, zählt wie Später", DOKU, DUE, Action.StartLater(min(30), listOf(2)), DUE_AT, NONE,
                Expected(OccurrenceState.PLANNED, EventType.SNOOZED, currentAt = min(30), picked = listOf(2), promised = true)),
            arguments("Zusage ohne Vorrat", TRAINING, DUE, Action.StartLater(min(30), listOf(2)), DUE_AT, NONE,
                Expected(OccurrenceState.PLANNED, EventType.SNOOZED, currentAt = min(30), promised = true)),
            arguments("Zusage ohne Sitzung: abgelehnt", TRAINING.copy(session = null), DUE, Action.StartLater(min(30)), DUE_AT, NONE, null),
            arguments("Zusage, bevor es klingelt: abgelehnt", DOKU, PLANNED, Action.StartLater(min(30)), min(-60), NONE, null),
            arguments("Zusage in der laufenden Sitzung: abgelehnt", DOKU, RUNNING, Action.StartLater(min(30)), min(5), NONE, null),
            arguments("Zusage in der Vergangenheit: abgelehnt", DOKU, DUE, Action.StartLater(DUE_AT), min(5), NONE, null),
            arguments("Zusage nach der nächsten Uhrzeit: abgelehnt", DOKU, DUE, Action.StartLater(min(30)), DUE_AT, Limits(nextTime = min(30)), null),
            arguments("Zusage nach der Frist: abgelehnt", DOKU, DUE, Action.StartLater(min(30)), DUE_AT, Limits(deadline = min(30)), null),
            arguments("zweite Zusage: Verschieben, die Auswahl bleibt", DOKU, PROMISED, Action.StartLater(min(60)), min(30), NONE,
                Expected(OccurrenceState.PLANNED, EventType.POSTPONED, currentAt = min(60), postpones = 1, picked = listOf(2), promised = true)),
            arguments("zweite Zusage ohne Verschiebung übrig: abgelehnt", NO_MOVES, PROMISED, Action.StartLater(min(60)), min(30), NONE, null),
            arguments("erste Zusage auch ohne Verschiebung übrig", NO_MOVES, DUE, Action.StartLater(min(30)), DUE_AT, NONE,
                Expected(OccurrenceState.PLANNED, EventType.SNOOZED, currentAt = min(30), promised = true)),
            arguments("Später an der Zusage ist auch Verschieben", DOKU, PROMISED, Action.Snooze(Duration.ofMinutes(10)), min(30), NONE,
                Expected(OccurrenceState.PLANNED, EventType.POSTPONED, currentAt = min(40), postpones = 1, picked = listOf(2), promised = true)),
            arguments("Später an der Zusage ohne Verschiebung übrig: abgelehnt", NO_MOVES, PROMISED, Action.Snooze(Duration.ofMinutes(10)), min(30), NONE, null),
            arguments("neues Fenster einer Frist: Zusage vorbei", TRAINING, PROMISED, Action.CloseWindow(at(27, 9)), min(300), NONE,
                Expected(OccurrenceState.PLANNED, EventType.WINDOW_CLOSED, currentAt = at(27, 9), picked = listOf(2))),
        )

        private val TRAINING = reminder().copy(id = 1, title = "Training", session = SPEC)
        private val NO_MOVES = DOKU.copy(postponeLimit = 0)
    }
}
