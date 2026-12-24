package com.avlreminder.ui

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.TestClock
import com.avlreminder.alarm.AlarmInfo
import com.avlreminder.alarm.Notifications
import com.avlreminder.core.model.Character
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ChecklistKind
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.SnoozeHintChoice
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.graph
import com.avlreminder.settle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import com.avlreminder.ui.screens.Intro
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * What the view model does around the engine: says why something was rejected (Review-Lauf 1) and
 * takes the alarm away when a change from the app ends it (Review-Lauf 5, E22: the wiring itself;
 * since E17 the engine ends it, [com.avlreminder.core.usecases.RingPort.end]).
 */
@RunWith(AndroidJUnit4::class)
class AppViewModelTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val graph = app.graph
    private val repo = graph.repository
    private val notifications = app.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        TestClock.at()
        ShadowLooper.idleMainLooper()
    }

    @After
    fun tearDown() {
        notifications.cancelAll()
        TestClock.reset()
    }

    /** Waits for the view model's coroutine, then for what it started in the graph. */
    private fun waitFor(what: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue(what())
        graph.settle()
    }

    private fun latestToast(): String? {
        waitFor { ShadowToast.getTextOfLatestToast() != null }
        return ShadowToast.getTextOfLatestToast()
    }

    /** A reminder whose occurrence rings, with its notification. */
    private fun ringing(): Pair<Long, Long> {
        val (id, o) = runBlocking {
            val id = repo.saveReminder(Reminder(title = "Katzenbrunnen", schedule = Schedule.Daily(LocalTime.of(18, 0)), createdAt = TestClock.now()))
            id to repo.saveOccurrence(Occurrence(reminderId = id, dueAt = TestClock.now().minusSeconds(60), state = OccurrenceState.DUE))
        }
        Notifications.show(app, AlarmInfo(o, "Katzenbrunnen", null, quickDone = true), quiet = false)
        assertNotNull(shown(o))
        return id to o
    }

    private fun shown(o: Long): Notification? = shadowOf(notifications).getNotification(Notifications.id(o))

    private fun reminder(id: Long) = runBlocking { repo.reminder(id) }

    @Test
    fun `eine abgelehnte Antwort auf die Hinweis-Karte sagt warum`() {
        val vm = AppViewModel(app)
        // The reminder is gone meanwhile (e.g. deleted on the other screen): the engine rejects.
        vm.answerSnoozeHint(999, SnoozeHintChoice.DISMISS)
        assertEquals("Nicht möglich: Reminder nicht gefunden", latestToast())
    }

    @Test
    fun `Löschen nimmt die Benachrichtigung des klingelnden Termins weg`() {
        val (id, o) = ringing()
        AppViewModel(app).delete(id)
        waitFor { reminder(id) == null && shown(o) == null }
    }

    @Test
    fun `Pausieren nimmt die Benachrichtigung des klingelnden Termins weg`() {
        val (id, o) = ringing()
        AppViewModel(app).setActive(id, false)
        waitFor { reminder(id)?.active == false && shown(o) == null }
    }

    @Test
    fun `Archivieren nimmt die Benachrichtigung des klingelnden Termins weg`() {
        val (id, o) = ringing()
        AppViewModel(app).setArchived(id, true)
        waitFor { reminder(id)?.archivedAt != null && shown(o) == null }
    }

    @Test
    fun `Verwerfen nimmt die Benachrichtigung des Termins weg`() {
        val (_, o) = ringing()
        AppViewModel(app).discard(o)
        waitFor { runBlocking { repo.occurrence(o) }?.resolvedAt != null && shown(o) == null }
    }

    @Test
    fun `eine abgelehnte Aufgabe zum Blocker sagt warum`() {
        AppViewModel(app).planTask(999, java.time.LocalDateTime.of(2030, 1, 1, 18, 0))
        assertEquals("Nicht möglich: Blocker nicht gefunden", latestToast())
    }

    @Test
    fun `Pausieren eines unbekannten Reminders sagt nicht, dass er läuft`() {
        AppViewModel(app).setActive(999, false)
        assertEquals("Nicht möglich: Reminder nicht gefunden", latestToast())
    }

    // Checkliste als Vorrat (Anf. 7.13 C10a): neue Punkte, wieder öffnen, "Nein danke"; der Stand kommt live zurück.
    @Test
    fun `Punkte eines Vorrats kommen dazu, gehen wieder auf und bleiben ganz`() = runBlocking {
        // Through the engine: it notes since when the list is a stock.
        val saved = graph.withEngine {
            it.save(Reminder(
                title = "Doku", schedule = Schedule.Daily(LocalTime.of(18, 0)), createdAt = TestClock.now(), character = Character.DOCUMENT,
                session = SessionSpec(goalMinutes = 45),
                checklistKind = ChecklistKind.STOCK, checklist = listOf(ChecklistItem(title = "A")),
            ))
        }
        val id = (saved as SaveResult.Saved).id
        val vm = AppViewModel(app)
        val collecting = launch(Dispatchers.Default) { vm.stocks.collect {} }
        try {
            val a = repo.reminder(id)!!.checklist.single().id
            graph.withEngine { it.act(repo.openOccurrence(id)!!.id, Action.CheckItem(a)) }
            waitFor { vm.stocks.value[id]?.isEmpty == true }
            assertEquals("an empty list rests", null, repo.openOccurrence(id))

            var added: Boolean? = null
            vm.addItem(id, "B") { added = it }
            waitFor { added != null }
            assertEquals("${ShadowToast.getTextOfLatestToast()}", true, added)
            waitFor { vm.stocks.value[id]?.open?.map { it.title } == listOf("B") }
            assertNotNull(repo.openOccurrence(id))

            var done = false
            vm.reopenItem(id, a) { done = true }
            waitFor { done && vm.stocks.value[id]?.doneCount == 0 }
            vm.keepWhole(id, a)
            waitFor { runBlocking { repo.reminder(id) }!!.checklist.first().keepWhole }
        } finally {
            collecting.cancel()
        }
    }

    // The test alarm of the introduction (Anf. 7.28 PS15): one minute or two ahead, rings like any reminder.
    @Test
    fun `der Probealarm klingelt in ein bis zwei Minuten`() {
        TestClock.at(LocalTime.of(14, 29, 40))
        var at: LocalDateTime? = null
        AppViewModel(app).probeAlarm { at = it }
        waitFor { at != null }
        assertEquals(TestClock.now().atZone(ZoneId.systemDefault()).toLocalDate().atTime(14, 31), at)
        val probe = runBlocking { repo.reminders() }.single { it.title == Intro.PROBE_TITLE }
        assertEquals(Schedule.Once(checkNotNull(at)), probe.schedule)
        assertEquals("no \"Startklar\" questions", Character.DOCUMENT, probe.character)
        val due = runBlocking { repo.openOccurrence(probe.id) }?.dueAt
        assertEquals(at!!.atZone(ZoneId.systemDefault()).toInstant(), due)
    }

    @Test
    fun `der Einstieg merkt sich, dass er gesehen wurde`() {
        val vm = AppViewModel(app)
        vm.introDone()
        waitFor { runBlocking { graph.settings.introSeen.first() } }
    }
}
