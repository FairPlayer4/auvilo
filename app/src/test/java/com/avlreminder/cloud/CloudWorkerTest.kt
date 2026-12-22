package com.avlreminder.cloud

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Instant
import java.util.concurrent.TimeUnit

/** The Android side of the hourly backup (step 4): WorkManager, worker, notifications. */
@RunWith(AndroidJUnit4::class)
class CloudWorkerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val work get() = WorkManager.getInstance(context)
    private fun infos(): List<WorkInfo> = work.getWorkInfosForUniqueWork(WorkManagerSchedule.NAME).get()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
    }

    // A-9: every hour, only with network.
    @Test
    fun theScheduleRunsHourlyAndOnlyWithNetwork() {
        WorkManagerSchedule(context).start()
        val info = infos().single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
        assertEquals(TimeUnit.HOURS.toMillis(1), info.periodicityInfo?.repeatIntervalMillis)
    }

    @Test
    fun startingAgainKeepsTheRhythm() {
        val schedule = WorkManagerSchedule(context)
        schedule.start()
        val first = infos().single().id
        schedule.start()
        assertEquals(first, infos().single().id)
    }

    @Test
    fun stoppingCancelsIt() {
        val schedule = WorkManagerSchedule(context)
        schedule.start()
        schedule.stop()
        assertEquals(WorkInfo.State.CANCELLED, infos().single().state)
    }

    // A-13: the worker ends as success, never as retry; the next try is the next hour, not
    // WorkManager's backoff. What it does is in CloudBackupTest.
    @Test
    fun theWorkerAlwaysEndsAsSuccess() {
        val worker = TestListenableWorkerBuilder<CloudBackupWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
    }

    // --- Shared reminders (design.md 18) ---

    private fun infos(name: String): List<WorkInfo> = work.getWorkInfosForUniqueWork(name).get()

    @Test
    fun sharedRemindersAreComparedEvery15MinutesOnlyWhileThereAreSome() {
        val schedule = WorkManagerShareSchedule(context, Instant::now)
        schedule.periodic(true)
        val info = infos(WorkManagerShareSchedule.PERIODIC).single()
        assertEquals(TimeUnit.MINUTES.toMillis(15), info.periodicityInfo?.repeatIntervalMillis)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
        schedule.periodic(true)
        assertEquals("the rhythm stays", info.id, infos(WorkManagerShareSchedule.PERIODIC).single().id)
        schedule.periodic(false)
        assertEquals(WorkInfo.State.CANCELLED, infos(WorkManagerShareSchedule.PERIODIC).single().state)
    }

    // Many changes in a row wait for the network as one comparison.
    @Test
    fun severalChangesWaitAsOneComparison() {
        val schedule = WorkManagerShareSchedule(context, Instant::now)
        repeat(3) { schedule.now() }
        val info = infos(WorkManagerShareSchedule.NOW).single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
    }

    // KRITISCH: planning the next comparison must not cancel the one that is running and plans it.
    @Test
    fun theComparisonBeforeATerminIsPlannedOnceAndLeavesTheOthers() {
        val now = Instant.parse("2026-12-22T12:00:00Z")
        val schedule = WorkManagerShareSchedule(context, { now })
        val first = now.plusSeconds(3600)
        schedule.at(first)
        val id = infos(WorkManagerShareSchedule.BEFORE + first.epochSecond).single().id
        schedule.at(first)
        schedule.at(first.plusSeconds(86_400))
        val info = infos(WorkManagerShareSchedule.BEFORE + first.epochSecond).single()
        assertEquals(id, info.id)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(TimeUnit.HOURS.toMillis(1), info.initialDelayMillis)
        assertEquals(1, infos(WorkManagerShareSchedule.BEFORE + first.plusSeconds(86_400).epochSecond).size)
    }

    @Test
    fun theShareWorkerAlwaysEndsAsSuccess() {
        val worker = TestListenableWorkerBuilder<ShareWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker.doWork() })
    }

    @Test
    fun anInvitationOpensHeuteAndGoesAgain() {
        AndroidShareNotices.createChannel(context)
        val notices = AndroidShareNotices(context)
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        notices.invitation(3, "Anna", "Bad putzen")
        notices.invitation(4, "Anna", "Küche")
        assertEquals(2, manager.allNotifications.size)
        val shown = manager.allNotifications.first()
        assertEquals(AndroidShareNotices.CHANNEL, shown.channelId)
        assertEquals("Anna möchte „Bad putzen“ mit dir teilen.", shown.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
        assertTrue(shadowOf(shown.contentIntent).savedIntent.getBooleanExtra("today", false))
        notices.invitationGone(3)
        assertEquals(1, manager.allNotifications.size)
    }

    @Test
    fun theNoticesOpenTheSettingsAndGoAgain() {
        AndroidCloudNotices.createChannel(context)
        val notices = AndroidCloudNotices(context)
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        notices.otherDevice(Instant.parse("2026-11-08T12:30:00Z"))
        notices.stale(Instant.parse("2026-11-05T12:00:00Z"))
        notices.brake(20, 5)
        val shown = manager.allNotifications
        assertEquals(3, shown.size)
        assertTrue(shown.all { it.channelId == AndroidCloudNotices.CHANNEL })
        val intent = shadowOf(shown.first().contentIntent).savedIntent
        assertTrue(intent.getBooleanExtra("settings", false))

        notices.clear()
        assertTrue(manager.allNotifications.isEmpty())
    }
}
