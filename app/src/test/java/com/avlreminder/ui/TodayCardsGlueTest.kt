package com.avlreminder.ui

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.TestClock
import com.avlreminder.alarm.AlarmActivity
import com.avlreminder.alarm.Notifications
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.ProofKind
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.graph
import com.avlreminder.settle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.time.LocalTime

/** The cards of "Heute" (Anf. 7.38 UX7, UX8) through the real activities, engine and database. */
@RunWith(AndroidJUnit4::class)
class TodayCardsGlueTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph
    private val repo = graph.repository
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        TestClock.at()
        runBlocking { graph.settings.setIntroSeen() }
        ShadowLooper.idleMainLooper()
    }

    @After
    fun tearDown() {
        notifications.cancelAll()
        TestClock.reset()
    }

    private val daily = Reminder(title = "Katzenbrunnen", schedule = Schedule.Daily(LocalTime.of(18, 0)), createdAt = TestClock.now())

    private fun due(r: Reminder): Long = runBlocking {
        repo.saveOccurrence(
            Occurrence(reminderId = repo.saveReminder(r), dueAt = TestClock.now().minusSeconds(60), state = OccurrenceState.DUE, firedAt = TestClock.now().minusSeconds(60)),
        )
    }

    private fun occurrence(id: Long) = runBlocking { repo.occurrence(id)!! }
    private fun waitForTag(tag: String) = compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitUntil(what: () -> Boolean) = compose.waitUntil(10_000) { ShadowLooper.idleMainLooper(); what() }

    @Test
    fun doneOnTheCardEndsTheAlarmAndOffersUndo() {
        val o = due(daily)
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForTag("cardDone$o")
            compose.onNodeWithTag("cardDone$o").performClick()
            waitUntil { occurrence(o).resolution == Resolution.GOAL }
            // Its place under "Erledigt" and for a minute the notification.
            waitForTag("reopen$o")
            graph.settle()
            assertNotNull(shadowOf(notifications).getNotification(com.avlreminder.alarm.Undo.id(o)))
        }
    }

    @Test
    fun tenMinutesLaterOnTheCardSnoozes() {
        val o = due(daily)
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForTag("cardSnooze$o/10")
            compose.onNodeWithTag("cardSnooze$o/10").performClick()
            waitUntil { occurrence(o).state == OccurrenceState.PLANNED }
            assertTrue("${occurrence(o).currentAt}", occurrence(o).currentAt > TestClock.now().plus(Duration.ofMinutes(9)))
            assertEquals(0, occurrence(o).postponeCount)
        }
    }

    @Test
    fun aPointIsTickedOffAndTakenBack() {
        val o = due(daily.copy(checklist = listOf(ChecklistItem(title = "Brunnen 1"), ChecklistItem(title = "Brunnen 2"))))
        val item = runBlocking { repo.reminders().single().checklist.first().id }
        fun done() = runBlocking { repo.itemsDone(o).map { it.itemId } }
        fun offered() = shadowOf(notifications).getNotification(Notifications.id(o))?.actions?.map { it.title.toString() }.orEmpty()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForTag("point$item")
            compose.onNodeWithTag("point$item").performClick()
            waitUntil { done() == listOf(item) }
            graph.settle()
            // It still waits: the quiet notification goes on with the next point, as when ticked there.
            assertTrue("${offered()}", "✓ Brunnen 2" in offered())
            compose.waitUntil(10_000) { compose.onAllNodesWithText("1 von 2 erledigt").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("point$item").performClick()
            waitUntil { done().isEmpty() }
            graph.settle()
            assertTrue("${offered()}", "✓ Brunnen 1" in offered())
            assertTrue(occurrence(o).isOpen)
        }
    }

    private val withText = daily.copy(proof = ProofSpec(ProofKind.EVIDENCE, textMinChars = 5))

    @Test
    fun doneWithAProofStartsTheAlarmScreenForIt() {
        val o = due(withText)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForTag("cardDone$o")
            compose.onNodeWithTag("cardDone$o").performClick()
            compose.waitForIdle()
            scenario.onActivity {
                val expected = AlarmActivity.intent(context, o, proof = true)
                val started = shadowOf(it).nextStartedActivity
                assertEquals(expected.component, started.component)
                assertEquals(expected.data, started.data)
                assertTrue(started.getBooleanExtra("proof", false))
            }
            assertTrue(occurrence(o).isOpen)
        }
    }

    @Test
    fun theProofIsOpenRightAwayAndNotAgainAfterLeavingIt() {
        val o = due(withText)
        fun proof() = compose.onAllNodesWithText("Abschließen").fetchSemanticsNodes().isNotEmpty()
        fun alarm() = compose.onAllNodesWithTag("complete").fetchSemanticsNodes().isNotEmpty()
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o, proof = true)).use { scenario ->
            waitUntil { proof() }
            // The alarm is quiet meanwhile, as after "Erledigt" there.
            waitUntil { occurrence(o).pausedUntil != null }
            scenario.recreate()
            waitUntil { alarm() || proof() }
            compose.waitForIdle()
            assertTrue(alarm())
        }
    }
}
