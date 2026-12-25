package com.avlreminder.alarm

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.TestClock
import com.avlreminder.core.model.Character
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.TimeWindow
import com.avlreminder.graph
import com.avlreminder.settle
import com.avlreminder.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Tagesziel (Anf. 7.37) durch die echten Komponenten: Alarm-Activity, *Heute*, Benachrichtigung, Übersicht. Es ist 12 Uhr. */
@RunWith(AndroidJUnit4::class)
class DayGoalGlueTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph
    private val repo = graph.repository
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val goal = Schedule.DayGoal(count = 5, minimum = 3, gapMinutes = 180, windows = listOf(TimeWindow(LocalTime.of(7, 0), LocalTime.of(22, 0))))

    @Before
    fun setUp() {
        TestClock.at()
        runBlocking { graph.settings.setIntroSeen() }
        ShadowLooper.idleMainLooper()
    }

    @After
    fun tearDown() {
        graph.settle()
        notifications.cancelAll()
        TestClock.reset()
    }

    private fun clock(h: Int, m: Int = 0): Instant = LocalDate.now(com.avlreminder.SystemZoneClock).atTime(h, m).atZone(ZoneId.systemDefault()).toInstant()

    private fun creme(postponeLimit: Int? = null): Long = runBlocking {
        repo.saveReminder(
            Reminder(
                title = "Creme", schedule = goal, createdAt = TestClock.now().minus(Duration.ofDays(3)), postponeLimit = postponeLimit,
                character = Character.DOCUMENT,
            ),
        )
    }

    private fun open(reminder: Long, at: Instant, state: OccurrenceState = OccurrenceState.DUE): Long = runBlocking {
        repo.saveOccurrence(
            Occurrence(reminderId = reminder, dueAt = at, state = state, firedAt = at.takeIf { state != OccurrenceState.PLANNED }, dayTarget = goal.target),
        )
    }

    private fun done(reminder: Long, at: Instant) = runBlocking {
        repo.saveOccurrence(
            Occurrence(reminderId = reminder, dueAt = at, state = OccurrenceState.DONE, resolution = Resolution.GOAL, resolvedAt = at, dayTarget = goal.target),
        )
    }

    private fun stored(o: Long) = runBlocking { repo.occurrence(o)!! }
    private fun next(reminder: Long) = runBlocking { repo.openOccurrence(reminder) }
    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(tag: String) = compose.waitUntil(5_000) { shown(tag) }
    private fun tap(tag: String) {
        waitFor(tag)
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun minutesFromNow(at: Instant) = Duration.between(TestClock.now(), at).plusSeconds(30).toMinutes()

    // KRITISCH (F2): Was der Knopf sagt, muss die Engine auch so zählen: +30 min frei, das Auslassen gegen das Limit.
    @Test
    fun `Schieben im Alarm, erst frei, dann dieses Mal auslassen`() {
        val id = creme(postponeLimit = 1)
        val o = open(id, clock(11))
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o)).use {
            tap("postpone")
            tap("shiftPLUS_30")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).state == OccurrenceState.PLANNED }
        }
        assertEquals(30, minutesFromNow(stored(o).currentAt))
        assertEquals(0, stored(o).postponeCount)
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o, early = true)).use {
            tap("postpone")
            tap("shiftSKIP_ONE")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).postponeCount == 1 }
        }
        // A whole gap from the planned time on, not from now.
        assertEquals(210, minutesFromNow(stored(o).currentAt))
        val view = runBlocking { graph.withEngine { it.alarmView(o, true) } }!!
        assertEquals(0, view.postponesLeft)
    }

    @Test
    fun `Heute nicht mehr im Alarm beendet den Tag, das nächste Mal ist morgen früh`() {
        val id = creme()
        val o = open(id, clock(11))
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o)).use {
            tap("skip")
            compose.onNodeWithText("Grund").performTextInput("unterwegs")
            tap("skipOk")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).resolution == Resolution.SKIPPED }
        }
        graph.settle()
        assertEquals("unterwegs", stored(o).note)
        val next = next(id)!!.dueAt.atZone(ZoneId.systemDefault())
        assertEquals(LocalDate.now(com.avlreminder.SystemZoneClock).plusDays(1), next.toLocalDate())
        assertEquals(LocalTime.of(7, 0), next.toLocalTime())
    }

    // Der echte Knopf auf *Heute*, vor dem Mindestabstand und mit einem Neuaufbau dazwischen.
    @Test
    fun `Jetzt gemacht auf Heute zählt ab jetzt`() {
        val id = creme()
        done(id, clock(10))
        val o = open(id, clock(13), OccurrenceState.PLANNED)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            tap("doneNow$id")
            waitFor("tooSoonOk")
            compose.onNodeWithTag("tooSoonNo").performClick()
            assertEquals(OccurrenceState.PLANNED, stored(o).state)
            scenario.recreate()
            tap("doneNow$id")
            waitFor("tooSoonOk")
            compose.onNodeWithTag("tooSoonOk").performClick()
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).state == OccurrenceState.DONE }
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); next(id) != null }
        }
        graph.settle()
        assertEquals(180, minutesFromNow(next(id)!!.dueAt))
    }

    // KRITISCH: Schläft das Handy, steht delay() still; beim Entsperren muss der Bildschirm die Zeit neu lesen (K65).
    @Test
    fun `nach dem Schlafen kennt Heute die Zeit und fragt nicht nach dem Abstand`() {
        val id = creme()
        done(id, clock(10))
        val o = open(id, clock(13), OccurrenceState.PLANNED)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor("doneNow$id")
            scenario.moveToState(Lifecycle.State.CREATED)
            TestClock.advance(Duration.ofMinutes(90))
            scenario.moveToState(Lifecycle.State.RESUMED)
            tap("doneNow$id")
            compose.waitUntil(5_000) { stored(o).state == OccurrenceState.DONE || shown("tooSoonOk") }
            assertFalse(shown("tooSoonOk"))
        }
        assertEquals(OccurrenceState.DONE, stored(o).state)
    }

    @Test
    fun `nach dem Schlafen kennt auch der Alarm die Zeit`() {
        val id = creme()
        done(id, clock(10))
        val o = open(id, clock(11))
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o)).use { scenario ->
            waitFor("complete")
            scenario.moveToState(Lifecycle.State.CREATED)
            TestClock.advance(Duration.ofMinutes(90))
            scenario.moveToState(Lifecycle.State.RESUMED)
            tap("complete")
            compose.waitUntil(5_000) { stored(o).state == OccurrenceState.DONE || shown("tooSoonOk") }
            assertFalse(shown("tooSoonOk"))
        }
        assertEquals(OccurrenceState.DONE, stored(o).state)
    }

    @Test
    fun `die Karte auf Heute senkt das Ziel`() {
        val id = creme()
        // Four days with one time each and nothing more: the first is neutral, three are not made.
        for (day in 1L..4L) done(id, clock(10).minus(Duration.ofDays(day)))
        ActivityScenario.launch(MainActivity::class.java).use {
            tap("dayHintLOWER")
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); (runBlocking { repo.reminder(id) }!!.schedule as Schedule.DayGoal).count == 2 }
            compose.waitUntil(5_000) { !shown("dayGoalHint$id") }
        }
        assertNotNull(runBlocking { repo.reminder(id) }!!.hintQuietUntil)
    }

    @Test
    fun `die Benachrichtigung nennt Stand und spätestens, Erledigt plant einen Abstand später`() {
        val id = creme()
        done(id, clock(8))
        val o = open(id, clock(11))
        val view = runBlocking { graph.withEngine { it.alarmView(o) } }!!
        Notifications.show(context, AlarmInfo.of(view), quiet = true)
        val n = shadowOf(notifications).getNotification(Notifications.id(o))
        assertEquals("1 von 5 · spätestens 13:00", n.extras.getString(Notification.EXTRA_TEXT))
        assertEquals("Erledigt", n.actions[0].title.toString())

        n.actions[0].actionIntent.send()
        compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); stored(o).state == OccurrenceState.DONE }
        graph.settle()
        assertEquals(180, minutesFromNow(next(id)!!.dueAt))
    }

    @Test
    fun `die Übersicht hat eine Zeile für das Tagesziel`() {
        val id = creme()
        done(id, clock(8))
        open(id, clock(11))
        context.sendBroadcast(Intent(context, OverviewReceiver::class.java).setData(android.net.Uri.parse("avl://overview/morning")))
        ShadowLooper.idleMainLooper()
        graph.settle()
        val texts = shadowOf(notifications).allNotifications.flatMap { n ->
            listOfNotNull(n.extras.getCharSequence(Notification.EXTRA_TEXT), n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)) +
                n.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty()
        }.map { it.toString() }
        assertTrue("$texts", texts.any { "Creme: 1 von 5 · noch 1 h Luft" in it })
    }
}
