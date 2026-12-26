package com.avlreminder.cloud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.avlreminder.R
import com.avlreminder.graph
import com.avlreminder.ui.MainActivity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * The hourly backup (cloud-entscheidungen.md A-9). All decisions are in
 * [CloudBackup.backUpAutomatically]; the worker only calls it.
 *
 * It always ends as success: a failed backup is tried again at the next hour, not right away
 * with WorkManager's backoff (A-13, "Kosten vor Verfügbarkeit").
 */
class CloudBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.graph.cloud.backUpAutomatically()
        // Finds an invitation also on a phone that shares nothing yet (design.md 18).
        applicationContext.graph.shares.sync()
        return Result.success()
    }
}

/**
 * Compares the shared reminders (design.md 18): every 15 minutes, shortly before a shared termin
 * and when something here is to be sent. Always success, like [CloudBackupWorker]: what could not
 * be sent goes with the next comparison.
 */
class ShareWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        applicationContext.graph.shares.sync()
        return Result.success()
    }
}

/** [ShareSchedule] with WorkManager, only with network; errors are only logged. */
class WorkManagerShareSchedule(private val context: Context, private val clock: () -> Instant, private val log: (String) -> Unit = {}) : ShareSchedule {
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private val manager get() = WorkManager.getInstance(context)

    override fun now() = quietly {
        // One that has not started yet sends this change as well. A running one may have read before
        // it, so another one follows.
        val waiting = manager.getWorkInfosForUniqueWork(NOW).get().any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        if (waiting) return@quietly
        val request = OneTimeWorkRequestBuilder<ShareWorker>().setConstraints(network)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
        manager.enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    override fun periodic(on: Boolean) = quietly {
        if (on) {
            val request = PeriodicWorkRequestBuilder<ShareWorker>(PERIOD_MINUTES, TimeUnit.MINUTES).setConstraints(network).build()
            manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        } else {
            manager.cancelUniqueWork(PERIODIC)
        }
    }

    // Named by its time: planned again it stays, and the one running now is not cancelled when it
    // plans the next. One left over from a moved reminder only asks once more.
    override fun at(at: Instant) = quietly {
        val request = OneTimeWorkRequestBuilder<ShareWorker>().setConstraints(network)
            .setInitialDelay((at.toEpochMilli() - clock().toEpochMilli()).coerceAtLeast(0), TimeUnit.MILLISECONDS).build()
        manager.enqueueUniqueWork(BEFORE + at.epochSecond, ExistingWorkPolicy.KEEP, request)
    }

    private fun quietly(block: () -> Unit) {
        runCatching(block).onFailure { log("cloud: share schedule failed (${it::class.simpleName})") }
    }

    companion object {
        const val NOW = "share-now"
        const val PERIODIC = "share-periodic"
        const val BEFORE = "share-before-"
        const val PERIOD_MINUTES = 15L
    }
}

/** [ShareNotices] in their own channel; a tap opens *Heute* with the card to answer. */
class AndroidShareNotices(private val context: Context) : ShareNotices {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    override fun invitation(id: Long, name: String, title: String) {
        val open = PendingIntent.getActivity(
            context, 0, MainActivity.openToday(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = "$name möchte „$title“ mit dir teilen."
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle("Einladung zum Teilen")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Without the permission Android drops it; the card in the app still shows.
        runCatching { manager.notify(TAG, id.toInt(), notification) }
    }

    override fun invitationGone(id: Long) {
        runCatching { manager.cancel(TAG, id.toInt()) }
    }

    companion object {
        const val CHANNEL = "share"
        const val TAG = "share"

        fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Geteilte Reminder", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
    }
}

/**
 * [CloudSchedule] with WorkManager: every hour, only with network.
 *
 * Errors of WorkManager are only logged: the backup may fail, the app may not (backend.md).
 */
class WorkManagerSchedule(private val context: Context, private val log: (String) -> Unit = {}) : CloudSchedule {
    override fun start() {
        runCatching {
            val request = PeriodicWorkRequestBuilder<CloudBackupWorker>(PERIOD_HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            // KEEP: started again at every app start, the rhythm stays.
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }.onFailure { log("cloud: schedule not started (${it::class.simpleName})") }
    }

    override fun stop() {
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(NAME) }
            .onFailure { log("cloud: schedule not stopped (${it::class.simpleName})") }
    }

