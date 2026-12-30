package com.avlreminder.alarm

import android.app.Application
import android.app.NotificationManager
import android.os.VibrationAttributes
import android.os.VibratorManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.TestClock
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.Presets
import com.avlreminder.graph
import com.avlreminder.settle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.time.LocalTime

/** *deutlich* am Handy (Anf. 7.39 DS2): von der Engine bis zur Vibration, ohne Vollbild. */
@Config(sdk = [34, 37])
@RunWith(AndroidJUnit4::class)
class ClearSignalTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val graph = app.graph
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val vibrator = app.getSystemService(VibratorManager::class.java).defaultVibrator

    @Before
    fun setUp() {
        TestClock.at()
        ShadowLooper.idleMainLooper()
        vibrator.cancel()
        generateSequence { shadowOf(app).nextStartedService }.toList()
    }

    @After
    fun tearDown() {
        notifications.cancelAll()
        TestClock.reset()
    }

    /** Ein fälliger Reminder klingelt über die Engine. */
    private fun due(strictness: Strictness): Long = runBlocking {
        val now = TestClock.now()
        val id = graph.repository.saveReminder(Presets.newReminder("Blumen", Schedule.Daily(LocalTime.of(18, 0)), now, strictness))
        val o = graph.repository.saveOccurrence(Occurrence(reminderId = id, dueAt = now))
        ring(o)
        o
    }

    private fun ring(occurrence: Long) = runBlocking {
        graph.withEngine { it.onAlarm(occurrence) }
        graph.settle()
    }

    private fun shown(occurrence: Long) = shadowOf(notifications).getNotification(Notifications.id(occurrence))

    @Test
    fun `zur Uhrzeit fuenf Sekunden wie ein Alarm, mit Banner und ohne Vollbild`() {
        val o = due(Strictness.CLEAR)
        val pattern = shadowOf(vibrator).pattern
        assertEquals(5_000L, pattern.sum())
        assertEquals(-1, shadowOf(vibrator).repeat)
        assertEquals(VibrationAttributes.USAGE_ALARM, (shadowOf(vibrator).vibrationAttributesFromLastVibration as VibrationAttributes).usage)
        assertEquals("banner", shown(o).channelId)
        assertNull(shown(o).fullScreenIntent)
        assertEquals(OccurrenceState.DUE, runBlocking { graph.repository.occurrence(o)!!.state })
        assertTrue(generateSequence { shadowOf(app).nextStartedService }.none { it.component?.className == AlarmService::class.java.name })
    }

    @Test
    fun `die Runde nach zehn Minuten ist nur das Banner, nach einer Stunde kommt das Signal wieder`() {
        val o = due(Strictness.CLEAR)
        val signals = (1..6).map {
            vibrator.cancel()
            TestClock.advance(Duration.ofMinutes(10))
            ring(o)
            assertNotNull(shown(o))
            shadowOf(vibrator).isVibrating
        }
        assertEquals(listOf(false, false, false, false, false, true), signals)
    }

    @Test
    fun `wer reagiert, beendet das Signal, ein anderer Reminder nicht`() {
        val o = due(Strictness.CLEAR)
        assertTrue(shadowOf(vibrator).isVibrating)
        Ringer.dismiss(app, o + 1000)
        assertTrue(shadowOf(vibrator).isVibrating)
        runBlocking { graph.withEngine { it.act(o, Action.Complete(minimumOnly = false)) } }
        graph.settle()
        assertFalse(shadowOf(vibrator).isVibrating)
        assertNull(shown(o))
    }

    // KRITISCH: Handy hat nur einen Vibrator. Ein Signal darf die Schleife des Vollbild-Alarms
    // weder ersetzen noch beim Erledigen mit abschalten.
    @Test
    fun `ein klingelnder Vollbild-Alarm vibriert weiter`() {
        val clear = due(Strictness.CLEAR)
        AlarmService.start(app, AlarmInfo(41, "Wecker", null, quickDone = true), loud = false)
        val service = Robolectric.buildService(AlarmService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1).get()
        assertEquals(0, shadowOf(vibrator).repeat)
        Ringer.dismiss(app, clear)
        assertTrue(shadowOf(vibrator).isVibrating)
        val second = due(Strictness.CLEAR)
        assertNotNull(shown(second))
        assertEquals(0, shadowOf(vibrator).repeat)
        service.onStartCommand(null, 0, 2)
        assertFalse(shadowOf(vibrator).isVibrating)
    }
}
