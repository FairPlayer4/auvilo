package com.avlreminder.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.core.model.Arrival
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.core.model.WhenAway
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.rules.Stock
import com.avlreminder.core.usecases.CardAnswers
import com.avlreminder.core.usecases.Overview
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.data.ThemeMode
import com.avlreminder.ui.theme.AvlTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Teil 2 der UX-Etappe (Anf. 7.38 UX7–UX9, V1.4a6): die Karten auf *Heute* und in *Reminder*. */
@RunWith(AndroidJUnit4::class)
class TodayCardsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-12-28T13:20:00Z") // Montag 14:20
    private val log = mutableListOf<String>()
    private var release: (() -> Unit)? = null

    private val actions = object : AppActions {
        override fun save(reminder: Reminder, prep: List<PrepAnswer>, onResult: (SaveResult) -> Unit) {}
        override fun delete(reminderId: Long) {}
        override fun setActive(reminderId: Long, active: Boolean) {}
        override fun setTheme(mode: ThemeMode) {}
        override fun setAlert(settings: AlertSettings) {}
        override fun openAlarm(occurrenceId: Long) { log += "Alarm $occurrenceId" }
        override fun completeEarly(occurrenceId: Long) { log += "vorab $occurrenceId" }
        override fun openProof(occurrenceId: Long) { log += "Nachweis $occurrenceId" }
        override fun play(path: String) {}
        // Answered only by [answer], as the engine takes its time.
        override fun act(occurrenceId: Long, action: Action, onDone: () -> Unit) {
            log += "$occurrenceId $action"
            release = onDone
        }
        override fun untick(occurrenceId: Long, itemId: Long, onDone: () -> Unit) {
            log += "$occurrenceId zurück $itemId"
            release = onDone
        }
    }

    private val list = (1L..6).map { ChecklistItem(it, "Punkt $it") }
    private val daily = Reminder(id = 1, title = "Tabletten", schedule = Schedule.Daily(LocalTime.of(14, 0)), createdAt = now)
    private val due = Occurrence(id = 10, reminderId = 1, dueAt = now.minusSeconds(1200), state = OccurrenceState.DUE)
    private val later = Occurrence(id = 10, reminderId = 1, dueAt = now.plusSeconds(3600))
    private val buttons = CardAnswers(done = true, snooze = listOf(10))

    private fun state(r: Reminder, o: Occurrence, done: List<ItemDone> = emptyList(), answers: CardAnswers = CardAnswers()) = AppState(
        today = Overview.today(listOf(r), listOf(o), now, zone), reminders = listOf(r), openByReminder = mapOf(r.id to o),
        history = emptyList(), proofs = emptyMap(), theme = ThemeMode.SYSTEM, permissions = emptyList(),
        itemsDone = mapOf(o.id to done), cardAnswers = mapOf(o.id to answers),
        stocks = if (r.isStock) mapOf(r.id to Stock.view(r, done, emptyList(), now)) else emptyMap(),
    )

    private fun ticked(vararg items: Long) = items.map { ItemDone(occurrenceId = 10, itemId = it, doneAt = now) }

    private var current by mutableStateOf<AppState?>(null)

    private fun app(state: AppState, route: String = Routes.TODAY) {
        current = state
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(current!!, actions, now, zone, startRoute = route) } }
    }

    private fun answer(state: AppState) {
        compose.runOnIdle {
            release!!()
            current = state
        }
        compose.waitForIdle()
    }

    private fun tap(tag: String) {
        compose.verticalList().performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
    }
    private fun gone(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
    private fun top(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    /** Only to look at, a point belongs to its card: the tap on its place is one on the card. */
    private fun tapOnCard(title: String) {
        compose.verticalList().performScrollToNode(hasText(title))
        compose.onNodeWithText(title, useUnmergedTree = true).performClick()
    }

    // --- Punkte (UX7) ---

    @Test
    fun `drei offene Punkte stehen auf der Karte, der Rest klappt auf`() {
        app(state(daily.copy(checklist = list), later))
        compose.onNodeWithText("0 von 6 erledigt").assertExists()
        listOf(1L, 2L, 3L).forEach { compose.onNodeWithTag("point$it").assertExists() }
        gone("point4")
        compose.onNodeWithText("+3 weitere").assertExists()
        tap("morePoints10")
        list.forEach { compose.onNodeWithTag("point${it.id}").assertExists() }
        compose.onNodeWithText("Weniger").assertExists()
        tap("morePoints10")
        gone("point4")
    }

    // KRITISCH (C11): der Punkt bleibt stehen, sonst rutscht der nächste unter den Finger.
    @Test
    fun `Antippen hakt einmal ab, der Punkt bleibt an seinem Platz und laesst sich zuruecknehmen`() {
        val r = daily.copy(checklist = list)
        app(state(r, due))
        fun belowTitle() = top("point1") - compose.onNodeWithText("Tabletten", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        val place = belowTitle()
        compose.onNodeWithTag("point1").assertIsOff()
        tap("point1")
        tap("point1")
        tap("point2")
        assertEquals(listOf("10 ${Action.CheckItem(1)}"), log)
        answer(state(r, due, ticked(1)))
        assertEquals(place.value, belowTitle().value, 1f)
        assertTrue(top("point1") < top("point2"))
        compose.onNodeWithTag("point1").assertIsOn()
        compose.onNodeWithTag("point4").assertExists()
        compose.onNodeWithText("1 von 6 erledigt").assertExists()
        tap("point1")
        assertEquals("10 zurück 1", log.last())
        assertEquals(2, log.size)
    }

    @Test
    fun `frueher Erledigtes steht am Ende und nur aufgeklappt`() {
        app(state(daily.copy(checklist = list), due, ticked(1)))
        gone("point1")
        tap("morePoints10")
        assertTrue(top("point1") > top("point6"))
    }

    @Test
    fun `mit Nachweis oeffnet der Punkt den Alarm, vor der Zeit Vorab`() {
        val r = daily.copy(checklist = list, proof = ProofSpec.PHOTO)
        app(state(r, due))
        tap("point2")
        compose.runOnIdle { current = state(r, later) }
        tap("point2")
        assertEquals(listOf("Alarm 10", "vorab 10"), log)
    }

    @Test
    fun `ein Tagesziel zeigt seine Punkte, abgehakt wird im Alarm`() {
        val goal = Schedule.DayGoal(5, null, 60, listOf(TimeWindow(LocalTime.of(8, 0), LocalTime.of(20, 0))))
        app(state(daily.copy(schedule = goal, checklist = list), due))
        tap("point1")
        assertEquals(listOf("Alarm 10"), log)
    }

    @Test
    fun `ein Vorrat ist nur zum Ansehen, der Stand steht in einer eigenen Zeile`() {
        val r = daily.copy(checklist = list, checklistKind = ChecklistKind.STOCK, session = SessionSpec())
        app(state(r, due, ticked(1)))
        compose.onNodeWithText("1 von 6 erledigt").assertExists()
        gone("point1")
        tapOnCard("Punkt 2")
        assertEquals(listOf("Alarm 10"), log)
    }

    @Test
    fun `die Liste Reminder zeigt die Punkte nur an`() {
        app(state(daily.copy(checklist = list), later, ticked(2)), Routes.REMINDERS)
        compose.onNodeWithTag("point1", useUnmergedTree = true).assertExists()
        gone("point2")
        tapOnCard("Punkt 1")
        assertTrue(log.isEmpty())
        compose.onNodeWithText("Speichern").assertExists()
    }

    // --- Knöpfe (UX8) ---

    @Test
    fun `Erledigt an der Karte wirkt einmal, auch bei zwei Tipps`() {
        app(state(daily, due, answers = buttons))
        tap("cardDone10")
        tap("cardDone10")
        tap("cardSnooze10/10")
        assertEquals(listOf("10 ${Action.Complete(minimumOnly = false)}"), log)
    }

    @Test
    fun `plus zehn Minuten an der Karte`() {
        app(state(daily, due, answers = buttons))
        compose.onNodeWithText("+10 min").performClick()
        assertEquals(listOf("10 ${Action.Snooze(java.time.Duration.ofMinutes(10))}"), log)
    }

    // KRITISCH (UX8): ohne den Nachweis zählte es als „ohne Nachweis“.
    @Test
    fun `mit Nachweis oeffnet Erledigt den Nachweis`() {
        app(state(daily.copy(proof = ProofSpec.PHOTO), due, answers = buttons.copy(proof = true)))
        tap("cardDone10")
        assertEquals(listOf("Nachweis 10"), log)
    }

    @Test
    fun `eine Sitzung startet von der Karte, vor der Zeit gibt es keine Knoepfe`() {
        val r = daily.copy(session = SessionSpec())
        app(state(r, due, answers = CardAnswers(start = true, done = true)))
        compose.onNodeWithTag("cardDone10").assertExists()
        tap("cardStart10")
        assertEquals(listOf("10 ${Action.Start()}"), log)
        compose.runOnIdle { current = state(r, later) }
        gone("cardStart10")
        gone("cardDone10")
    }

    // --- Ruhigere Karten (UX9) ---

    @Test
    fun `die Uhrzeit steht nur einmal, deutlich gar nicht`() {
        val once = daily.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 12, 28, 15, 20)))
        app(state(once, later))
        compose.onNodeWithText("15:20").assertExists()
        compose.onNodeWithText("einmalig", substring = true).assertDoesNotExist()
        compose.runOnIdle { current = state(once.copy(strictness = Strictness.CLEAR), later) }
        compose.onNodeWithText("deutlich").assertDoesNotExist()
        compose.runOnIdle { current = state(daily.copy(strictness = Strictness.NORMAL), later) }
        compose.onNodeWithText("normal").assertExists()
        compose.runOnIdle { current = state(daily.copy(strictness = Strictness.STRICT), later) }
        compose.onNodeWithText("täglich").assertExists()
        compose.onNodeWithText("streng").assertExists()
    }

    @Test
    fun `in der Liste nennt ein einmaliger seine Zeit einmal, ein verschobener die neue`() {
        val once = daily.copy(schedule = Schedule.Once(LocalDateTime.of(2026, 12, 28, 15, 20)))
        app(state(once, later), Routes.REMINDERS)
        compose.onNodeWithText("einmalig Mo 28.12. 15:20").assertExists()
        compose.runOnIdle { current = state(once, later.copy(currentAt = now.plusSeconds(7200), postponeCount = 1)) }
        compose.onNode(hasText("einmalig Mo 28.12. 15:20 · nächstes: 16:20")).assertExists()
    }

    @Test
    fun `der Takt ohne die Uhrzeit`() {
        fun rhythm(s: Schedule, arrival: Arrival? = null) = Format.rhythm(daily.copy(schedule = s, arrival = arrival))
        val nine = LocalTime.of(9, 0)
        assertNull(rhythm(Schedule.Once(LocalDateTime.of(2026, 12, 28, 15, 20))))
        assertEquals("täglich", rhythm(Schedule.Daily(listOf(nine, LocalTime.of(12, 0)))))
        assertEquals("Mo–Mi", rhythm(Schedule.Weekdays(nine, setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY))))
        assertEquals("alle 3 Tage nach Erledigung", rhythm(Schedule.AfterDone(3, nine)))
        assertEquals("bis Mi 30.12. 18:00", rhythm(Schedule.Deadline(LocalDateTime.of(2026, 12, 30, 18, 0), DayOfWeek.entries.toSet(), nine, LocalTime.of(20, 0))))
        assertEquals("täglich · bei Ankunft zuhause, sonst klingeln", rhythm(Schedule.Daily(nine), Arrival(1, WhenAway.RING, leadMinutes = 0)))
        assertEquals("wenn ich zuhause bin", rhythm(Schedule.OnArrival, Arrival(1)))
    }
}
