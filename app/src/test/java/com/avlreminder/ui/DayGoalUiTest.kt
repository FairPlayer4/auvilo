package com.avlreminder.ui

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.rules.DayGoalAnswer
import com.avlreminder.core.rules.DayGoalHint
import com.avlreminder.core.rules.DayPlan
import com.avlreminder.core.rules.Stats
import com.avlreminder.core.usecases.AlarmView
import com.avlreminder.core.usecases.Entry
import com.avlreminder.core.usecases.HistoryDay
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.core.usecases.Today
import com.avlreminder.data.ThemeMode
import com.avlreminder.ui.screens.AlarmContent
import com.avlreminder.ui.screens.AlarmDevices
import com.avlreminder.ui.screens.ReminderForm
import com.avlreminder.ui.screens.ScheduleKind
import com.avlreminder.ui.screens.StatsScreen
import com.avlreminder.ui.screens.templateSummary
import com.avlreminder.ui.screens.toTemplate
import com.avlreminder.ui.screens.withTemplate
import com.avlreminder.ui.theme.AvlTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** V1.4a4: Tagesziel (Anf. 7.37) – Formular, *Heute*, Karte, Alarm, Statistik. */
@RunWith(AndroidJUnit4::class)
class DayGoalUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.of("Europe/Berlin")
    private val day = LocalDate.of(2026, 11, 11) // a Wednesday
    private fun clock(h: Int, m: Int = 0, on: LocalDate = day): Instant = on.atTime(h, m).atZone(zone).toInstant()
    private fun w(from: Int, until: Int) = TimeWindow(LocalTime.of(from, 0), LocalTime.of(until, 0))

    private val goal = Schedule.DayGoal(count = 5, minimum = 3, gapMinutes = 180, windows = listOf(w(7, 22)))
    private val creme = Reminder(id = 1, title = "Creme", schedule = goal, createdAt = clock(0, on = day.minusDays(20)))

    private val log = mutableListOf<String>()
    private val saved = mutableListOf<Reminder>()
    /** The engine is busy until this is called. */
    private val pending = mutableListOf<() -> Unit>()

    private inner class Actions : AppActions {
        override fun save(reminder: Reminder, prep: List<PrepAnswer>, onResult: (SaveResult) -> Unit) {
            saved += reminder
            onResult(SaveResult.Saved(1))
        }
        override fun delete(reminderId: Long) {}
        override fun setActive(reminderId: Long, active: Boolean) {}
        override fun setTheme(mode: ThemeMode) {}
        override fun setAlert(settings: AlertSettings) {}
        override fun openAlarm(occurrenceId: Long) { log += "open $occurrenceId" }
        override fun completeEarly(occurrenceId: Long) { log += "early $occurrenceId" }
        override fun play(path: String) {}
        override fun doneNow(occurrenceId: Long, onDone: () -> Unit) { log += "done $occurrenceId"; pending += onDone }
        override fun answerDayGoal(reminderId: Long, answer: DayGoalAnswer, onDone: () -> Unit) { log += "$answer"; pending += onDone }
    }

    private fun done(id: Long, at: Instant) = Occurrence(
        id = id, reminderId = 1, dueAt = at, state = OccurrenceState.DONE, resolution = Resolution.GOAL, resolvedAt = at, dayTarget = goal.target,
    )

    private fun app(
        now: Instant, reminder: Reminder = creme, open: Occurrence? = null, doneAt: List<Instant> = emptyList(),
        hints: List<DayGoalHint> = emptyList(), route: String = Routes.TODAY,
    ) {
        val resolved = doneAt.mapIndexed { i, at -> done(100L + i, at) }.map { Entry(reminder, it) }
        val entry = open?.let { Entry(reminder, it) }
        val state = AppState(
            today = Today(
                dueNow = listOfNotNull(entry?.takeIf { it.occurrence.state != OccurrenceState.PLANNED }),
                laterToday = listOfNotNull(entry?.takeIf { it.occurrence.state == OccurrenceState.PLANNED }),
                upcoming = emptyList(), resolved = resolved,
            ),
            reminders = listOf(reminder), openByReminder = listOfNotNull(open).associateBy { it.reminderId },
            history = listOf(HistoryDay(day, resolved)), proofs = emptyMap(), theme = ThemeMode.SYSTEM, permissions = emptyList(),
            dayGoalHints = hints,
        )
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(state, Actions(), now, zone, startRoute = route) } }
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun chip(section: String, text: String) =
        compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag(section))).performScrollTo().performClick()

    // --- Formular ----------------------------------------------------------------------------

    @Test
    fun `im Formular ein Tagesziel mit Ruhephase anlegen`() {
        app(clock(12), route = Routes.NEW)
        compose.onNodeWithTag("title").performTextInput("Creme")
        compose.onNodeWithText("Tagesziel").performScrollTo().performClick()
        // What does not go with it is not there (F5).
        listOf("time", "foldGoal", "foldSession", "foldPreNotice", "foldWeek").forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
        chip("dayCount", "5×")
        compose.onNodeWithTag("dayPreview").assertTextEquals("Erstes Mal 08:00 bis 10:00, letztes spätestens 22:00.")
        // The suggested minimum follows the number.
        chip("dayGap", "2 h")
        tap("windowQuiet")
        compose.onNodeWithTag("windowFrom1").performScrollTo().assertTextContains("von 16:00")
        chip("dayWarn", "15 min vorher")
        compose.onNodeWithText("Speichern").performClick()

        val expected = Schedule.DayGoal(count = 5, minimum = 3, gapMinutes = 120, windows = listOf(w(8, 15), w(16, 22)), warnMinutes = 15)
        assertEquals(expected, saved.single().schedule)
    }

    @Test
    fun `die Vorschau sagt, wenn es nicht passt, keine Luft hat oder die Warnung zu früh wäre`() {
        app(clock(12), reminder = creme.copy(schedule = goal.copy(count = 6)), route = Routes.edit(1))
        compose.onNodeWithTag("dayPreview").performScrollTo().assertTextEquals("Ohne Luft: Schon das erste Mal muss um 07:00 sein.")
        chip("dayGap", "4 h")
        compose.onNodeWithTag("dayPreview").performScrollTo().assertTextEquals("So passen nur 4 Mal in den Tag.")
        compose.onNodeWithTag("dayWarnCapped").assertDoesNotExist()
        chip("dayGap", "1 h")
        chip("dayWarn", "60 min vorher")
        compose.onNodeWithTag("dayWarnCapped").performScrollTo().assertTextContains("höchstens 30 min vorher", substring = true)
        compose.onNodeWithText("Sa und So andere Zeiten").performScrollTo().performClick()
        compose.onNodeWithTag("weekendPreview").performScrollTo().assertTextContains("Sa–So: ", substring = true)
    }

    @Test
    fun `das Formular lässt weg, was nicht geht, und behält es für den anderen Takt`() {
        val now = clock(12)
        val before = Reminder(
            id = 1, title = "Übung", schedule = Schedule.Daily(LocalTime.of(18, 0)), minimum = "5 min", createdAt = now,
            session = SessionSpec(goalMinutes = 30), solvedBlockerIsMinimum = true,
        )
        val form = ReminderForm.of(before, day).copy(kind = ScheduleKind.DAY_GOAL, dayGoal = goal)
        val r = form.toReminder(now)!!
        assertEquals(goal, r.schedule)
        assertNull(r.minimum)
        assertNull(r.session)
        assertNull(r.preNotice)
        assertNull(r.arrival)
        assertNull(r.weeklyGoal)
        assertEquals(false, r.solvedBlockerIsMinimum)
        val back = form.copy(kind = ScheduleKind.DAILY).toReminder(now)!!
        assertEquals("5 min", back.minimum)
        assertEquals(SessionSpec(goalMinutes = 30), back.session)
        assertEquals(goal, ReminderForm.of(r, day).dayGoal)
    }

    @Test
    fun `eine Vorlage behält das Tagesziel`() {
        val full = goal.copy(minimum = null, windows = listOf(w(7, 12), w(14, 22)), weekend = listOf(w(9, 23)), warnMinutes = 45)
        val template = ReminderForm.of(creme.copy(schedule = full), day).toTemplate("Creme", clock(12))
        assertEquals(full, ReminderForm.new(clock(12), zone).withTemplate(template).dayGoal)
        assertTrue(templateSummary(template), templateSummary(template).startsWith("5× am Tag, 3 h Abstand, 07:00–12:00 und 14:00–22:00, Sa–So 09:00–23:00"))
        val daily = ReminderForm.of(creme.copy(schedule = Schedule.Daily(LocalTime.NOON)), day).toTemplate("x", clock(12))
        assertNull(daily.dayGoal)
    }

    // --- Heute ---------------------------------------------------------------------------------

    @Test
    fun `Heute zeigt einen Eintrag mit Stand und Luft`() {
        val open = Occurrence(id = 9, reminderId = 1, dueAt = clock(11), currentAt = clock(11), state = OccurrenceState.DUE)
        app(clock(12, 15), open = open, doneAt = listOf(clock(8)))
        compose.onNodeWithText("1 von 5 · noch 45 min Luft").assertExists()
        compose.onNodeWithText("Jetzt fällig").assertDoesNotExist()
        tap("dayMore1")
        assertEquals(listOf("open 9"), log)
    }

    // KRITISCH: Der Doppeltipp darf nicht zwei Male zählen (rememberBusy).
    @Test
    fun `Jetzt gemacht zählt beim Doppeltipp nur einmal`() {
        app(clock(12), open = Occurrence(id = 9, reminderId = 1, dueAt = clock(11), state = OccurrenceState.DUE), doneAt = listOf(clock(8)))
        tap("doneNow1")
        compose.onNodeWithTag("doneNow1").assertIsNotEnabled().performClick()
        assertEquals(listOf("done 9"), log)
        compose.runOnIdle { pending.forEach { it() } }
        compose.onNodeWithTag("doneNow1").assertIsEnabled()
    }

    @Test
    fun `vor dem Mindestabstand fragt Jetzt gemacht nach`() {
        val open = Occurrence(id = 9, reminderId = 1, dueAt = clock(11), state = OccurrenceState.PLANNED)
        app(clock(10), open = open, doneAt = listOf(clock(8)))
        compose.onNodeWithText("1 von 5 · nächstes ab 11:00").assertExists()
        tap("doneNow1")
        compose.onNodeWithText("Erst 2 h her, trotzdem zählen?").assertExists()
        compose.onNodeWithTag("tooSoonNo").performClick()
        assertTrue(log.isEmpty())
        tap("doneNow1")
        compose.onNodeWithTag("tooSoonOk").performClick()
        assertEquals(listOf("done 9"), log)
        tap("dayMore1")
        assertEquals("early 9", log.last())
    }

    @Test
    fun `mit Nachweis führt Jetzt gemacht in den Alarm-Bildschirm`() {
        val photo = creme.copy(proof = com.avlreminder.core.model.ProofSpec(com.avlreminder.core.model.ProofKind.EVIDENCE, photo = true))
        app(clock(12), reminder = photo, open = Occurrence(id = 9, reminderId = 1, dueAt = clock(13), state = OccurrenceState.PLANNED))
        tap("doneNow1")
        assertEquals(listOf("early 9"), log)
    }

    // --- Karte ---------------------------------------------------------------------------------

    private val hint = DayGoalHint(creme, failed = 3, of = 7, usual = 3, lower = goal.copy(count = 3), warn = goal.copy(warnMinutes = 60), stricter = Strictness.STRICT)

    @Test
    fun `die Karte nennt Zahlen und zählt einen Doppeltipp einmal`() {
        app(clock(12), hints = listOf(hint))
        compose.onNodeWithText("An 3 von 7 Tagen nicht geschafft, meist 3 von 5. Woran liegt es?").assertExists()
        compose.onNodeWithText("Ziel zu hoch: auf 3×").assertExists()
        compose.onNodeWithText("Nicht bemerkt: 60 min vorher").assertExists()
        compose.onNodeWithText("Nicht bemerkt: streng").assertExists()
        tap("dayHintLOWER")
        compose.onNodeWithTag("dayHintLOWER").assertIsNotEnabled()
        compose.onNodeWithTag("dayHintKEEP").performClick()
        assertEquals(listOf("LOWER"), log)
    }

    @Test
    fun `Keine Zeit gehabt öffnet nach dem Speichern der Antwort das Formular`() {
        app(clock(12), hints = listOf(hint.copy(lower = null, warn = null, stricter = null)))
        compose.onNodeWithTag("dayHintLOWER").assertDoesNotExist()
        compose.onNodeWithTag("dayHintWARN").assertDoesNotExist()
        compose.onNodeWithTag("dayHintSTRICTER").assertDoesNotExist()
        tap("dayHintTIMES")
        compose.onNodeWithTag("dayPreview").assertDoesNotExist()
        compose.runOnIdle { pending.forEach { it() } }
        compose.onNodeWithTag("dayPreview").assertExists()
    }

    // --- Alarm ---------------------------------------------------------------------------------

    private fun alarm(now: Instant, postponesLeft: Int? = 2, done: Int = 1, last: Instant? = clock(8), snooze: List<Int> = listOf(10), early: Boolean = false, on: LocalDate = day) {
        val ui = AlarmView(
            reminder = creme, minimumAllowed = false, minimumsLeft = null, early = early, snooze = snooze,
            occurrence = Occurrence(id = 9, reminderId = 1, dueAt = clock(11, on = on), state = if (early) OccurrenceState.PLANNED else OccurrenceState.DUE),
            canPostpone = postponesLeft != 0, postponesLeft = postponesLeft, day = DayPlan(goal, on, zone, done, last),
        )
        compose.setContent {
            AvlTheme(dark = true) {
                AlarmContent(
                    ui = ui, now = now, zone = zone, onComplete = { _, _, _ -> log += "complete" }, onSnooze = {},
                    onPostpone = { log += "to ${it.atZone(zone).toLocalTime()}" }, onSkip = { log += "skip $it" },
                    onStartProof = {}, onAbortProof = {}, devices = AlarmDevices(camera = { Text("") }, recorder = { Text("") }, play = {}),
                )
            }
        }
    }

    @Test
    fun `Schieben sagt vorher, was es kostet`() {
        alarm(clock(12, 15))
        compose.onNodeWithText("1 von 5 · noch 45 min Luft").assertExists()
        tap("postpone")
        compose.onNodeWithTag("shiftPLUS_30").assertTextContains("12:45")
        compose.onNodeWithTag("shiftPLUS_60").assertTextContains("dann höchstens 4 von 5")
        compose.onNodeWithTag("shiftSKIP_ONE").assertTextContains("Dieses Mal auslassen")
        compose.onNodeWithText("Kostet es ein Mal, zählt es gegen das Limit: noch 2× heute.").assertExists()
        tap("shiftSKIP_ONE")
        assertEquals(listOf("to 15:15"), log)
    }

    @Test
    fun `mit aufgebrauchtem Limit bleibt frei, was kein Mal kostet`() {
        alarm(clock(12, 15), postponesLeft = 0)
        compose.onNodeWithTag("postpone").performScrollTo().assertIsEnabled()
        tap("postpone")
        compose.onNodeWithTag("shiftPLUS_60").assertIsNotEnabled()
        compose.onNodeWithTag("shiftSKIP_ONE").assertIsNotEnabled()
        tap("shiftPLUS_30")
        assertEquals(listOf("to 12:45"), log)
    }

    @Test
    fun `eine gewählte Uhrzeit, die ein Mal kostet, wird bestätigt`() {
        alarm(clock(12, 45))
        tap("postpone")
        tap("shiftPick")
        // Starts with the first target, 13:15, which costs a time.
        compose.onNodeWithTag("timeOk").performClick()
        compose.onNodeWithText("Dann höchstens 4 von 5.").assertExists()
        assertTrue(log.isEmpty())
        compose.onNodeWithTag("shiftOk").performClick()
        assertEquals(listOf("to 13:15"), log)
    }

    @Test
    fun `auch Später nennt den Preis`() {
        alarm(clock(12, 55))
        compose.onNodeWithText("Später\n+10 min\ndann höchstens 4 von 5").assertExists()
    }

    @Test
    fun `Heute nicht mehr nennt die Folge und nur an dem Tag selbst`() {
        alarm(clock(12, 15))
        tap("skip")
        compose.onNodeWithText("Der Tag zählt nicht als geschafft, die Serie hält aber.").assertExists()
        compose.onNodeWithText("Grund").performTextInput("krank")
        tap("skipOk")
        assertEquals(listOf("skip krank"), log)
    }

    @Test
    fun `Heute nicht mehr nach dem Minimum`() {
        alarm(clock(18, 15), done = 3, last = clock(14))
        tap("skip")
        compose.onNodeWithText("Das Minimum ist geschafft, der Tag zählt.").assertExists()
    }

    @Test
    fun `das erste Mal von morgen beendet nicht den heutigen Tag`() {
        alarm(clock(22, 30), early = true, on = day.plusDays(1), done = 0)
        compose.onNodeWithTag("skip").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `Erledigt vor dem Mindestabstand fragt auch im Alarm nach`() {
        alarm(clock(9, 30), early = true)
        tap("complete")
        compose.onNodeWithText("Erst 1 h 30 min her, trotzdem zählen?").assertExists()
        assertTrue(log.isEmpty())
        compose.onNodeWithTag("tooSoonOk").performClick()
        assertEquals(listOf("complete"), log)
    }

    // --- Statistik -----------------------------------------------------------------------------

    @Test
    fun `die Statistik zählt die Tage der Woche`() {
        // Sunday before (the first day is neutral), Monday reached, Tuesday not.
        val times = listOf(-3L to 1, -2L to 3, -1L to 1).flatMap { (d, n) -> (0 until n).map { clock(7 + 3 * it, on = day.plusDays(d)) } }
        val stats = Stats.of(creme, times.mapIndexed { i, at -> done(i + 1L, at) }, clock(6), zone)
        compose.setContent { AvlTheme(dark = false) { StatsScreen(creme, stats, null, onBack = {}) } }
        compose.onNodeWithTag("days").assertTextEquals("1 von 2 Tagen geschafft")
    }
}
