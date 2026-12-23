package com.avlreminder.cloud

import android.content.Context
import com.avlreminder.core.ports.ReminderRepository
import com.avlreminder.data.AvlDatabase
import com.avlreminder.data.Settings
import com.avlreminder.protokoll.LokaleAblage
import com.avlreminder.restore.DatabaseRestore
import com.avlreminder.restore.LocalRestore
import com.avlreminder.restore.RestoreFiles
import com.avlreminder.restore.Snapshots
import com.avlreminder.system.Diag
import com.avlreminder.verbindung.Verbindung
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.time.Instant

/**
 * The cloud backup (design.md 16) and the restore from a daily copy (R-1, W-6), wired for the
 * app; `AppGraph` only holds them (Review-Lauf 5, E19). Nothing touches the network until the
 * backup is switched on. [header]: the first line of a diagnosis.
 */
class CloudWiring(
    context: Context,
    db: AvlDatabase,
    settings: Settings,
    scope: CoroutineScope,
    restoreFiles: RestoreFiles,
    header: () -> Map<String, Any>,
    /** The engine; built after this, so only used later. */
    engine: ShareEngine,
    reminders: ReminderRepository,
    clock: () -> Instant,
) {
    private val store = CloudStore(context)
    private val log = CloudLog(File(context.filesDir, "cloud-diag"), header = header)
    private val restoreTarget = DatabaseRestore(context, db, settings, restoreFiles)
    private val snapshots = Snapshots(File(context.filesDir, "backup"), Snapshots.vacuumInto(db))
    private val connection by lazy { Verbindung(CloudConfig.SERVER_URL) }

    // Once per process: the trial generates a key, and the Android version does not change meanwhile.
    private val xwing by lazy { if (TinkXwing.available()) TinkXwing else null }
    private val backendDir = File(context.filesDir, "backend")
    private val keys: (String) -> LokaleAblage = { account -> KeyFile(backendDir, KeystoreSealer(), account) }

    private val identity = CloudIdentity(
        store,
        keys = keys,
        logState = { account -> LogstandFile(backendDir, account) },
        xwing = { xwing },
        contacts = ContactStore(db),
        events = log,
        log = Diag::log,
        clock = Instant::now,
    )
    private val line = Mutex()

    val cloud: CloudBackup = CloudBackup(
        store,
        server = { ConnectCloudServer(connection, KeystoreDeviceKey(), store) },
        keys = keys,
        google = CredentialManagerSignIn(),
        passwords = CredentialManagerSafe(),
        screenLock = SystemScreenLock(),
        wipe = {
            backendDir.deleteRecursively()
            deleteBackendKeystoreEntries()
        },
        scope = scope,
        backupState = { account -> BackupStateFile(backendDir, account) },
        source = AppBackupSource(db, settings, context.cacheDir),
        events = log,
        schedule = WorkManagerSchedule(context, Diag::log),
        notices = AndroidCloudNotices(context),
        restore = restoreTarget,
        reminders = { db.dao().reminderCount() },
        identity = identity,
        log = Diag::log,
        configured = CloudConfig.configured(),
        line = line,
        accountGone = db.shares()::deleteOf,
    )

    /** Shared reminders (design.md 18). */
    val shares = CloudShares(
        store,
        server = { ConnectCloudServer(connection, KeystoreDeviceKey(), store) },
        identity = identity,
        own = { account -> OwnOperationsFile(backendDir, account) },
        dao = db.shares(),
        engine = engine,
        reminders = reminders,
        events = log,
        schedule = WorkManagerShareSchedule(context, clock, Diag::log),
        notices = AndroidShareNotices(context),
        line = line,
        rejected = { step, e -> cloud.rejected(step, e) },
        log = Diag::log,
        clock = clock,
    )

    /** Restoring from a daily copy or an export file and undoing a restore (R-1, W-6, PS14); no network. */
    val local = LocalRestore(
        restoreTarget, restoreFiles, snapshots, settings::backup, scope, log, Diag::log,
        source = AppBackupSource(db, settings, context.cacheDir, copyName = "export.db"),
    )
}
