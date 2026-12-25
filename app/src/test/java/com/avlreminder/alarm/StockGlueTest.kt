package com.avlreminder.alarm

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.TestClock
import com.avlreminder.alarm.Notifications.Button
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.rules.SessionAnswer
import com.avlreminder.graph
import com.avlreminder.settle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.time.Instant
import java.time.LocalTime

/** Checkliste als Vorrat (Anf. 7.13 C10) durch die echten Komponenten: Alarm-Activity, Benachrichtigung, Receiver. */
@RunWith(AndroidJUnit4::class)
class StockGlueTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph
    private val repo = graph.repository
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        TestClock.at()
        ShadowLooper.idleMainLooper()
    }

    @After
    fun tearDown() {
        graph.settle()
        notifications.cancelAll()
        TestClock.reset()
    }

    /** "Doku" with A, B, C that rings; the occurrence and the ids of the points. */
    private fun doku(): Pair<Long, List<Long>> = runBlocking {
        val id = repo.saveReminder(
            Reminder(
                title = "Doku", schedule = Schedule.Daily(LocalTime.of(18, 0)), createdAt = TestClock.now().minus(Duration.ofDays(3)),
                session = SessionSpec(goalMinutes = 45, minimumMinutes = 10), checklistKind = ChecklistKind.STOCK,
                checklist = listOf("A", "B", "C").map { ChecklistItem(title = it) },
            ),
        )
        val o = repo.saveOccurrence(
            Occurrence(reminderId = id, dueAt = TestClock.now().minusSeconds(60), state = OccurrenceState.DUE, firedAt = TestClock.now().minusSeconds(60)),
        )
        o to repo.reminder(id)!!.checklist.map { it.id }
    }

    private fun stored(o: Long) = runBlocking { repo.occurrence(o)!! }
    private fun work(o: Long) = runBlocking { repo.work(o) }
    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun enabled(tag: String) =
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().any { SemanticsProperties.Disabled !in it.config }
    /** Robolectric does not destroy a finished activity by itself. */
    private fun finishing(scenario: ActivityScenario<AlarmActivity>): Boolean {
        var finishing = false
        scenario.onActivity { finishing = it.isFinishing }
        return finishing
    }
    private fun waitFor(tag: String) = compose.waitUntil(5_000) { shown(tag) }
    private fun tap(tag: String) {
        waitFor(tag)
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    // KRITISCH (C10b, C10g): Auswahl, Wechsel und die Notiz am Ende; der Bildschirm wird dabei neu aufgebaut.
    @Test
    fun `Auswahl, Wechsel, Ende mit Notiz auch nach einem Neuaufbau`() {
        val (o, items) = doku()
        val (a, b, c) = items
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o)).use { scenario ->
            // Tapping another point takes that one instead of the suggested first.
            tap("pick$b")
            tap("start")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).isRunning }
            assertEquals(listOf(b), stored(o).picked)
            tap("focus$c")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); work(o).lastOrNull()?.itemId == c }
            // "Fertig" only from the goal duration on (C10i).
            assertFalse(shown("sessionDone"))
            // The screen shows the new point, and its button is free again.
            compose.waitUntil(5_000) { !shown("focus$c") && enabled("itemDone") }
            tap("itemDone")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); runBlocking { repo.itemsDone(o) }.map { it.itemId } == listOf(c) }
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); work(o).last().let { it.itemId == b && it.endedAt == null } }

            tap("abort")
            waitFor("abortConfirm")
            compose.onNodeWithTag("abortConfirm").performClick() // a dialog, nothing to scroll
            waitFor("noteStep")
            assertEquals(Resolution.ABORTED, stored(o).resolution)
            // Only for the point worked on and not done.
            assertTrue(shown("note$b"))
            assertFalse(shown("note$c"))
            assertFalse(shown("note$a"))
            compose.onNodeWithTag("note$b").performTextInput("weiter bei Kapitel 2")
            scenario.recreate()
            waitFor("noteStep")
            tap("noteSave")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); work(o).any { it.note != null } }
            assertEquals(listOf(b to "weiter bei Kapitel 2"), work(o).filter { it.note != null }.map { it.itemId to it.note })
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); finishing(scenario) }
        }
    }

    // KRITISCH (C10a): Der letzte Punkt ohne Sitzung schließt den Termin; der Bildschirm darf nicht stehen bleiben.
    @Test
    fun `alle Punkte im Alarm fertig – der Termin ist ausgelassen und der Bildschirm geht zu`() {
        val (o, items) = doku()
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o)).use { scenario ->
            for (item in items) {
                waitFor("tick$item")
                compose.waitUntil(5_000) { enabled("tick$item") }
                tap("tick$item")
                compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); runBlocking { repo.itemsDone(o) }.any { it.itemId == item } }
            }
            assertEquals(Resolution.SKIPPED, stored(o).resolution)
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); finishing(scenario) }
        }
    }

    @Test
    fun `die Zusage aus dem Alarm beendet das Klingeln und merkt sich die Auswahl`() {
        val (o, items) = doku()
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o)).use {
            tap("pick${items[1]}")
            tap("pick${items[2]}")
            tap("startLater30")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).startPromised }
        }
        val after = stored(o)
        assertEquals(OccurrenceState.PLANNED, after.state)
        assertEquals(listOf(items[1], items[2]), after.picked)
        assertTrue("${after.currentAt}", Duration.between(TestClock.now(), after.currentAt).toMinutes() in 28..30)
    }

    // Der echte Knopf der Benachrichtigung; zwei Knöpfe mit verschiedenen Minuten bleiben getrennt.
    @Test
    fun `In 30 min und Ich starte jetzt aus der Benachrichtigung`() {
        val (o, items) = doku()
        val view = runBlocking { graph.withEngine { it.alarmView(o) } }!!
        Notifications.show(context, AlarmInfo.of(view), quiet = false)
        val n = shadowOf(notifications).getNotification(Notifications.id(o))
        assertEquals(listOf("Ich starte jetzt", "In 30 min", "In 60 min"), n.actions.map { it.title.toString() })
        assertEquals("Vorschlag: A", n.extras.getString(Notification.EXTRA_TEXT))

        val before = Instant.ofEpochMilli(TestClock.now().toEpochMilli()) // Room keeps milliseconds; else it is 29 min now and then
        n.actions[1].actionIntent.send()
        compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).startPromised }
        graph.settle()
        assertEquals(30, Duration.between(before, stored(o).currentAt).toMinutes())

        n.actions[0].actionIntent.send()
        compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).isRunning }
        graph.settle()
        assertEquals(listOf(items[0]), stored(o).picked)
        assertEquals(items[0], work(o).single().itemId)
    }

    @Test
    fun `Knöpfe und Text je nach Lage, vollständig durch den Intent des Alarmdienstes`() {
        val start = Instant.ofEpochMilli(TestClock.now().toEpochMilli()) // the intent carries milliseconds
        val alarm = AlarmInfo(1, "Doku", "Vorschlag: A", quickDone = false, snooze = listOf(10), canStart = true, startLater = listOf(30, 60))
        val training = alarm.copy(quickDone = true)
        val early = AlarmInfo(1, "Doku", null, quickDone = true, session = SessionCheck(start, final = false, minimum = true, suggestion = SessionAnswer.STILL_ON, done = false))
        // With "Fertig" too: false is also what a missing field reads as.
        val ready = early.copy(session = early.session!!.copy(done = true))
        for (info in listOf(alarm, training, early, ready)) assertEquals(info, AlarmInfo.of(info.toBundle()))

        val later = listOf(Button.Start, Button.StartLater(30), Button.StartLater(60))
        assertEquals(later, Notifications.buttons(alarm).phone)
        // On the watch nothing is lost (F2).
        assertEquals(later + Button.Done + Button.Snooze(10), Notifications.buttons(training).watch)
        // Before the goal duration no "Fertig", but "Teilschritt" stays.
        assertEquals(listOf(Button.StillOn, Button.Minimum, Button.Abort), Notifications.buttons(early).phone)
    }

    @Test
    fun `die laufende Benachrichtigung nennt den Punkt und bietet Fertig erst ab der Ziel-Dauer`() {
        val (o, items) = doku()
        runBlocking { graph.withEngine { it.start(o, listOf(items[2])) } }
        fun note() = SessionNote.of(runBlocking { graph.withEngine { it.alarmView(o) } }!!)!!
        assertEquals("C", note().step)
        assertEquals(listOf("Teilschritt", "Abbruch"), SessionService.notification(context, note()).actions.map { it.title.toString() })
        assertTrue(SessionService.notification(context, note()).extras.getString(Notification.EXTRA_TEXT)!!.startsWith("C · läuft seit"))
        TestClock.advance(Duration.ofMinutes(45))
        assertEquals(listOf("Fertig", "Teilschritt", "Abbruch"), SessionService.notification(context, note()).actions.map { it.title.toString() })
    }
}