    companion object {
        const val NAME = "cloud-backup"
        const val PERIOD_HOURS = 1L
    }
}

/** [CloudNotices] as notifications in their own channel; a tap opens the settings. */
class AndroidCloudNotices(private val context: Context) : CloudNotices {
    override fun otherDevice(created: Instant) = show(
        ID_OTHER_DEVICE,
        "Cloud-Backup angehalten",
        "Ein anderes Gerät hat zuletzt gesichert (${time(created)}). In den Einstellungen „Jetzt sichern“, " +
            "um von diesem Gerät weiterzusichern.",
    )

    override fun brake(before: Int, now: Int) = show(
        ID_BRAKE,
        "Cloud-Backup angehalten: viele Daten fehlen",
        "Bei der letzten Sicherung gab es $before Reminder, jetzt $now. Damit ein Fehler nicht die Sicherung " +
            "überschreibt, sichert die App nicht mehr von selbst. In den Einstellungen „Jetzt sichern“, wenn das so stimmt.",
    )

    override fun stale(lastBackup: Instant) = show(
        ID_STALE,
        "Cloud-Backup seit 3 Tagen nicht aktuell",
        "Zuletzt gesichert: ${time(lastBackup)}. Der Grund steht in den Einstellungen unter Cloud-Backup.",
    )

    override fun signInAgain() = show(
        ID_SIGN_IN,
        "Cloud-Backup: Bitte neu anmelden",
        "Der Server hat die Anmeldung dieses Handys abgelehnt (z. B. wegen einer falschen Uhrzeit). Bis zur neuen " +
            "Anmeldung wird nicht gesichert. In den Einstellungen unter Cloud-Backup „Mit Google anmelden“.",
    )

    override fun signedIn() {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(TAG, ID_SIGN_IN) }
    }

    override fun clear() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(TAG, ID_OTHER_DEVICE)
        manager.cancel(TAG, ID_STALE)
        manager.cancel(TAG, ID_BRAKE)
    }

    // KRITISCH: Not part of clear(): backing up by hand does not settle a deletion requested from
    // elsewhere (a taken-over Google account); only cancelling it, or its end, does.
    override fun deletionPending(at: Instant) = show(
        ID_DELETION,
        "Cloud-Konto wird gelöscht",
        "Für dieses Konto ist die Löschung beantragt, ab ${time(at)} löscht der Server alles. Warst du das nicht, in den " +
            "Einstellungen unter Cloud-Backup mit einem freigeschalteten Gerät „Löschung abbrechen“.",
    )

    override fun deletionGone() {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(TAG, ID_DELETION) }
    }

    private fun show(id: Int, title: String, text: String) {
        val open = PendingIntent.getActivity(
            context,
            id,
            MainActivity.openSettings(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Without the permission Android drops it; the status in the settings still shows.
        runCatching { context.getSystemService(NotificationManager::class.java).notify(TAG, id, notification) }
    }

    private fun time(at: Instant) = FORMAT.format(at.atZone(ZoneId.systemDefault()))

    companion object {
        const val CHANNEL = "cloud"

        // With their own tag, the ids cannot meet those of reminders and the overview.
        const val TAG = "cloud"
        const val ID_OTHER_DEVICE = 1
        const val ID_STALE = 2
        const val ID_BRAKE = 3
        const val ID_SIGN_IN = 4
        const val ID_DELETION = 5
        private val FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm")

        fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Cloud-Backup", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
    }
}
