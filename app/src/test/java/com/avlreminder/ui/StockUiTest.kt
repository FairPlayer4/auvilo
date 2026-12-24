package com.avlreminder.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.ItemWork
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.rules.SessionAnswer
import com.avlreminder.core.rules.Stock
import com.avlreminder.core.rules.StockView
import com.avlreminder.core.usecases.AlarmView
import com.avlreminder.core.usecases.Entry
import com.avlreminder.core.usecases.HistoryDay
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.core.usecases.SessionView
import com.avlreminder.core.usecases.Today
import com.avlreminder.data.ThemeMode
import com.avlreminder.ui.screens.AlarmContent
import com.avlreminder.ui.screens.AlarmDevices
import com.avlreminder.ui.screens.ItemNote
import com.avlreminder.ui.screens.NoteStep
import com.avlreminder.ui.screens.ReminderForm
import com.avlreminder.ui.screens.SessionMain
import com.avlreminder.ui.theme.AvlTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** V1.4a3: Checkliste als Vorrat (Anf. 7.13 C10) – Alarm, Sitzung, Notiz, *Heute*, Verlauf, Formular. */
@RunWith(AndroidJUnit4::class)
class StockUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-11-11T17:00:00Z") // 18:00 in Berlin
    private val doku = Reminder(
        id = 1, title = "Doku", schedule = Schedule.Daily(LocalTime.of(18, 0)), session = SessionSpec(goalMinutes = 45),
        proof = ProofSpec.CONFIRM, createdAt = now, checklistKind = ChecklistKind.STOCK,
        checklist = listOf(ChecklistItem(1, "Einleitung"), ChecklistItem(2, "Schnittstellen"), ChecklistItem(3, "Glossar")),
    )

    /** One piece of work a day before: 35 min on "Schnittstellen", with its note. */
    private val before = ItemWork(
        id = 1, occurrenceId = 8, itemId = 2, startedAt = now.minus(Duration.ofDays(1)),
        endedAt = now.minus(Duration.ofDays(1)).plus(Duration.ofMinutes(35)), note = "Kapitel 2 anfangen",
    )
    private val done = ItemDone(occurrenceId = 8, itemId = 3, doneAt = now.minus(Duration.ofDays(1)))
    private fun stock(work: List<ItemWork> = listOf(before), done: List<ItemDone> = listOf(this.done), at: Instant = now): StockView =
        Stock.view(doku, done, work, at)

    private val devices = AlarmDevices(camera = { Text("Kamera") }, recorder = { Text("Mikrofon") }, play = {})
    private val log = mutableListOf<String>()

    private fun view(
        occurrence: Occurrence = Occurrence(id = 9, reminderId = 1, dueAt = now, state = OccurrenceState.DUE),
        stock: StockView = stock(), session: SessionView? = null, canComplete: Boolean = false,
    ) = AlarmView(
        reminder = doku, occurrence = occurrence, minimumAllowed = false, minimumsLeft = null, canPostpone = true, postponesLeft = 2,
        canStart = session == null, session = session, stock = stock, canComplete = canComplete, startLater = if (session == null) listOf(30, 60) else emptyList(),
        missedAt = now.plus(Duration.ofHours(5)),
    )

    private fun alarm(ui: AlarmView, at: Instant = now) = compose.setContent {
        AvlTheme(dark = true) {
            AlarmContent(
                ui = ui, now = at, zone = zone, onComplete = { m, _, _ -> log += "complete $m" }, onSnooze = {}, onPostpone = {}, onSkip = {},
                onStartProof = {}, onAbortProof = {}, devices = devices,
                onCheckItem = { id, _ -> log += "check $id" }, onStart = { log += "start $it" },
                onStartLater = { t, items -> log += "later ${Duration.between(now, t).toMinutes()} $items" }, onFocus = { log += "focus $it" },
                onAddItem = { t, done -> log += "add $t"; done(true) },
            )
        }
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test
    fun `der Alarm zeigt angefangene oben mit Zeit und Notiz, ohne Auswahl startet der Vorschlag`() {
        alarm(view())
        compose.onNodeWithText("Woran? · 1 von 3 erledigt · 35 min").assertExists()
        compose.onNodeWithText("bisher 35 min · „Kapitel 2 anfangen“").assertExists()
        compose.onNodeWithTag("pick2").assertIsOn()
        compose.onNodeWithTag("pick1").assertIsOff()
        compose.onNodeWithTag("pick3").assertDoesNotExist()
        // Only the time in a session counts (C10e).
        compose.onNodeWithText("Alles erledigt").assertDoesNotExist()
        tap("start")
        // Another point instead of the suggestion, then both in the order tapped.
        tap("pick1")
        compose.onNodeWithTag("pick2").assertIsOff()
        tap("start")
        tap("pick2")
        tap("startLater60")
        compose.mainClock.advanceTimeBy(1_000)
        tap("tick1")
        assertEquals(listOf("start [2]", "start [1]", "later 60 [1, 2]", "check 1"), log)
    }

    @Test
    fun `der Alarm der Zusage nennt die Auswahl und dass ein weiteres Mal zählt`() {
        alarm(view(Occurrence(id = 9, reminderId = 1, dueAt = now, state = OccurrenceState.DUE, startPromised = true, picked = listOf(1, 2))))
        compose.onNodeWithTag("promised").assertTextContains("Jetzt: Einleitung, Schnittstellen")
        compose.onNodeWithText("Starten").assertExists()
        compose.onNodeWithText("Zum zweiten Mal später zählt als Verschieben, noch 2×.").assertExists()
        tap("start")
        assertEquals(listOf("start [1, 2]"), log)
    }

    @Test
    fun `die Sitzung zeigt den Punkt mit der letzten Notiz, wechselt und nimmt dazu`() {
        val running = Occurrence(id = 9, reminderId = 1, dueAt = now, state = OccurrenceState.RUNNING, startedAt = now, picked = listOf(2))
        val piece = ItemWork(id = 2, occurrenceId = 9, itemId = 2, startedAt = now)
        val session = SessionView(now, now.plus(Duration.ofMinutes(90)), false, SessionAnswer.STILL_ON, null, checkMinutes = 10, current = 2)
        var ui by mutableStateOf(view(running, stock(listOf(before, piece)), session))
        compose.setContent {
            AvlTheme(dark = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SessionMain(
                        ui, ui.session!!, zone, onStillOn = {}, onComplete = {}, onAbort = {}, clock = { now.plus(Duration.ofMinutes(5)) },
                        onFocus = { log += "focus $it" }, onCheck = { log += "check ${it.id}" }, onAddItem = { t, done -> log += "add $t"; done(true) },
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("lastNote").assertTextContains("Letztes Mal: „Kapitel 2 anfangen“")
        compose.onNodeWithText("„Fertig“ gibt es ab 45 min oder wenn die Liste leer ist.").assertExists()
        tap("focus1")
        tap("itemDone")
        compose.onNodeWithTag("newItem").performScrollTo().performTextInput("Anhang")
        tap("addItem")
        assertEquals(listOf("focus 1", "check 2", "add Anhang"), log)

        // KRITISCH: The next point takes the place at once; the second tap of a double tap does not tick it.
        ui = ui.copy(session = session.copy(current = 1))
        compose.waitForIdle()
        tap("itemDone")
        assertEquals(3, log.size)
        compose.mainClock.advanceTimeBy(1_000)
        tap("itemDone")
        assertEquals("check 1", log.last())
    }

    // C10i: Fertig erscheint von selbst, wenn die Ziel-Dauer erreicht ist; die Zeit des Punkts läuft mit.
    @Test
    fun `Antworten und Arbeitszeit gehen mit der Zeit weiter`() {
        val running = Occurrence(id = 9, reminderId = 1, dueAt = now, state = OccurrenceState.RUNNING, startedAt = now, picked = listOf(2))
        val piece = ItemWork(id = 2, occurrenceId = 9, itemId = 2, startedAt = now)
        val stock = stock(listOf(before, piece), at = now)
        val ui = view(running, stock, SessionView(now, now.plus(Duration.ofMinutes(90)), false, SessionAnswer.STILL_ON, null, 10, current = 2))
        assertFalse(SessionAnswer.DONE in ui.sessionAnswers(now.plus(Duration.ofMinutes(30))))
        assertEquals(SessionAnswer.DONE, ui.sessionAnswers(now.plus(Duration.ofMinutes(46))).first())
        assertEquals(Duration.ofMinutes(65), stock.workedUntil(stock.item(2)!!, now.plus(Duration.ofMinutes(30))))
        assertEquals(Duration.ZERO, stock.workedUntil(stock.item(1)!!, now.plus(Duration.ofMinutes(30))))
    }

    // Doppeltipp auf Speichern: nur ein Auftrag, bis das Ergebnis da ist.
    @Test
    fun `die Notiz wird nur einmal gespeichert, Leeres gar nicht`() {
        val saved = mutableListOf<List<ItemNote>>()
        var finish: (() -> Unit)? = null
        compose.setContent {
            AvlTheme(dark = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    NoteStep(
                        "Für das nächste Mal", stock().open, onSave = { notes, done -> saved += notes; finish = done }, onSkip = { log += "skip $it" },
                        recorder = { id, onRecorded -> if (id == 1L) androidx.compose.material3.TextButton({ onRecorded("/n.m4a", 3) }) { Text("Aufnahme") } }, play = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("note2").performScrollTo().performTextInput("  weiter bei 3 ")
        tap("noteSave")
        tap("noteSave")
        assertEquals(listOf(listOf(ItemNote(2, "weiter bei 3", null))), saved)
        compose.runOnIdle { finish!!() }
        compose.onNodeWithText("Aufnahme").performScrollTo().performClick()
        tap("noteSkip")
        assertEquals(listOf("skip [/n.m4a]"), log)
    }

    private inner class FakeActions : AppActions {
        val saved = mutableListOf<Reminder>()
        val pending = mutableListOf<(Boolean) -> Unit>()
        override fun save(reminder: Reminder, prep: List<PrepAnswer>, onResult: (SaveResult) -> Unit) {
            saved += reminder
            onResult(SaveResult.Saved(reminder.id))
        }
        override fun delete(reminderId: Long) {}
        override fun setActive(reminderId: Long, active: Boolean) {}
        override fun setTheme(mode: ThemeMode) {}
        override fun setAlert(settings: AlertSettings) {}
        override fun openAlarm(occurrenceId: Long) {}
        override fun completeEarly(occurrenceId: Long) {}
        override fun play(path: String) {}
        override fun addItem(reminderId: Long, title: String, onResult: (Boolean) -> Unit) { log += "add $reminderId $title"; pending += onResult }
        override fun keepWhole(reminderId: Long, itemId: Long) { log += "keep $itemId" }
        override fun reopenItem(reminderId: Long, itemId: Long, onDone: () -> Unit) { log += "reopen $itemId" }
    }

    private fun state(stock: StockView, today: Today = Today(emptyList(), emptyList(), emptyList(), emptyList())) = AppState(
        today = today, reminders = listOf(doku), openByReminder = emptyMap(), history = emptyList(), proofs = emptyMap(),
        theme = ThemeMode.SYSTEM, permissions = emptyList(), stocks = mapOf(1L to stock),
    )

    private fun app(state: AppState, actions: AppActions, route: String = Routes.TODAY) {
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(state, actions, now, zone, startRoute = route) } }
    }

    // Doppeltipp auf "Dazu": ein Punkt.
    @Test
    fun `leere Liste – Heute fragt nach neuen Punkten`() {
        val actions = FakeActions()
        app(state(stock(done = listOf(1L, 2L, 3L).map { done.copy(itemId = it) })), actions)
        compose.onNodeWithText("Liste leer – neue Punkte?").assertExists()
        compose.onNodeWithTag("newItem").performTextInput("Anhang")
        compose.onNodeWithTag("addItem").performClick()
        compose.onNodeWithTag("addItem").performClick()
        assertEquals(listOf("add 1 Anhang"), log)
        compose.runOnIdle { actions.pending.single()(true) }
        compose.onNodeWithText("Anhang").assertDoesNotExist()
    }

    @Test
    fun `Punkt teilen – Heute fragt, Teilen öffnet den Punkt im Formular`() {
        val pieces = listOf(5L, 6L, 7L).map { before.copy(id = it, occurrenceId = it) }
        val actions = FakeActions()
        app(state(stock(pieces)), actions)
        compose.onNodeWithText("„Schnittstellen“ (Doku) läuft schon über 3 Sitzungen – Punkt teilen?").assertExists()
        compose.onNodeWithTag("keep2").performClick()
        assertEquals(listOf("keep 2"), log)
        compose.onNodeWithTag("split2").performClick()
        compose.onNodeWithTag("splitHint").assertExists()
        compose.onNodeWithTag("effort2").assertTextContains("1 h 45 min in 3 Sitzungen")
        tap("splitAdd")
        compose.onNodeWithTag("item2").performScrollTo().performTextInput("Schnittstellen, Teil 2")
        compose.onNodeWithText("Speichern").performClick()
        assertEquals(listOf("Einleitung", "Schnittstellen", "Schnittstellen, Teil 2", "Glossar"), actions.saved.single().checklist.map { it.title })
        assertTrue(actions.saved.single().isStock)
    }

    @Test
    fun `Heute zeigt den Fortschritt der ganzen Liste (C10f)`() {
        val entry = Entry(doku, Occurrence(id = 9, reminderId = 1, dueAt = now, state = OccurrenceState.DUE))
        app(state(stock(), Today(listOf(entry), emptyList(), emptyList(), emptyList())), FakeActions())
        compose.onNodeWithText("seit 18:00 · 1 von 3 erledigt · 35 min", substring = true).assertExists()
    }

    @Test
    fun `der Verlauf nennt Zeit je Punkt und was fertig wurde`() {
        val o = Occurrence(
            id = 8, reminderId = 1, dueAt = before.startedAt, state = OccurrenceState.DONE, resolution = Resolution.GOAL,
            startedAt = before.startedAt, resolvedAt = before.startedAt.plus(Duration.ofMinutes(47)),
        )
        val state = state(stock()).copy(
            history = listOf(HistoryDay(LocalDate.of(2026, 11, 10), listOf(Entry(doku, o)))),
            itemsDone = mapOf(8L to listOf(done)), work = mapOf(8L to listOf(before)),
        )
        app(state, FakeActions(), Routes.HISTORY)
        compose.onNodeWithText("Sitzung 18:00–18:47 · 47 min · Schnittstellen 35 min, Glossar ✓ 18:00").assertExists()
    }

    @Test
    fun `das Formular – Schalter nur mit Sitzung, fertige Punkte lassen sich wieder öffnen`() {
        val actions = FakeActions()
        app(state(stock()), actions, Routes.edit(1))
        tap("foldChecklist")
        compose.onNodeWithTag("effort3").assertTextContains("✓ fertig")
        tap("reopen3")
        tap("reopen3")
        assertEquals(listOf("reopen 3"), log)
        compose.onNodeWithText("Vorrat – erledigte Punkte kommen nicht wieder").assertExists()
    }

    @Test
    fun `das Formular bildet den Vorrat ab und behält ihn ohne Sitzung`() {
        val form = ReminderForm.of(doku, LocalDate.of(2026, 11, 11))
        assertTrue(form.stock)
        assertEquals(doku.checklist, form.toReminder(now)!!.checklist)
        assertTrue(form.toReminder(now)!!.isStock)
        // Silently a round again, every point done would be open: the engine says what is missing.
        assertTrue(form.copy(session = false).toReminder(now)!!.isStock)
        assertFalse(form.copy(stock = false).toReminder(now)!!.isStock)
    }

    @Test
    fun `der Schalter fehlt ohne Sitzung`() {
        var form by mutableStateOf(doku.copy(session = null, checklistKind = ChecklistKind.ROUND))
        compose.setContent {
            AvlTheme(dark = false) {
                AvlAppUi(state(stock()).copy(reminders = listOf(form), stocks = emptyMap()), FakeActions(), now, zone, startRoute = Routes.edit(1))
            }
        }
        tap("foldChecklist")
        compose.onNodeWithTag("stock").assertDoesNotExist()
        form = form.copy(title = "Doku 2")
        compose.onNodeWithTag("stock").assertDoesNotExist()
    }
}
