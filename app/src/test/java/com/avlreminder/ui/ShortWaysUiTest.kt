package com.avlreminder.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.cloud.CloudPhase
import com.avlreminder.cloud.CloudStatus
import com.avlreminder.core.model.Character
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.usecases.Entry
import com.avlreminder.core.usecases.HistoryDay
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.core.usecases.Today
import com.avlreminder.data.ThemeMode
import com.avlreminder.restore.LocalStatus
import com.avlreminder.restore.WaitingFile
import com.avlreminder.ui.screens.FormPart
import com.avlreminder.ui.screens.PermissionItem
import com.avlreminder.ui.screens.ReminderForm
import com.avlreminder.ui.theme.AvlTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Teil 1 der UX-Etappe (Anf. 7.38, V1.4a5): kurze Wege im Formular, in den Einstellungen und oben auf den Tabs. */
@RunWith(AndroidJUnit4::class)
class ShortWaysUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-12-28T13:20:00Z") // Montag 14:20
    private val log = mutableListOf<String>()
    private val saved = mutableListOf<Reminder>()

    private val actions = object : AppActions {
        override fun save(reminder: Reminder, prep: List<PrepAnswer>, onResult: (SaveResult) -> Unit) {
            saved += reminder
            onResult(SaveResult.Saved(1))
        }
        override fun delete(reminderId: Long) {}
        override fun setActive(reminderId: Long, active: Boolean) {}
        override fun setTheme(mode: ThemeMode) {}
        override fun setAlert(settings: AlertSettings) {}
        override fun openAlarm(occurrenceId: Long) {}
        override fun completeEarly(occurrenceId: Long) {}
        override fun play(path: String) {}
        override fun speak() { log += "sprechen" }
        override fun setArchived(reminderId: Long, archived: Boolean) { log += "archiviert $archived" }
    }

    private val daily = Reminder(id = 1, title = "Tabletten", schedule = Schedule.Daily(LocalTime.of(19, 0)), createdAt = now, character = Character.DOCUMENT)
    private val once = daily.copy(title = "Paket abholen", schedule = Schedule.Once(LocalDateTime.of(2026, 12, 28, 18, 0)))

    private fun state(vararg reminders: Reminder) = AppState(
        today = Today(emptyList(), emptyList(), emptyList(), emptyList()), reminders = reminders.toList(), openByReminder = emptyMap(),
        history = emptyList(), proofs = emptyMap(), theme = ThemeMode.SYSTEM, permissions = emptyList(),
    )

    private var current by mutableStateOf(state())
    private lateinit var dispatcher: OnBackPressedDispatcher

    private fun app(state: AppState, route: String = Routes.TODAY) {
        current = state
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            AvlTheme(dark = false) { AvlAppUi(current, actions, now, zone, startRoute = route) }
        }
    }

    private fun systemBack() {
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    // --- Formular ---

    @Test
    fun `ein neuer Reminder ist einmalig zur naechsten vollen Stunde`() {
        app(state(), Routes.NEW)
        compose.onNodeWithTag("title").performTextInput("Paket abholen")
        compose.onNodeWithText("Speichern").performClick()
        assertEquals(Schedule.Once(LocalDateTime.of(2026, 12, 28, 15, 0)), saved.single().schedule)
    }

    // KRITISCH (UX4): Zurück darf einen getippten Reminder nicht still wegwerfen.
    @Test
    fun `Zurueck fragt nach, wenn etwas getippt ist, mit Geste und mit Pfeil`() {
        app(state(), Routes.NEW)
        compose.onNodeWithTag("title").performTextInput("Arzt anrufen")
        listOf({ systemBack() }, { compose.onNodeWithContentDescription("Zurück").performClick() }).forEach { back ->
            back()
            compose.onNodeWithTag("leaveStay").performClick()
            compose.onNodeWithTag("title").assertTextContains("Arzt anrufen")
        }
        systemBack()
        compose.onNodeWithTag("leaveOk").performClick()
        compose.onNodeWithTag("title").assertDoesNotExist()
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `ohne Aenderung fuehrt Zurueck ohne Frage hinaus`() {
        app(state(daily), Routes.edit(1))
        systemBack()
        compose.onNodeWithTag("leaveOk").assertDoesNotExist()
        compose.onNodeWithTag("title").assertDoesNotExist()
    }

    @Test
    fun `auch Archivieren und Statistik fragen bei Aenderungen erst nach`() {
        app(state(daily.copy(character = Character.OVERCOME)), Routes.edit(1))
        compose.onNodeWithTag("title").performTextInput("Neu ")
        compose.onNodeWithTag("stats").performScrollTo().performClick()
        compose.onNodeWithTag("leaveStay").performClick()
        compose.onNodeWithText("Archivieren").performScrollTo().performClick()
        assertTrue(log.isEmpty())
        compose.onNodeWithTag("leaveOk").performClick()
        assertEquals(listOf("archiviert true"), log)
    }

    @Test
    fun `Gesprochenes steht im Formular und zaehlt als ungespeichert`() {
        app(state(), Routes.spoken("Anna: 1/2 Kuchen", LocalDateTime.of(2026, 12, 28, 16, 5)))
        compose.onNodeWithTag("title").assertTextContains("Anna: 1/2 Kuchen")
        systemBack()
        compose.onNodeWithTag("leaveStay").performClick()
        compose.onNodeWithText("Speichern").performClick()
        val r = saved.single()
        assertEquals("Anna: 1/2 Kuchen", r.title)
        assertEquals(Schedule.Once(LocalDateTime.of(2026, 12, 28, 16, 5)), r.schedule)
        assertEquals(ProofSpec.NONE, r.proof)
    }

    @Test
    fun `das Formular ist kurz, Eingestelltes steht ohne Mehr da`() {
        app(state(daily.copy(goal = "eine Tablette")), Routes.edit(1))
        compose.onNodeWithTag("foldChecklist").assertExists()
        compose.onNodeWithTag("foldGoal").assertExists()
        compose.onNodeWithTag("foldProof").assertDoesNotExist()
        compose.openMore()
        compose.onNodeWithTag("foldProof").assertExists()
        compose.onNodeWithTag("foldSession").assertExists()
    }

    @Test
    fun `was als eingestellt gilt`() {
        val leer = ReminderForm.new(now, zone)
        assertEquals(emptySet<FormPart>(), leer.partsSet())
        // Was die Strenge mitbringt, sagt schon ihre Zeile.
        assertEquals(emptySet<FormPart>(), leer.withStrictness(Strictness.STRICT).partsSet())
        assertEquals(setOf(FormPart.CHARACTER, FormPart.PREP), leer.copy(character = Character.OVERCOME).partsSet())
        assertEquals(setOf(FormPart.PROOF), leer.copy(proof = ProofSpec.PHOTO).partsSet())
        assertEquals(setOf(FormPart.FINE), leer.copy(snoozeMinutes = listOf(5)).partsSet())
        assertEquals(setOf(FormPart.BLOCKER, FormPart.SHARE), leer.partsSet(openBlockers = 1, shared = true))
        // Ein Wochenziel gibt es nicht beim einmaligen Takt.
        assertEquals(emptySet<FormPart>(), leer.copy(weekly = true).partsSet())
    }

    // --- Statistik nur, wo sie etwas sagt (P1c) ---

    @Test
    fun `Statistik oben nur, wo sie etwas sagt, sonst unter Mehr`() {
        app(state(daily), Routes.edit(1))
        compose.onNodeWithTag("stats").assertDoesNotExist()
        compose.openMore()
        compose.onNodeWithTag("stats").performScrollTo().performClick()
        compose.onNodeWithTag("streak").assertExists()
    }

    @Test
    fun `ein einmaliger Reminder hat keine Statistik`() {
        app(state(once), Routes.edit(1))
        compose.openMore()
        compose.onNodeWithTag("stats").assertDoesNotExist()
    }

    // --- Einstellungen ---

    private val ready = CloudPhase.Ready("konto", "geraet", "AB12", unlocked = true, lastBackup = now)

    @Test
    fun `die Gruppen der Einstellungen sind zu und sagen, was gilt`() {
        app(state().copy(cloud = CloudStatus(ready)), Routes.SETTINGS)
        compose.onNodeWithTag("pause1h").assertExists()
        listOf("loudFrom", "cloudBackUp", "showIntro").forEach { compose.onNodeWithTag(it).assertDoesNotExist() }
        compose.onNodeWithText("laut ab 18:00 · Tagesgrenze 23:00").assertExists()
        compose.onNodeWithText("Cloud-Backup an").assertExists()
    }

    @Test
    fun `eine fehlende Berechtigung oeffnet ihre Gruppe`() {
        app(state().copy(permissions = listOf(PermissionItem("Benachrichtigungen", "wofür", granted = false) {})), Routes.SETTINGS)
        compose.onNodeWithTag("grant:Benachrichtigungen").assertExists()
    }

    // KRITISCH: Der Stand der Sicherung kommt nach dem Bildschirm; eine Frage darf nicht zugeklappt bleiben.
    @Test
    fun `eine Frage der Sicherung oeffnet ihre Gruppe, auch wenn sie spaeter kommt`() {
        app(state().copy(cloud = CloudStatus(ready)), Routes.SETTINGS)
        compose.onNodeWithTag("cloudBackUp").assertDoesNotExist()
        current = current.copy(cloud = CloudStatus(ready.copy(paused = true)))
        compose.onNodeWithTag("cloudPaused").assertExists()
    }

    @Test
    fun `die Frage nach dem Passwort der gewaehlten Datei ist zu sehen`() {
        app(state().copy(local = LocalStatus()), Routes.SETTINGS)
        compose.onNodeWithTag("localNone").assertDoesNotExist()
        current = current.copy(local = LocalStatus(waiting = WaitingFile("sicherung.avl", export = false)))
        compose.onNodeWithTag("localNone").assertExists()
    }

    // --- Tabs ---

    @Test
    fun `die Kopfzeile liegt ueber der Liste, nicht auf den Karten`() {
        app(state(*(1..20L).map { daily.copy(id = it, title = "Reminder $it") }.toTypedArray()), Routes.REMINDERS)
        compose.verticalList().performScrollToNode(hasText("Reminder 20"))
        val header = compose.onNodeWithTag("tabHeader").getBoundsInRoot()
        assertTrue(compose.onNodeWithText("Reminder 20").getBoundsInRoot().top >= header.bottom)
        compose.onNodeWithContentDescription("Einstellungen").assertExists()
    }

    @Test
    fun `Mikrofon neben Plus, kein Einkauf mehr`() {
        app(state())
        compose.onNodeWithText("Einkauf").assertDoesNotExist()
        compose.onNodeWithContentDescription("Reminder sprechen").performClick()
        assertEquals(listOf("sprechen"), log)
    }

    // --- Verwerfen ---

    @Test
    fun `im Verlauf heisst ein aufgegebener einmaliger Reminder verworfen, ein Notaus ausgelassen`() {
        fun entry(id: Long, r: Reminder, note: String) = Entry(
            r, Occurrence(id = id, reminderId = r.id, dueAt = now, state = OccurrenceState.CLOSED, resolution = Resolution.SKIPPED, resolvedAt = now, note = note),
        )
        fun history(e: Entry) = state(e.reminder).copy(history = listOf(HistoryDay(LocalDate.of(2026, 12, 28), listOf(e))))
        app(history(entry(1, once, "schon geliefert")), Routes.HISTORY)
        compose.onNodeWithText("verworfen").assertExists()
        current = history(entry(2, once, "Notaus"))
        compose.onNodeWithText("ausgelassen").assertExists()
        current = history(entry(3, daily, "krank"))
        compose.onNodeWithText("ausgelassen").assertExists()
    }
}
