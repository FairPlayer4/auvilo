package com.avlreminder.cloud

import android.app.Activity
import android.content.Context
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.NoCredentialException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.data.AvlDatabase
import com.avlreminder.protokoll.BackupAblage
import com.avlreminder.restore.BackupTable
import com.avlreminder.restore.Comparison
import com.avlreminder.restore.RestoreKind
import com.avlreminder.restore.RestoreTarget
import com.avlreminder.restore.TableDiff
import com.avlreminder.restore.oneReminderChanged
import com.avlreminder.restore.sameEverywhere
import com.avlreminder.protokoll.Datensicherung
import com.avlreminder.protokoll.DiagnoseAblage
import com.avlreminder.protokoll.DiagnoseNichtFreigeschaltet
import com.avlreminder.protokoll.GemerkteSicherung
import com.avlreminder.protokoll.GeholteSicherung
import com.avlreminder.protokoll.GeholtesBackup
import com.avlreminder.protokoll.GeraeteFreischaltung
import com.avlreminder.protokoll.GeraetNichtFreigeschaltet
import com.avlreminder.protokoll.Kontakte
import com.avlreminder.protokoll.Kontaktcode
import com.avlreminder.protokoll.KontoLoeschenAmServer
import com.avlreminder.protokoll.Personenbuendel
import com.avlreminder.schnittstelle.v1.GeraeteLogArt
import com.avlreminder.protokoll.KontoLoeschung
import com.avlreminder.protokoll.LokaleAblage
import com.avlreminder.protokoll.LoeschungLaeuft
import com.avlreminder.protokoll.LokalerStand
import com.avlreminder.protokoll.Schluesselbund
import com.avlreminder.protokoll.Sicherung
import com.avlreminder.protokoll.SicherungTageslimit
import com.avlreminder.protokoll.SicherungsAblage
import com.avlreminder.protokoll.SicherungsStand
import com.avlreminder.protokoll.Sicherungskopf
import com.avlreminder.protokoll.VersionVeraltet
import com.avlreminder.protokoll.Wiederherstellungsschluessel
import com.avlreminder.protokoll.attrappen.FreigabenImSpeicher
import com.avlreminder.verbindung.Angemeldet
import com.avlreminder.verbindung.AnmeldungAbgelehnt
import com.avlreminder.verbindung.KontoNichtFreigegeben
import com.avlreminder.verbindung.NichtAngemeldet
import com.avlreminder.verbindung.Serverfehler
import com.avlreminder.verbindung.Sitzung
import com.connectrpc.Code
import com.connectrpc.ConnectException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.zip.GZIPInputStream

/**
 * Switching on, signing in and setting up (cloud-entscheidungen.md "Einrichtung"). Server and
 * Google are replaced; the flows themselves are tested in the backend (`EinrichtungTest`).
 */
@RunWith(AndroidJUnit4::class)
class CloudBackupTest {
    private val store = CloudStore(ApplicationProvider.getApplicationContext<Context>())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).get()
    private val account = "konto-1"

    /** As the server hands them out: 32 hex digits (the device log checks them, B3d-1). */
    private val DEVICE = "d1".repeat(16)

    /** The server: one account, its key backup, and what was asked of it. */
    private inner class FakeServer : CloudServer {
        var backup: GeholtesBackup? = null
        var unlockedAtSignIn = false

        /** Another device of the account is unlocked: the server takes no first backup from a locked one. */
        var otherUnlockedDevice = false
        var signInError: Throwable? = null
        var sessionError: Throwable? = null
        var uploadError: Throwable? = null
        var uploads = 0
        var signIns = 0
        var unlocks = 0

        override suspend fun signIn(idToken: suspend (nonce: String) -> String): Angemeldet {
            idToken("nonce-${signIns + 1}")
            signInError?.let { throw it }
            signIns++
            val session = Sitzung(account, DEVICE, "token-$signIns", 4_000_000_000)
            store.speichern(session)
            hear()
            return Angemeldet(session, neuesKonto = backup == null, freigeschaltet = unlockedAtSignIn)
        }

        override suspend fun session(): Sitzung {
            sessionError?.let { throw it }
            return store.lesen() ?: throw NichtAngemeldet()
        }

        var renewals = 0

        override suspend fun renew(): Sitzung {
            sessionError?.let { throw it }
            val session = store.lesen() ?: throw NichtAngemeldet()
            renewals++
            hear()
            return session
        }

        override fun keyBackups() = object : BackupAblage {
            override suspend fun holen() = backup

            override suspend fun speichern(chiffrat: ByteArray, freischaltschluessel: ByteArray, erwartet: Long): Long {
                uploadError?.let { throw it }
                uploads++
                // The server's order (schluessel.go): the version first, then the protection.
                if ((backup?.version ?: 0) != erwartet) throw VersionVeraltet()
                if (otherUnlockedDevice && !unlockedAtSignIn) throw GeraetNichtFreigeschaltet()
                backup = GeholtesBackup(chiffrat, erwartet + 1)
                return erwartet + 1
            }
        }

        override fun unlocking() = GeraeteFreischaltung { unlocks++ }

        /** The data backup on the server. */
        var data: GeholteSicherung? = null
        var dataError: Throwable? = null

        override fun dataBackups(token: String) = object : SicherungsAblage {
            override suspend fun holen() = data

            override suspend fun speichern(chiffrat: ByteArray, erwartet: Long): Long {
                dataError?.let { throw it }
                if ((data?.version ?: 0) != erwartet) throw VersionVeraltet()
                data = GeholteSicherung(chiffrat, erwartet + 1)
                return erwartet + 1
            }

            override suspend fun loeschen() {
                data = null
            }
        }

        val diagnoses = mutableListOf<ByteArray>()
        var diagnosisError: Throwable? = null

        override fun diagnosis(token: String) = object : DiagnoseAblage {
            override suspend fun senden(nutzlast: ByteArray) {
                diagnosisError?.let { throw it }
                diagnoses += nutzlast
            }
        }

        /** The devices locked on the server. */
        val locked = mutableListOf<String>()

        /** "Konto löschen" (backend B1): requested until [deletionAt], or done. */
        var unlockedHere = true
        var deletionAt: Instant? = null
        var deletionError: Throwable? = null
        var cancelError: Throwable? = null
        var accountDeleted = false

        /** Like `Anmeldung.loeschenAb`: what this instance heard at its last sign-in or renewal. */
        var heard = false
        private var reported: Instant? = null

        private fun hear() {
            reported = deletionAt
            heard = true
        }

        override fun deletionNews() = if (heard) DeletionNews(reported) else null

        override fun deletion(token: String) = object : KontoLoeschenAmServer {
            override suspend fun loeschen(): KontoLoeschung {
                deletionError?.let { throw it }
                if (!unlockedHere) {
                    val at = deletionAt ?: now.plus(Duration.ofDays(7))
                    deletionAt = at
                    return KontoLoeschung.Beantragt(at)
                }
                accountDeleted = true
                backup = null
                data = null
                deletionAt = null
                return KontoLoeschung.Geloescht
            }

            override suspend fun abbrechen() {
                cancelError?.let { throw it }
                if (!unlockedHere) throw GeraetNichtFreigeschaltet()
                deletionAt = null
            }
        }

        override suspend fun lock(token: String, device: String) {
            locked += device
        }

        /** Sharing (B3d-1): device log, bundles, X-Wing key. */
        val deviceLog = FakeDeviceLog()
        val people = FakePeople()
        val xwingKeys = FakeXwingKeys()

        /** The devices the server counts as unlocked. */
        var serverUnlocked = setOf(DEVICE)

        override fun deviceLog() = deviceLog
        override fun people() = people
        override fun xwingKeys() = xwingKeys
        override fun shares() = FreigabenImSpeicher().fuer(account)
        override suspend fun unlockedDevices(token: String) = serverUnlocked
    }

    private val server = FakeServer()
    private var serversCreated = 0
    private var googleCalls = 0
    private var googleError: Throwable? = null
    private val local = mutableMapOf<String, LokalerStand>()
    private val remembered = mutableMapOf<String, GemerkteSicherung>()
    private var payload = "die Daten".toByteArray()
    private var now = Instant.parse("2026-11-08T12:00:00Z")

    /** The hourly backup: how often it was started and stopped. */
    private val schedule = object : CloudSchedule {
        var starts = 0
        var stops = 0
        override fun start() { starts++ }
        override fun stop() { stops++ }
    }

    /** The notifications of the automatic backup, as text. */
    private val notices = object : CloudNotices {
        val shown = mutableListOf<String>()
        override fun otherDevice(created: Instant) { shown += "otherDevice $created" }
        override fun stale(lastBackup: Instant) { shown += "stale $lastBackup" }
        override fun brake(before: Int, now: Int) { shown += "brake $before $now" }
        override fun signInAgain() { shown += "signInAgain" }
        override fun signedIn() { shown.remove("signInAgain") }
        override fun clear() { shown.removeAll { !it.startsWith("deletion ") } }
        override fun deletionPending(at: Instant) { deletionGone(); shown += "deletion $at" }
        override fun deletionGone() { shown.removeAll { it.startsWith("deletion ") } }
    }
    private var payloadReads = 0
    private var reminderCount = 3

    /** Restoring on the phone: what was compared, staged and restarted. The files are tested in `restore`. */
    private class FakeRestore : RestoreTarget {
        var comparison = sameEverywhere()
        val compared = mutableListOf<BackupContents>()
        val staged = mutableListOf<RestoreKind>()
        var discards = 0
        var restarts = 0

        // Set by the test thread, read by the steps on Dispatchers.Default.
        @Volatile var pending = false

        @Volatile var blocks = false

        fun reset() {
            compared.clear(); staged.clear(); discards = 0; restarts = 0; pending = false; blocks = false
        }

        override suspend fun compare(contents: BackupContents): Comparison {
            compared += contents
            return comparison
        }
        override fun stage(kind: RestoreKind) { staged += kind; pending = true }
        override fun discard() { discards++ }
        override fun pending() = pending
        override fun blocksBackup() = blocks || pending
        override fun restart() { restarts++ }
    }
    private val restoreTarget = FakeRestore()

    @get:Rule val tmp = TemporaryFolder()
    private val events by lazy { CloudLog(tmp.newFolder("cloud-diag"), header = { mapOf("app" to "test") }) }

    /** The logged events after the header, as JSON. */
    private fun events() = events.lines().drop(1).map(::JSONObject)

    private val keys: (String) -> LokaleAblage = { acc ->
        object : LokaleAblage {
            override fun laden(): LokalerStand? {
                brokenKeys?.let { throw it }
                return local[acc]
            }
            override fun speichern(stand: LokalerStand) { local[acc] = stand }
            override fun loeschen() { local.remove(acc) }
        }
    }

    /** Sharing (B3d-1): the checked device log, X-Wing of this device (null = older than Android 17), the contacts. */
    private val logstand = MemoryLogstand()
    private var xwing: FakeXwing? = null
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AvlDatabase::class.java)
        .allowMainThreadQueries().build()

    private fun cloud(configured: Boolean = true) = CloudBackup(
        store,
        server = { serversCreated++; server.heard = false; server },
        keys = keys,
        google = { _, nonce ->
            googleCalls++
            googleError?.let { throw it }
            "id-token-for-$nonce"
        },
        passwords = safe,
        screenLock = lock,
        wipe = {
            wiped++
            local.clear()
        },
        scope = scope,
        backupState = { acc ->
            object : SicherungsStand {
                override fun laden() = remembered[acc]
                override fun speichern(stand: GemerkteSicherung) { remembered[acc] = stand }
            }
        },
        source = { payloadReads++; payload },
        events = events,
        schedule = schedule,
        notices = notices,
        restore = restoreTarget,
        reminders = { reminderCount },
        identity = CloudIdentity(store, keys, { logstand }, { xwing }, ContactStore(db) { now }, events, { logged += it }, { now }),
        log = { logged += it },
        clock = { now },
        configured = configured,
        line = line,
        accountGone = { accountsGone += it },
    )

    /** One conversation at a time, shared with the comparison of shared reminders (design.md 18). */
    private val line = Mutex()
    private val accountsGone = mutableListOf<String>()

    /** The password service; by default the phone has none (as the older tests assume). */
    private class FakeSafe : PasswordSafe {
        var available = false
        var declines = false
        val saved = mutableListOf<Pair<String, String>>()
        var stored: String? = null
        var reads = 0

        override suspend fun save(activity: Activity, account: String, key: String) {
            if (!available) throw CreateCredentialNoCreateOptionException()
            if (declines) throw CreateCredentialCancellationException()
            saved += account to key
            stored = key
        }

        override suspend fun read(activity: Activity): String? {
            reads++
            if (!available) throw NoCredentialException()
            return stored ?: throw NoCredentialException()
        }
    }
    private val safe = FakeSafe()

    /** The screen lock (backend SE5): its answer, what it was asked for, and how many servers existed then. */
    private val lock = object : ScreenLock {
        var answer = ScreenLockAnswer.CONFIRMED
        val asked = mutableListOf<String>()
        var serversWhenAsked = -1

        override suspend fun confirm(activity: Activity, title: String, text: String): ScreenLockAnswer {
            asked += title
            serversWhenAsked = serversCreated
            return answer
        }
    }
    private var wiped = 0

    /** A new account, set up on this phone. */
    private fun ready(cloud: CloudBackup): CloudPhase.Ready {
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.ShowKey::class.java, job)
        cloud.confirmKey(true)
        blocking { job.join() }
        return cloud.status.value.phase as CloudPhase.Ready
    }
    // Copy-on-write: tests read it with any/none while the steps still log; a synchronized list
    // threw ConcurrentModificationException there once.
    private val logged = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var brokenKeys: Throwable? = null

    // Generous: under the load of the full build 10 s were too short once (Review-Lauf 5); a real hang still fails.
    private fun <T> blocking(block: suspend () -> T): T = runBlocking { withTimeout(30_000) { block() } }

    // Thrown here, outside the coroutine: the stack then shows the waiting test line, and the message the status.
    private fun CloudBackup.await(predicate: (CloudStatus) -> Boolean): CloudStatus = try {
        blocking { status.first(predicate) }
    } catch (e: TimeoutCancellationException) {
        throw AssertionError("The awaited status did not come; now: ${status.value}", e)
    }

    private fun CloudBackup.awaitPhase(phase: Class<out CloudPhase>): CloudStatus = await { phase.isInstance(it.phase) }

    /**
     * Waits for [phase] while [step] runs. If the step ends without reaching it (an error of the step), this
     * fails at once with the status instead of waiting for the time limit.
     */
    private fun CloudBackup.awaitPhase(phase: Class<out CloudPhase>, step: Job): CloudStatus = blocking {
        coroutineScope {
            val reached = async { status.first { phase.isInstance(it.phase) } }
            select<CloudStatus?> {
                reached.onAwait { it }
                step.onJoin { null }
            }.also { reached.cancel() }
        } ?: throw AssertionError("The step ended without ${phase.simpleName}: ${status.value}")
    }

    /** An existing account: keys and their backup under [key]. */
    private fun existingAccount(key: Wiederherstellungsschluessel = Wiederherstellungsschluessel.erzeugen()): Schluesselbund {
        val bund = Schluesselbund.erzeugen()
        server.backup = GeholtesBackup(bund.backupVerschluesseln(key, account), 1)
        return bund.also { existingKey = key }
    }
    private var existingKey: Wiederherstellungsschluessel? = null

    @Before
    fun clean() = blocking { store.clear() }

    @After
    fun stop() {
        scope.cancel()
        db.close()
    }

    // KRITISCH: switched off means no network and no key (PS8).
    @Test
    fun switchedOffNothingReachesGoogleOrTheServer() {
        val cloud = cloud()
        blocking { cloud.load().join() }
        blocking { cloud.signIn(activity).join() }
        blocking { cloud.continueSetup().join() }
        assertEquals(CloudPhase.Off, cloud.status.value.phase)
        assertEquals(0, serversCreated)
        assertEquals(0, googleCalls)
    }

    @Test
    fun switchingOnAsksForSignInWithoutNetwork() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        assertEquals(CloudPhase.SignedOut, cloud.status.value.phase)
        assertEquals(0, serversCreated)
    }

    // KRITISCH: no backup on the server whose recovery key nobody has (Einrichtung).
    @Test
    fun aNewAccountUploadsOnlyAfterTheKeyIsWrittenDown() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        val shown = (cloud.awaitPhase(CloudPhase.ShowKey::class.java).phase as CloudPhase.ShowKey).key
        assertNull("nothing uploaded before the confirmation", server.backup)
        assertTrue("nothing stored before the confirmation", local.isEmpty())

        cloud.confirmKey(true)
        blocking { job.join() }
        val ready = cloud.status.value.phase as CloudPhase.Ready
        val uploaded = requireNotNull(server.backup)
        // The key on screen is the one that opens the uploaded backup.
        val restored = Schluesselbund.ausBackup(uploaded.chiffrat, Wiederherstellungsschluessel.ausText(shown), account)
        assertEquals(restored.person.oeffentlich.fingerabdruck(), ready.fingerprint)
        assertEquals(ready.fingerprint, local.getValue(account).bund.person.oeffentlich.fingerabdruck())
        assertNull(local.getValue(account).offenesBackup)
        assertTrue(ready.unlocked)
    }

    // KRITISCH: keys whose backup is not on the server yet are not "set up"; continuing uploads
    // the same backup, so the key already written down stays valid.
    @Test
    fun aFailedUploadIsNotSetUpAndContinuingUploadsTheSameKeys() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        server.uploadError = Serverfehler(ConnectException(Code.UNAVAILABLE), vomDienst = false)
        val job = cloud.signIn(activity)
        val shown = (cloud.awaitPhase(CloudPhase.ShowKey::class.java).phase as CloudPhase.ShowKey).key
        cloud.confirmKey(true)
        blocking { job.join() }
        assertEquals(CloudPhase.NotSetUp, cloud.status.value.phase)
        assertNull(server.backup)
        assertNotNull("kept locally with the open backup", local[account]?.offenesBackup)

        server.uploadError = null
        blocking { cloud.continueSetup().join() }
        val ready = cloud.status.value.phase as CloudPhase.Ready
        assertEquals(1, server.uploads)
        val restored = Schluesselbund.ausBackup(requireNotNull(server.backup).chiffrat, Wiederherstellungsschluessel.ausText(shown), account)
        assertEquals(restored.person.oeffentlich.fingerabdruck(), ready.fingerprint)
        assertNull(local.getValue(account).offenesBackup)
    }

    // KRITISCH (B3d-1): keys whose backup is not on the server yet are not published for sharing,
    // also on a device the server already counts as unlocked.
    @Test
    fun keysWithoutUploadedBackupAreNotPublishedForSharing() {
        server.unlockedAtSignIn = true
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        server.uploadError = Serverfehler(ConnectException(Code.UNAVAILABLE), vomDienst = false)
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.ShowKey::class.java)
        cloud.confirmKey(true)
        blocking { job.join() }
        assertNotNull(local[account]?.offenesBackup)
        assertTrue(blocking { store.unlocked() })
        blocking { cloud.openSharing().join() }
        assertTrue(server.deviceLog.entries.isEmpty())
        assertTrue(server.people.bundles.isEmpty())
    }

    // KRITISCH: the backup may fail, the app may not (backend.md).
    @Test
    fun anUnreadableKeyFileAtStartIsAnErrorNotACrash() {
        val cloud = cloud()
        blocking {
            store.setEnabled(true)
            store.speichern(Sitzung(account, DEVICE, "token", 4_000_000_000))
        }
        brokenKeys = KeysOfOtherAccount()
        blocking { cloud.load().join() }
        assertEquals(CloudPhase.NotSetUp, cloud.status.value.phase)
        assertNotNull(cloud.status.value.error)
    }

    @Test
    fun aFailedGoogleSignInLogsWhatGoogleSaid() {
        googleError = GetCredentialUnknownException("[28444] Developer console is not set up correctly.")
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        blocking { cloud.signIn(activity).join() }
        assertEquals(CloudPhase.SignedOut, cloud.status.value.phase)
        assertTrue(logged.toString(), logged.any { "28444" in it })
    }

    @Test
    fun aServerErrorIsLoggedWithItsCode() {
        server.signInError = Serverfehler(ConnectException(Code.RESOURCE_EXHAUSTED), vomDienst = true)
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        blocking { cloud.signIn(activity).join() }
        assertTrue(logged.toString(), logged.any { "resource_exhausted" in it && "vomDienst=true" in it })
    }

    @Test
    fun notConfirmingTheKeyStoresNothing() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.ShowKey::class.java)
        cloud.confirmKey(false)
        blocking { job.join() }
        assertEquals(CloudPhase.NotSetUp, cloud.status.value.phase)
        assertTrue(cloud.status.value.error.orEmpty().startsWith("Einrichtung abgebrochen"))
        assertNull(server.backup)
        assertTrue(local.isEmpty())
    }

    @Test
    fun anExistingAccountNeedsTheRightKeyAndUnlocksTheDevice() {
        val bund = existingAccount()
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)

        cloud.awaitPhase(CloudPhase.AskKey::class.java)
        cloud.submitKey(Wiederherstellungsschluessel.erzeugen().alsText()) // valid, but not this account's
        cloud.await { it.phase == CloudPhase.AskKey && it.notes.any { n -> "passt nicht" in n } }
        assertEquals(0, server.unlocks)
        assertTrue(local.isEmpty())

        cloud.submitKey(requireNotNull(existingKey).alsText())
        blocking { job.join() }
        val ready = cloud.status.value.phase as CloudPhase.Ready
        assertEquals(bund.person.oeffentlich.fingerabdruck(), ready.fingerprint)
        assertEquals(1, server.unlocks)
        assertTrue(ready.unlocked)
        // Found on the emulator: the prompt for the key stayed after it was entered.
        assertEquals(emptyList<String>(), cloud.status.value.notes)
    }

    // KRITISCH: the server rejects the first backup when another device of the account is unlocked
    // (Review-Lauf 9). Then nothing of it stays, and the person learns the shown key is not valid.
    @Test
    fun aRejectedFirstBackupLeavesNoKeysAndSaysTheKeyIsNotValid() {
        server.otherUnlockedDevice = true
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.ShowKey::class.java)
        cloud.confirmKey(true)
        blocking { job.join() }
        assertEquals(CloudPhase.NotSetUp, cloud.status.value.phase)
        assertTrue(cloud.status.value.error.orEmpty(), "gilt nicht" in cloud.status.value.error.orEmpty())
        assertNull(server.backup)
        assertTrue(local.isEmpty())
        assertFalse(blocking { store.unlocked() })
    }

    // R3 of Review-Lauf 9: a set-up device that is not unlocked unlocks itself with the key later.
    @Test
    fun aSetUpDeviceThatIsNotUnlockedUnlocksWithTheKeyLater() {
        val bund = existingAccount()
        local[account] = LokalerStand(bund, null)
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.AskKey::class.java)
        cloud.submitKey(null) // later
        blocking { job.join() }
        assertEquals(false, (cloud.status.value.phase as CloudPhase.Ready).unlocked)
        assertEquals(0, server.unlocks)

        val again = cloud.continueSetup()
        cloud.awaitPhase(CloudPhase.AskKey::class.java)
        cloud.submitKey(requireNotNull(existingKey).alsText())
        blocking { again.join() }
        assertEquals(true, (cloud.status.value.phase as CloudPhase.Ready).unlocked)
        assertEquals(1, server.unlocks)
        assertTrue(blocking { store.unlocked() })
    }

    @Test
    fun cancellingTheKeyEntryLeavesTheDeviceWithoutKeys() {
        existingAccount()
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.AskKey::class.java)
        cloud.submitKey(null)
        blocking { job.join() }
        assertEquals(CloudPhase.NotSetUp, cloud.status.value.phase)
        assertNotNull(cloud.status.value.error)
        assertTrue(local.isEmpty())
        assertEquals(0, server.unlocks)
    }

    @Test
    fun cancellingAtGoogleShowsNoError() {
        googleError = GetCredentialCancellationException()
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        blocking { cloud.signIn(activity).join() }
        assertEquals(CloudPhase.SignedOut, cloud.status.value.phase)
        assertNull(cloud.status.value.error)
        assertEquals(0, server.signIns)
    }

    // KRITISCH: a 403 from the locked service (kill switch) is an outage, not a verdict on the device.
    @Test
    fun theKillSwitchIsShownAsAnOutage() {
        server.signInError = Serverfehler(ConnectException(Code.PERMISSION_DENIED), vomDienst = false)
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        blocking { cloud.signIn(activity).join() }
        assertEquals(CloudPhase.SignedOut, cloud.status.value.phase)
        assertTrue(cloud.status.value.error.orEmpty().contains("nicht erreichbar"))
    }

    @Test
    fun aRejectedSessionIsForgottenAndAsksForSignIn() {
        val cloud = cloud()
        blocking {
            store.setEnabled(true)
            store.speichern(Sitzung(account, DEVICE, "alt", 1))
        }
        server.sessionError = AnmeldungAbgelehnt()
        blocking { cloud.continueSetup().join() }
        assertEquals(CloudPhase.SignedOut, cloud.status.value.phase)
        assertNull(blocking { store.lesen() })
    }

    @Test
    fun offKeepsTheKeysAndOnAgainIsReadyWithoutNetwork() {
        val first = cloud()
        blocking { first.setEnabled(true).join() }
        val job = first.signIn(activity)
        first.awaitPhase(CloudPhase.ShowKey::class.java)
        first.confirmKey(true)
        blocking { job.join() }
        val fingerprint = (first.status.value.phase as CloudPhase.Ready).fingerprint
        blocking { first.setEnabled(false).join() }
        assertEquals(CloudPhase.Off, first.status.value.phase)

        // After an app restart.
        serversCreated = 0
        val again = cloud()
        blocking { again.setEnabled(true).join() }
        assertEquals(fingerprint, (again.status.value.phase as CloudPhase.Ready).fingerprint)
        assertEquals(0, serversCreated)
    }

    @Test
    fun aSecondTapWhileSettingUpDoesNothing() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.ShowKey::class.java)
        blocking { cloud.signIn(activity).join() }
        assertEquals(1, googleCalls)
        assertTrue(cloud.status.value.phase is CloudPhase.ShowKey)
        cloud.confirmKey(false)
        blocking { job.join() }
    }

    @Test
    fun onlyAnAnswerOfTheServiceItselfCountsAsItsVerdict() {
        val fromService = CloudErrors.describe(Serverfehler(ConnectException(Code.RESOURCE_EXHAUSTED), vomDienst = true))
        val fromBefore = CloudErrors.describe(Serverfehler(ConnectException(Code.RESOURCE_EXHAUSTED), vomDienst = false))
        assertTrue(fromService.orEmpty().contains("resource_exhausted"))
        assertTrue(fromBefore.orEmpty().contains("nicht erreichbar"))
    }

    // --- Password service (Anf. 7.33) -------------------------------------------------

    // KRITISCH (A-15): the password service gets the key only on request, never by itself, with
    // or without an activity; kept written down, it never sees it.
    @Test
    fun aNewKeyGoesToThePasswordServiceOnlyOnRequest() {
        safe.available = true
        val starts = listOf<Pair<String, (CloudBackup) -> Job>>(
            "Anmelden" to { it.signIn(activity) },
            "Einrichtung fortsetzen" to { it.continueSetup(activity) },
            "ohne Activity" to { it.continueSetup() },
        )
        for ((case, start) in starts) {
            blocking { store.clear() }
            local.clear()
            server.backup = null
            safe.saved.clear()
            val cloud = cloud()
            blocking {
                store.setEnabled(true)
                store.speichern(Sitzung(account, DEVICE, "token", 4_000_000_000))
            }
            val job = start(cloud)
            val shown = cloud.awaitPhase(CloudPhase.ShowKey::class.java).phase as CloudPhase.ShowKey
            assertFalse(case, shown.saved)
            cloud.confirmKey(true)
            blocking { job.join() }
            assertTrue(case, cloud.status.value.phase is CloudPhase.Ready)
            assertEquals(case, emptyList<Pair<String, String>>(), safe.saved)
        }
    }

    // KRITISCH: the key saved on request is the one that opens the uploaded backup, and saving it
    // does not replace the confirmation: nothing is uploaded before.
    @Test
    fun theKeySavedOnRequestOpensTheBackup() {
        safe.available = true
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        val key = (cloud.awaitPhase(CloudPhase.ShowKey::class.java).phase as CloudPhase.ShowKey).key
        blocking { cloud.saveKey(activity).join() }
        val shown = cloud.status.value.phase as CloudPhase.ShowKey
        assertTrue(shown.saved)
        assertEquals(listOf(account to key), safe.saved)
        assertNull("nothing uploaded before the confirmation", server.backup)

        cloud.confirmKey(true)
        blocking { job.join() }
        val ready = cloud.status.value.phase as CloudPhase.Ready
        val restored = Schluesselbund.ausBackup(
            requireNotNull(server.backup).chiffrat, Wiederherstellungsschluessel.ausText(safe.saved.single().second), account,
        )
        assertEquals(restored.person.oeffentlich.fingerabdruck(), ready.fingerprint)
    }

    // KRITISCH: the key never goes into the log, whether saving works or not.
    @Test
    fun theKeyIsNeverLogged() {
        for (available in listOf(true, false)) {
            blocking { store.clear() }
            local.clear()
            server.backup = null
            safe.available = available
            logged.clear()
            val cloud = cloud()
            blocking { cloud.setEnabled(true).join() }
            val job = cloud.signIn(activity)
            val key = (cloud.awaitPhase(CloudPhase.ShowKey::class.java).phase as CloudPhase.ShowKey).key
            blocking { cloud.saveKey(activity).join() }
            cloud.confirmKey(true)
            blocking { job.join() }
            assertTrue("available=$available: $logged", logged.any { "password service" in it })
            assertFalse("available=$available: $logged", logged.any { key in it || key.replace("-", "") in it })
        }
    }

    @Test
    fun declinedTheKeyIsShownToWriteDownAndCanBeSavedLater() {
        safe.available = true
        safe.declines = true
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.ShowKey::class.java)
        blocking { cloud.saveKey(activity).join() }
        assertTrue(logged.any { "not saved" in it })
        val shown = cloud.status.value.phase as CloudPhase.ShowKey
        assertFalse(shown.saved)
        assertNull("declining is no error", cloud.status.value.error)

        safe.declines = false
        blocking { cloud.saveKey(activity).join() }
        assertEquals(CloudPhase.ShowKey(shown.key, saved = true), cloud.status.value.phase)
        assertEquals(listOf(account to shown.key), safe.saved)
        cloud.confirmKey(false)
        blocking { job.join() }
    }

    @Test
    fun anExistingAccountTakesTheKeyFromThePasswordService() {
        val bund = existingAccount()
        safe.available = true
        safe.stored = requireNotNull(existingKey).alsText()
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        blocking { cloud.signIn(activity).join() }
        val ready = cloud.status.value.phase as CloudPhase.Ready
        assertEquals(bund.person.oeffentlich.fingerabdruck(), ready.fingerprint)
        assertEquals(1, server.unlocks)
    }

    // KRITISCH: a wrong key in the password service asks the person; it is not tried again and again.
    @Test
    fun aWrongKeyFromThePasswordServiceAsksThePersonOnce() {
        existingAccount()
        safe.available = true
        safe.stored = Wiederherstellungsschluessel.erzeugen().alsText()
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.await { it.phase == CloudPhase.AskKey && it.notes.any { n -> "passt nicht" in n } }
        assertEquals(1, safe.reads)
        assertEquals(0, server.unlocks)

        cloud.submitKey(requireNotNull(existingKey).alsText())
        blocking { job.join() }
        assertTrue(cloud.status.value.phase is CloudPhase.Ready)
        assertEquals(1, safe.reads)
    }

    @Test
    fun withNothingInThePasswordServiceThePersonTypesOrFetchesTheKey() {
        existingAccount()
        safe.available = true
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.AskKey::class.java)
        assertNull(cloud.status.value.error)

        // Saved there meanwhile, then fetched with the button.
        safe.stored = requireNotNull(existingKey).alsText()
        blocking { cloud.fetchKey(activity).join() }
        blocking { job.join() }
        assertTrue(cloud.status.value.phase is CloudPhase.Ready)
        assertEquals(2, safe.reads)
    }

    // --- Konto löschen (backend B1, R-3) --------------------------------------------------

    /** Set up and backed up by hand: the hourly backup may run. */
    private fun backedUpByHand(cloud: CloudBackup): CloudPhase.Ready {
        ready(cloud)
        blocking { cloud.backUp().join() }
        return cloud.status.value.phase as CloudPhase.Ready
    }

    private fun event(id: String) = events().filter { it.getString("ereignis") == id }

    // KRITISCH: an unlocked device deletes the account at once; afterwards nothing of the old
    // setup is left on the phone, and it can be set up anew.
    @Test
    fun anUnlockedDeviceDeletesTheAccountAndCanSetUpAnew() {
        val cloud = cloud()
        val before = backedUpByHand(cloud)
        val stops = schedule.stops
        blocking { cloud.deleteAccount(activity).join() }
        assertEquals(CloudPhase.Off, cloud.status.value.phase)
        assertNull(cloud.status.value.error)
        assertTrue(server.accountDeleted)
        // Its shares are gone on the server, so the phone forgets them, too.
        assertEquals(listOf(before.account), accountsGone)
        assertEquals(1, wiped)
        assertTrue(local.isEmpty())
        assertNull(blocking { store.lesen() })
        assertEquals(stops + 1, schedule.stops)
        assertNull(cloud.status.value.deletion)
        assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { "auf dem Server gelöscht" in it })
        assertEquals(1, event("geloescht").count { it.getString("bereich") == "konto" })

        val again = ready(cloud)
        assertTrue("new keys", again.fingerprint != before.fingerprint)
    }

    // KRITISCH: a device that is not unlocked only requests the deletion. It keeps its keys (to
    // read the data and to see the date), and its own request is no notification.
    @Test
    fun aDeviceThatIsNotUnlockedOnlyRequestsAndKeepsItsKeys() {
        val cloud = cloud()
        val before = backedUpByHand(cloud)
        server.unlockedHere = false
        blocking { cloud.deleteAccount(activity).join() }
        val status = cloud.status.value
        assertNull(status.error)
        assertFalse(server.accountDeleted)
        assertEquals(now.plus(Duration.ofDays(7)), status.deletion)
        assertEquals(before, status.phase)
        assertEquals(0, wiped)
        assertTrue(local.isNotEmpty())
        assertNotNull(blocking { store.lesen() })
        assertTrue(notices.shown.toString(), notices.shown.none { it.startsWith("deletion") })
        assertEquals(1, event("loeschung_beantragt").size)
        assertTrue(status.notes.toString(), status.notes.any { "nur beantragt" in it })
    }

    // KRITISCH: the server just not reachable, nothing is deleted on the phone.
    @Test
    fun withoutTheServerNothingIsDeletedOnThePhone() {
        val cloud = cloud()
        val before = backedUpByHand(cloud)
        server.deletionError = Serverfehler(ConnectException(Code.UNAVAILABLE), vomDienst = false)
        blocking { cloud.deleteAccount(activity).join() }
        assertEquals(before, cloud.status.value.phase)
        assertTrue(cloud.status.value.error.orEmpty().contains("nicht erreichbar"))
        assertEquals(0, wiped)
        assertTrue(local.isNotEmpty())
        assertNotNull(blocking { store.lesen() })
        assertNull(cloud.status.value.deletion)
    }

    // KRITISCH: a request made elsewhere (perhaps with a taken-over Google account) shows here
    // once as a notification and in the status; cancelled elsewhere, both go (backend B1).
    @Test
    fun aRequestFromElsewhereShowsOnceAndGoesWhenCancelledElsewhere() {
        val cloud = cloud()
        backedUpByHand(cloud)
        val at = now.plus(Duration.ofDays(7))
        server.deletionAt = at
        now = now.plus(Duration.ofDays(1))
        auto(cloud)
        assertEquals(at, cloud.status.value.deletion)
        assertEquals(listOf("deletion $at"), notices.shown)
        assertEquals(1, event("loeschung_gemeldet").size)

        // Heard again: no second notification, no second event.
        now = now.plus(Duration.ofDays(1))
        auto(cloud)
        assertEquals(1, event("loeschung_gemeldet").size)
        // Backing up by hand clears the backup's notices, not this one.
        blocking { cloud.backUp().join() }
        assertEquals(listOf("deletion $at"), notices.shown)

        server.deletionAt = null
        now = now.plus(Duration.ofDays(1))
        auto(cloud)
        assertNull(cloud.status.value.deletion)
        assertTrue(notices.shown.toString(), notices.shown.isEmpty())
        val cancelled = event("loeschung_abgebrochen").single()
        assertFalse(cancelled.getJSONObject("felder").getBoolean("hier"))
    }

    // KRITISCH: the hourly backup asks the server at least daily, also while the data stay
    // unchanged and nothing is uploaded; within the day it does not ask again.
    @Test
    fun theHourlyBackupAsksAboutADeletionDailyEvenWithUnchangedData() {
        val cloud = cloud()
        backedUpByHand(cloud)
        val data = server.data
        val renewals = server.renewals
        for (hour in 1..22) {
            now = now.plusSeconds(3600)
            auto(cloud)
        }
        assertEquals("within the day", renewals, server.renewals)
        now = now.plusSeconds(3600)
        auto(cloud)
        assertEquals("after 23 hours", renewals + 1, server.renewals)
        now = now.plusSeconds(3600)
        auto(cloud)
        assertEquals("the hour after", renewals + 1, server.renewals)
        assertEquals("nothing uploaded", data, server.data)
    }

    // Only an unlocked device may cancel; due already, nobody can.
    @Test
    fun cancellingTheDeletionNeedsAnUnlockedDeviceAndTime() {
        data class Case(val name: String, val unlocked: Boolean, val error: Throwable?, val says: String?)
        val cases = listOf(
            Case("freigeschaltet", true, null, null),
            Case("nicht freigeschaltet", false, null, "nicht freigeschaltet"),
            Case("schon fällig", true, LoeschungLaeuft(), "schon fällig"),
        )
        for (case in cases) {
            blocking { store.clear() }
            local.clear()
            remembered.clear()
            server.data = null
            server.backup = null
            server.unlockedHere = true
            server.cancelError = null
            notices.shown.clear()
            val cloud = cloud()
            backedUpByHand(cloud)
            val at = now.plus(Duration.ofDays(7))
            server.deletionAt = at
            now = now.plus(Duration.ofDays(1))
            auto(cloud)
            assertEquals(case.name, at, cloud.status.value.deletion)

            server.unlockedHere = case.unlocked
            server.cancelError = case.error
            blocking { cloud.cancelDeletion().join() }
            val status = cloud.status.value
            if (case.says == null) {
                assertNull(case.name, status.error)
                assertNull(case.name, server.deletionAt)
                assertNull(case.name, status.deletion)
                assertTrue(case.name, notices.shown.isEmpty())
                assertTrue(case.name, event("loeschung_abgebrochen").last().getJSONObject("felder").getBoolean("hier"))
            } else {
                assertTrue("${case.name}: ${status.error}", status.error.orEmpty().contains(case.says))
                assertEquals(case.name, at, server.deletionAt)
                assertEquals(case.name, at, status.deletion)
                assertEquals(case.name, listOf("deletion $at"), notices.shown)
            }
        }
    }

    // KRITISCH (backend SE5): deleting the account or the backup goes on only after the screen
    // lock, asked before anything reaches the server; declined, nothing is deleted anywhere.
    // Without a screen lock it goes on, logged (DSGVO Art. 17).
    @Test
    fun deletingNeedsTheScreenLockBeforeTheServer() {
        val steps = listOf<Pair<String, (CloudBackup) -> Job>>(
            "Konto löschen" to { it.deleteAccount(activity) },
            "Sicherung löschen" to { it.deleteBackup(activity) },
        )
        for ((title, step) in steps) {
            for (answer in ScreenLockAnswer.entries) {
                val case = "$title, $answer"
                blocking { store.clear() }
                local.clear()
                remembered.clear()
                server.data = null
                server.backup = null
                server.accountDeleted = false
                lock.answer = ScreenLockAnswer.CONFIRMED
                val cloud = cloud()
                backedUpByHand(cloud)
                val data = server.data
                val servers = serversCreated
                val eventsBefore = events().size
                lock.asked.clear()
                lock.answer = answer
                blocking { step(cloud).join() }

                assertEquals(case, listOf(title), lock.asked)
                assertEquals(case, servers, lock.serversWhenAsked)
                val deleted = if (title == "Konto löschen") server.accountDeleted else server.data == null
                assertEquals(case, answer != ScreenLockAnswer.DECLINED, deleted)
                val logged = events().drop(eventsBefore).map { it.getString("ereignis") }
                if (answer == ScreenLockAnswer.DECLINED) {
                    assertEquals(case, servers, serversCreated)
                    assertEquals(case, data, server.data)
                    assertTrue(case, local.isNotEmpty())
                    assertNull(case, cloud.status.value.error)
                    assertTrue(case, cloud.status.value.notes.any { "Nicht mit der Displaysperre bestätigt" in it })
                    assertEquals(case, listOf("nicht_bestaetigt"), logged)
                }
                assertEquals(case, answer == ScreenLockAnswer.NO_LOCK, "ohne_displaysperre" in logged)
            }
        }
        lock.answer = ScreenLockAnswer.CONFIRMED
    }

    // Only the destructive steps ask; backing up, cancelling a deletion and signing out do not.
    @Test
    fun theOtherStepsAskForNoScreenLock() {
        val cloud = cloud()
        backedUpByHand(cloud)
        payload = "neu".toByteArray()
        blocking { cloud.backUp().join() }
        blocking { cloud.cancelDeletion().join() }
        blocking { cloud.signOut().join() }
        assertEquals(emptyList<String>(), lock.asked)
    }

    @Test
    fun signedOutAResetOnlyClearsThePhone() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        blocking { cloud.resetPhone().join() }
        assertEquals(CloudPhase.Off, cloud.status.value.phase)
        assertEquals(1, wiped)
        assertEquals(0, serversCreated)
        assertEquals(1, event("zurueckgesetzt").size)
    }

    @Test
    fun switchedOffNeitherResetNorDeletionDoAnything() {
        val cloud = cloud()
        blocking { cloud.resetPhone().join() }
        blocking { cloud.deleteAccount(activity).join() }
        blocking { cloud.cancelDeletion().join() }
        assertEquals(0, wiped)
        assertEquals(0, serversCreated)
    }

    // --- Step 5: checking, restoring, brake, deleting (cloud-entscheidungen.md W, R) ---------

    /** A payload the app could restore (the fake does not open the database). */
    private fun zip(db: String, settings: String = "{}") = BackupZip.pack(BackupContents(db.toByteArray(), settings))

    /** Set up and backed up by hand once, with a restorable payload. */
    private fun backedUp(cloud: CloudBackup) {
        payload = zip("die Daten")
        ready(cloud)
        blocking { cloud.backUp().join() }
    }

    /** "Wiederherstellen" up to the question, then [yes]. */
    private fun restore(cloud: CloudBackup, yes: Boolean): CloudPhase.AskRestore {
        val job = cloud.restore()
        val asked = cloud.awaitPhase(CloudPhase.AskRestore::class.java).phase as CloudPhase.AskRestore
        cloud.answerRestore(yes)
        blocking { job.join() }
        return asked
    }

    // KRITISCH: checking replaces nothing and leaves the device's backup state as it is (W-1).
    @Test
    fun checkingComparesAndChangesNothing() {
        val cloud = cloud()
        backedUp(cloud)
        val state = remembered.toMap()
        val data = server.data
        val last = blocking { store.lastBackup(account) }

        blocking { cloud.check().join() }
        val report = requireNotNull(cloud.status.value.report)
        assertTrue(report.unchanged)
        assertTrue(report.fromThisDevice)
        assertTrue(report.comparison.same)
        assertEquals("die Daten", String(restoreTarget.compared.single().database))
        assertEquals(1, restoreTarget.discards)
        assertTrue(restoreTarget.staged.isEmpty())
        assertEquals(0, restoreTarget.restarts)
        assertEquals(state, remembered)
        assertEquals(data, server.data)
        assertEquals(last, blocking { store.lastBackup(account) })
        val checked = events().single { it.getString("ereignis") == "geprueft" }.getJSONObject("felder")
        assertTrue(checked.getBoolean("gleich"))
        assertNull(cloud.status.value.error)
    }

    @Test
    fun checkingAfterAChangeSaysTheDataChangedSince() {
        val cloud = cloud()
        backedUp(cloud)
        payload = zip("geändert")
        restoreTarget.comparison = oneReminderChanged()
        blocking { cloud.check().join() }
        val report = requireNotNull(cloud.status.value.report)
        assertFalse(report.unchanged)
        assertFalse(report.comparison.same)
    }

    // KRITISCH: a damaged or newer backup ends before anything is compared or asked (W-4).
    @Test
    fun aDamagedOrNewerBackupIsNotCompared() {
        val cases = listOf<Pair<String, () -> Unit>>(
            "keine ZIP-Datei" to { replaceOnServer("kaputt".toByteArray(), 8) },
            "neueres Schema" to { replaceOnServer(zip("neu"), AvlDatabase.VERSION + 1) },
        )
        for ((case, damage) in cases) {
            val cloud = cloud()
            backedUp(cloud)
            damage()
            restoreTarget.compared.clear()
            blocking { cloud.check().join() }
            assertTrue(case, restoreTarget.compared.isEmpty())
            assertNotNull(case, cloud.status.value.error)
            assertNull(case, cloud.status.value.report)
            blocking { cloud.restore().join() }
            assertTrue(case, restoreTarget.staged.isEmpty())
            assertEquals(case, 0, restoreTarget.restarts)
            blocking { store.clear() }
            local.clear()
            remembered.clear()
            server.data = null
            server.backup = null
        }
    }

    /** Replaces the backup on the server by one of this device with [nutzlast]. */
    private fun replaceOnServer(nutzlast: ByteArray, schema: Int) {
        val before = requireNotNull(server.data)
        val c = Datensicherung.verschluesseln(
            Sicherung(Sicherungskopf(onServer().kopf.zaehler, now, DEVICE, schema), nutzlast),
            local.getValue(account).bund.tresor,
            account,
        )
        server.data = GeholteSicherung(c, before.version)
    }

    // KRITISCH: only a yes after the comparison stages the swap and restarts (W-5); a no leaves
    // nothing behind but a line in the diagnose log.
    @Test
    fun restoringStagesOnlyAfterYes() {
        for (yes in listOf(false, true)) {
            val cloud = cloud()
            backedUp(cloud)
            restoreTarget.reset()
            logged.clear()
            val stops = schedule.stops
            val asked = restore(cloud, yes)
            assertTrue(asked.report.fromThisDevice)
            // W-7 only for data of another device: the own backup keeps the automatic backup.
            assertNotNull(blocking { store.lastBackup(account) })
            assertEquals(stops, schedule.stops)
            if (yes) {
                assertEquals(listOf(RestoreKind.CLOUD), restoreTarget.staged)
                assertEquals(1, restoreTarget.restarts)
                assertEquals(0, restoreTarget.discards)
                assertTrue(events().any { it.getString("ereignis") == "bereit" })
                assertFalse(logged.toString(), logged.any { "restore declined" in it })
            } else {
                assertTrue(restoreTarget.staged.isEmpty())
                assertEquals(0, restoreTarget.restarts)
                assertEquals(1, restoreTarget.discards)
                assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { "Nichts wiederhergestellt" in it })
                assertTrue(logged.toString(), logged.any { "restore declined" in it })
            }
            blocking { store.clear() }
            local.clear()
            remembered.clear()
            server.data = null
            server.backup = null
        }
    }

    // KRITISCH: data from another device (W-7): afterwards nothing is backed up automatically, and
    // by hand it asks before it replaces the other device's backup.
    @Test
    fun restoringFromAnotherDeviceNeverOverwritesItsBackupUnasked() {
        val cloud = cloud()
        backedUp(cloud)
        anotherDeviceBacksUpOver(Instant.parse("2026-11-08T12:30:00Z"), zip("fremd"))
        val theirs = server.data
        val stops = schedule.stops

        val asked = restore(cloud, yes = true)
        assertFalse(asked.report.fromThisDevice)
        assertEquals(listOf(RestoreKind.CLOUD), restoreTarget.staged)
        assertNull(blocking { store.lastBackup(account) })
        assertEquals(stops + 1, schedule.stops)
        restoreTarget.pending = false // the restart swapped the data in

        payload = zip("fremd, hier geändert")
        auto(cloud)
        assertEquals(theirs, server.data)

        val job = cloud.backUp()
        cloud.awaitPhase(CloudPhase.AskOverwrite::class.java)
        cloud.answerOverwrite(false)
        blocking { job.join() }
        assertEquals(theirs, server.data)
    }

    // KRITISCH: W-7 for a restore on the phone (daily copy, undo): the older data are not backed
    // up automatically; a backup by hand uploads them and the automatic backup runs again.
    @Test
    fun afterARestoreOnThePhoneOnlyABackupByHandUploads() {
        val cloud = cloud()
        backedUp(cloud)
        val newer = server.data
        val stops = schedule.stops

        blocking { cloud.restoredOnThePhone() }
        assertNull(blocking { store.lastBackup(account) })
        assertEquals(stops + 1, schedule.stops)
        payload = zip("älterer Stand")
        auto(cloud)
        assertEquals(newer, server.data)

        blocking { cloud.backUp().join() }
        assertTrue(onServer().nutzlast.contentEquals(payload))
        payload = zip("danach geändert")
        auto(cloud)
        assertTrue("automatic again", onServer().nutzlast.contentEquals(payload))
    }

    // KRITISCH: while a restore waits for the restart nothing is backed up; after a failed swap
    // only the automatic backup waits (W-5, step 5).
    @Test
    fun aPendingOrFailedRestoreHoldsTheBackup() {
        val cloud = cloud()
        backedUp(cloud)
        val data = server.data
        payload = zip("neu")

        restoreTarget.pending = true
        blocking { cloud.backUp().join() }
        auto(cloud)
        assertEquals(data, server.data)
        assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { "Neustart" in it })

        restoreTarget.pending = false
        restoreTarget.blocks = true
        auto(cloud)
        assertEquals(data, server.data)
        blocking { cloud.backUp().join() }
        assertTrue(onServer().nutzlast.contentEquals(payload))
    }

    // KRITISCH: the brake (R-2) holds when more than 10 or more than half the reminders are gone;
    // fewer losses and growth do not.
    @Test
    fun theBrakeHoldsOnlyForLargeLosses() {
        val cases = listOf(
            Triple("20 -> 9: mehr als 10 weg", 20 to 9, true),
            Triple("20 -> 10: genau 10 weg, genau die Hälfte", 20 to 10, false),
            Triple("30 -> 19: 11 weg", 30 to 19, true),
            Triple("5 -> 2: mehr als die Hälfte weg", 5 to 2, true),
            Triple("5 -> 3: weniger als die Hälfte", 5 to 3, false),
            Triple("1 -> 0: der letzte weg", 1 to 0, true),
            Triple("0 -> 0", 0 to 0, false),
            Triple("10 -> 12: mehr geworden", 10 to 12, false),
        )
        for ((case, counts, brakes) in cases) assertEquals(case, brakes, CloudUpload.brakes(counts.first, counts.second))
    }

    // KRITISCH: the automatic backup does not carry a large loss to the server (R-2); by hand it
    // asks, and only yes uploads.
    @Test
    fun theBrakeStopsTheAutomaticBackupAndAsksByHand() {
        val cloud = cloud()
        reminderCount = 20
        backedUp(cloud)
        val data = server.data

        reminderCount = 5
        payload = zip("viel weniger")
        auto(cloud)
        assertEquals(data, server.data)
        assertEquals(listOf("brake 20 5"), notices.shown)
        assertTrue(blocking { store.braked() })
        assertTrue((cloud.status.value.phase as CloudPhase.Ready).braked)

        val reads = payloadReads
        auto(cloud)
        assertEquals("braked: not even the data are read", reads, payloadReads)

        var job = cloud.backUp()
        assertEquals(CloudPhase.AskBrake(20, 5), cloud.awaitPhase(CloudPhase.AskBrake::class.java).phase)
        cloud.answerBrake(false)
        blocking { job.join() }
        assertEquals(data, server.data)

        job = cloud.backUp()
        cloud.awaitPhase(CloudPhase.AskBrake::class.java)
        cloud.answerBrake(true)
        blocking { job.join() }
        assertTrue(onServer().nutzlast.contentEquals(payload))
        assertFalse(blocking { store.braked() })
        assertEquals(5, blocking { store.lastReminders(account) })
    }

    @Test
    fun aSmallLossIsBackedUpAutomatically() {
        val cloud = cloud()
        reminderCount = 20
        backedUp(cloud)
        reminderCount = 15
        payload = zip("etwas weniger")
        auto(cloud)
        assertTrue(onServer().nutzlast.contentEquals(payload))
        assertFalse(blocking { store.braked() })
    }

    // KRITISCH: deleting the backup (W-8) removes it on the server, keeps the key backup and the
    // keys, and the automatic backup does not upload it again.
    @Test
    fun deletingTheBackupKeepsTheKeyAndStopsTheAutomaticBackup() {
        val cloud = cloud()
        backedUp(cloud)
        val keyBackup = server.backup
        val stops = schedule.stops
        blocking { cloud.deleteBackup(activity).join() }
        assertNull(server.data)
        assertEquals(keyBackup, server.backup)
        assertTrue(local.isNotEmpty())
        assertEquals(stops + 1, schedule.stops)
        assertNull(blocking { store.lastBackup(account) })
        assertTrue(events().any { it.getString("ereignis") == "geloescht" })

        payload = zip("neu")
        auto(cloud)
        assertNull(server.data)
    }

    // KRITISCH: signing out (R-3) deletes nothing on the server, also when the server is not
    // reachable; deleting the account does.
    @Test
    fun signingOutWaitsForAComparisonOfSharedReminders() {
        val cloud = cloud()
        backedUp(cloud)
        blocking {
            // KRITISCH: a comparison that renews and stores the session would undo the sign-out.
            line.lock()
            val job = cloud.signOut()
            delay(200)
            assertNotNull(store.lesen())
            line.unlock()
            job.join()
            assertNull(store.lesen())
            assertFalse("free again", line.isLocked)
            assertTrue("the shares stay for the next sign-in", accountsGone.isEmpty())
        }
    }

    @Test
    fun signingOutDeletesNothingOnTheServer() {
        for (reachable in listOf(true, false)) {
            val cloud = cloud()
            backedUp(cloud)
            val data = server.data
            val keyBackup = server.backup
            wiped = 0
            server.locked.clear()
            server.sessionError = if (reachable) null else Serverfehler(ConnectException(Code.UNAVAILABLE), vomDienst = false)
            blocking { cloud.signOut().join() }
            assertEquals(CloudPhase.Off, cloud.status.value.phase)
            assertEquals(data, server.data)
            assertEquals(keyBackup, server.backup)
            assertFalse(server.accountDeleted)
            assertEquals(1, wiped)
            assertNull(blocking { store.lesen() })
            if (reachable) {
                assertEquals(listOf(DEVICE), server.locked)
            } else {
                assertTrue(server.locked.isEmpty())
                assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { "nicht abgemeldet" in it })
            }
            server.sessionError = null
            server.data = null
            server.backup = null
            local.clear()
            remembered.clear()
        }
    }

    /** The data backup on the server, decrypted with this phone's vault key. */
    private fun onServer(): Sicherung =
        Datensicherung.entschluesseln(requireNotNull(server.data).chiffrat, local.getValue(account).bund.tresor, account)

    /** A backup of another device, already on the server. */
    private fun backupOfAnotherDevice(created: Instant): ByteArray {
        val c = Datensicherung.verschluesseln(
            Sicherung(Sicherungskopf(1, created, "geraet-2", 8), "fremd".toByteArray()), local.getValue(account).bund.tresor, account,
        )
        server.data = GeholteSicherung(c, 1)
        return c
    }

    // KRITISCH: switched off or not set up, nothing is read and nothing reaches the server.
    @Test
    fun switchedOffOrSignedOutBackingUpAndSendingDoNothing() {
        val cloud = cloud()
        blocking { cloud.backUp().join() }
        blocking { cloud.sendDiagnosis().join() }
        blocking { cloud.setEnabled(true).join() }
        blocking { cloud.backUp().join() }
        assertEquals(CloudPhase.SignedOut, cloud.status.value.phase)
        assertEquals(0, serversCreated)
        assertEquals(0, payloadReads)
        assertTrue(server.diagnoses.isEmpty())
    }

    @Test
    fun backingUpUploadsTheEncryptedDataAndShowsWhen() {
        val cloud = cloud()
        assertNull(ready(cloud).lastBackup)
        blocking { cloud.backUp().join() }
        val phase = cloud.status.value.phase as CloudPhase.Ready
        assertNotNull(phase.lastBackup)
        assertNull(cloud.status.value.error)
        val backup = onServer()
        assertTrue(backup.nutzlast.contentEquals(payload))
        assertEquals(DEVICE, backup.kopf.geraetId)
        assertEquals(1L, backup.kopf.zaehler)
        assertEquals(GemerkteSicherung(1, 1), remembered[account])
        assertEquals(listOf("gesichert"), events().map { it.getString("ereignis") }.filter { it == "gesichert" })
    }

    @Test
    fun aSecondBackupCountsOn() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        blocking { cloud.backUp().join() }
        assertEquals(2L, onServer().kopf.zaehler)
        assertEquals(2L, server.data?.version)
    }

    // KRITISCH: another device's backup is replaced only on yes (E-B2b-6).
    @Test
    fun anotherDevicesBackupStaysWhenThePersonSaysNo() {
        val cloud = cloud()
        ready(cloud)
        val created = Instant.parse("2026-11-01T08:00:00Z")
        val before = backupOfAnotherDevice(created)
        val job = cloud.backUp()
        assertEquals(CloudPhase.AskOverwrite(created), cloud.awaitPhase(CloudPhase.AskOverwrite::class.java).phase)
        cloud.answerOverwrite(false)
        blocking { job.join() }
        assertTrue(server.data!!.chiffrat.contentEquals(before))
        assertNull((cloud.status.value.phase as CloudPhase.Ready).lastBackup)
        assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { "Nicht gesichert" in it })
        assertEquals(true, remembered[account]?.abgelehnt)
    }

    @Test
    fun anotherDevicesBackupIsReplacedWhenThePersonSaysYes() {
        val cloud = cloud()
        ready(cloud)
        backupOfAnotherDevice(Instant.parse("2026-11-01T08:00:00Z"))
        val job = cloud.backUp()
        cloud.awaitPhase(CloudPhase.AskOverwrite::class.java)
        cloud.answerOverwrite(true)
        blocking { job.join() }
        val backup = onServer()
        assertEquals(DEVICE, backup.kopf.geraetId)
        assertTrue(backup.nutzlast.contentEquals(payload))
        assertEquals(2L, backup.kopf.zaehler)
        assertNotNull((cloud.status.value.phase as CloudPhase.Ready).lastBackup)
    }

    @Test
    fun theDailyLimitIsShownAndLoggedWithoutText() {
        val cloud = cloud()
        ready(cloud)
        server.dataError = SicherungTageslimit()
        blocking { cloud.backUp().join() }
        assertTrue(cloud.status.value.error.orEmpty(), cloud.status.value.error.orEmpty().contains("Limit"))
        assertNull((cloud.status.value.phase as CloudPhase.Ready).lastBackup)
        val failed = events().last()
        assertEquals("fehlgeschlagen", failed.getString("ereignis"))
        assertEquals("BACKUP", failed.getJSONObject("felder").getString("schritt"))
        assertEquals("DAILY_LIMIT", failed.getJSONObject("felder").getString("art"))
        assertFalse(failed.toString(), "morgen" in failed.toString())
    }

    @Test
    fun aServerOutageIsLoggedWithItsCode() {
        val cloud = cloud()
        ready(cloud)
        server.sessionError = Serverfehler(ConnectException(Code.UNAVAILABLE), vomDienst = false)
        blocking { cloud.backUp().join() }
        val fields = events().last().getJSONObject("felder")
        assertEquals("SERVER", fields.getString("art"))
        assertEquals("UNAVAILABLE", fields.getString("code"))
        assertFalse(fields.getBoolean("vom_dienst"))
        assertNull(server.data)
    }

    @Test
    fun withoutNetworkItSaysSoAndLogsANetworkError() {
        val cloud = cloud()
        ready(cloud)
        server.sessionError = java.net.ConnectException("Failed to connect")
        blocking { cloud.backUp().join() }
        assertEquals("Kein Netz oder Server nicht erreichbar.", cloud.status.value.error)
        assertEquals("NETWORK", events().last().getJSONObject("felder").getString("art"))
        assertTrue(cloud.status.value.phase is CloudPhase.Ready)
    }

    // KRITISCH: only the backend logger's lines go out, never diag.log (it may hold titles).
    @Test
    fun aDiagnosisSendsTheLoggerAndNothingElse() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        blocking { cloud.sendDiagnosis().join() }
        val sent = GZIPInputStream(ByteArrayInputStream(server.diagnoses.single())).readBytes().toString(Charsets.UTF_8).trim().lines()
        assertEquals(events.lines().dropLast(1), sent) // the last event is "gesendet" itself
        assertEquals("kopf", JSONObject(sent[0]).getString("art"))
        assertTrue(sent.none { line -> logged.any { it in line } })
        assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { "Diagnose gesendet" in it })
    }

    @Test
    fun anAccountWithoutDiagnosisSaysSo() {
        val cloud = cloud()
        ready(cloud)
        server.diagnosisError = DiagnoseNichtFreigeschaltet()
        blocking { cloud.sendDiagnosis().join() }
        assertEquals("Dieses Konto darf keine Diagnose senden.", cloud.status.value.error)
    }

    @Test
    fun theLastBackupOfAnotherAccountIsNotShown() = blocking {
        store.setLastBackup("konto-2", 1_700_000_000, "hash", 0)
        assertNull(store.lastBackup(account))
        assertEquals(1_700_000_000L, store.lastBackup("konto-2"))
    }

    // --- Step 4: the hourly backup (A-9, A-10, A-13) ---

    private fun auto(cloud: CloudBackup) = blocking { cloud.backUpAutomatically() }

    /** Another device backs up over this one's backup: higher counter, next server version. */
    private fun anotherDeviceBacksUpOver(created: Instant, nutzlast: ByteArray = "fremd".toByteArray()) {
        val before = requireNotNull(server.data)
        val c = Datensicherung.verschluesseln(
            Sicherung(Sicherungskopf(onServer().kopf.zaehler + 1, created, "geraet-2", 8), nutzlast),
            local.getValue(account).bund.tresor,
            account,
        )
        server.data = GeholteSicherung(c, before.version + 1)
    }

    // KRITISCH: the hourly backup touches nothing unless it may: switched on, set up, unlocked and
    // backed up by hand once. A day later, so that the daily question about a deletion is due too.
    @Test
    fun theAutomaticBackupDoesNothingUnlessItMay() {
        val cases = listOf<Pair<String, (CloudBackup) -> Unit>>(
            "ausgeschaltet" to { _ -> },
            "eingeschaltet, nicht angemeldet" to { c -> blocking { c.setEnabled(true).join() } },
            "eingerichtet, noch nie von Hand gesichert" to { c -> ready(c) },
            "nicht freigeschaltet" to { c ->
                ready(c)
                blocking { c.backUp().join() }
                blocking { store.setUnlocked(false) }
            },
            "von Hand gesichert, dann ausgeschaltet" to { c ->
                ready(c)
                blocking { c.backUp().join() }
                blocking { c.setEnabled(false).join() }
            },
        )
        for ((case, prepare) in cases) {
            blocking { store.clear() }
            local.clear()
            remembered.clear()
            server.data = null
            server.backup = null
            val cloud = cloud()
            prepare(cloud)
            val servers = serversCreated
            val reads = payloadReads
            val before = server.data
            payload = "geändert $case".toByteArray()
            now = now.plus(Duration.ofDays(1))
            auto(cloud)
            assertEquals(case, servers, serversCreated)
            assertEquals(case, reads, payloadReads)
            assertEquals(case, before, server.data)
        }
    }

    // KRITISCH: unchanged data are not uploaded again (A-9); changed ones are.
    @Test
    fun theAutomaticBackupUploadsOnlyChangedData() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        val first = server.data
        now = now.plusSeconds(3600)
        auto(cloud)
        assertEquals(first, server.data)
        assertEquals(Instant.parse("2026-11-08T12:00:00Z"), (cloud.status.value.phase as CloudPhase.Ready).lastBackup)

        payload = "neue Daten".toByteArray()
        now = now.plusSeconds(3600)
        auto(cloud)
        assertTrue(onServer().nutzlast.contentEquals(payload))
        assertEquals(2L, onServer().kopf.zaehler)
        assertEquals(now, (cloud.status.value.phase as CloudPhase.Ready).lastBackup)
        val backedUp = events().filter { it.getString("ereignis") == "gesichert" }.map { it.getJSONObject("felder").getBoolean("automatisch") }
        assertEquals(listOf(false, true), backedUp)
    }

    // KRITISCH: another device's backup is never replaced without the person (E-B2b-6); the
    // automatic backup rests, says so once and does not ask the server again every hour.
    @Test
    fun anotherDevicesBackupMakesTheAutomaticBackupRest() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        val created = Instant.parse("2026-11-08T12:30:00Z")
        anotherDeviceBacksUpOver(created)
        val theirs = server.data
        payload = "neue Daten".toByteArray()
        auto(cloud)
        assertEquals(theirs, server.data)
        assertEquals(listOf("otherDevice $created"), notices.shown)
        assertTrue((cloud.status.value.phase as CloudPhase.Ready).paused)
        assertNull(cloud.status.value.error)

        val servers = serversCreated
        val reads = payloadReads
        auto(cloud)
        assertEquals(servers, serversCreated)
        assertEquals(reads, payloadReads)
        assertEquals(1, notices.shown.size)

        // By hand it asks; on yes it backs up from here again and the rest ends.
        val job = cloud.backUp()
        cloud.awaitPhase(CloudPhase.AskOverwrite::class.java)
        cloud.answerOverwrite(true)
        blocking { job.join() }
        val phase = cloud.status.value.phase as CloudPhase.Ready
        assertFalse(phase.paused)
        assertTrue(phase.automatic)
        assertEquals(DEVICE, onServer().kopf.geraetId)
        assertTrue(notices.shown.isEmpty())
    }

    // A-13: an outage only shows as status; the next hour tries again.
    @Test
    fun aFailedAutomaticBackupOnlyShowsAsStatus() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        payload = "neue Daten".toByteArray()
        server.sessionError = Serverfehler(ConnectException(Code.UNAVAILABLE), vomDienst = false)
        auto(cloud)
        assertTrue(cloud.status.value.error.orEmpty(), cloud.status.value.error.orEmpty().contains("nicht erreichbar"))
        assertEquals("AUTO_BACKUP", events().last().getJSONObject("felder").getString("schritt"))
        assertTrue(notices.shown.isEmpty())

        server.sessionError = null
        auto(cloud)
        assertNull(cloud.status.value.error)
        assertTrue(onServer().nutzlast.contentEquals(payload))
    }

    // A-13: after 3 days without a current backup a notice comes, once; unchanged data count as current.
    // KRITISCH: a session the server rejects stops the automatic backup; the person learns it at
    // once, and the notice after 3 days still comes, because it counts for the remembered account.
    @Test
    fun aRejectedSessionWarnsAtOnceAndTheNoticeAfterThreeDaysStillComes() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        val backedUp = now

        payload = "neue Daten".toByteArray()
        server.sessionError = AnmeldungAbgelehnt()
        auto(cloud)
        assertNull(blocking { store.lesen() })
        assertEquals(listOf("signInAgain"), notices.shown)

        now = now.plus(Duration.ofDays(3)).plusSeconds(3600)
        auto(cloud)
        assertEquals(listOf("signInAgain", "stale $backedUp"), notices.shown)
    }

    // Counter-check: signing in by hand and being rejected there needs no notification; the
    // person sees the error on the screen.
    @Test
    fun aRejectionWhileSigningInByHandShowsNoNotification() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        server.signInError = AnmeldungAbgelehnt()
        blocking { cloud.signIn(activity).join() }
        assertTrue(notices.shown.isEmpty())
        assertNotNull(cloud.status.value.error)
    }

    // --- Built without a server (7.34 OV1) ------------------------------------------------

    // KRITISCH: an app built without a server, installed over one with the cloud backup, stops
    // the hourly backup and reaches no server.
    @Test
    fun withoutAServerTheHourlyBackupStopsAndReachesNoServer() {
        val with = cloud()
        ready(with)
        blocking { with.backUp().join() }
        val data = server.data
        val stops = schedule.stops

        val without = cloud(configured = false)
        payload = "neue Daten".toByteArray()
        auto(without)
        assertEquals(data, server.data)
        assertEquals(stops + 1, schedule.stops)
        assertTrue(notices.shown.isEmpty())
    }

    // Counter-check: with a server the same step backs up.
    @Test
    fun withAServerTheHourlyBackupUploads() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        payload = "neue Daten".toByteArray()
        auto(cloud)
        assertTrue(onServer().nutzlast.contentEquals(payload))
    }

    @Test
    fun aServerNeedsBothValues() {
        assertTrue(CloudConfig.configured("https://server.example", "1-abc.apps.googleusercontent.com"))
        assertFalse(CloudConfig.configured("", ""))
        assertFalse(CloudConfig.configured("https://server.example", ""))
        assertFalse(CloudConfig.configured("", "1-abc.apps.googleusercontent.com"))
    }

    // --- Account not let in by the server (backend ID7) -------------------------------

    private val identifier = "49b0c816cea554249a707f70df22eeedaa1d502f5fca0c8122257cc1a0accc2c"

    // KRITISCH: whoever is not on the server's list sees the identifier to ask for access with.
    @Test
    fun anAccountNotLetInSeesItsIdentifierWhenSigningIn() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        server.signInError = KontoNichtFreigegeben(identifier)
        blocking { cloud.signIn(activity).join() }
        val error = cloud.status.value.error.orEmpty()
        assertTrue(error, error.contains("nicht freigegeben"))
        assertTrue(error, error.contains(identifier))
        assertEquals(CloudPhase.SignedOut, cloud.status.value.phase)
        assertTrue(notices.shown.isEmpty())
        assertEquals(FailureKind.NOT_ALLOWED, FailureKind.of(KontoNichtFreigegeben(identifier)))
        // By invitation (Anf. 7.28 PS16): the settings offer a mail with the identifier.
        assertEquals(Invitation(identifier), cloud.status.value.invitation)
        assertTrue(error, error.contains("nur auf Einladung"))
        cloud.dismissNotes()
        assertNull(cloud.status.value.invitation)
    }

    // Counter-check: another failure offers no invitation, and a later step clears an old one.
    @Test
    fun onlyAnAccountNotLetInIsOfferedAnInvitation() {
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        server.signInError = KontoNichtFreigegeben(identifier)
        blocking { cloud.signIn(activity).join() }
        assertEquals(Invitation(identifier), cloud.status.value.invitation)
        server.signInError = AnmeldungAbgelehnt()
        blocking { cloud.signIn(activity).join() }
        assertNull(cloud.status.value.invitation)
        assertFalse(cloud.status.value.error.orEmpty().contains("Einladung"))
    }

    // KRITISCH: an approval withdrawn later ends the session like a rejection: the hourly backup
    // stops and the person learns it at once.
    @Test
    fun aWithdrawnApprovalEndsTheSessionAndWarnsAtOnce() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        payload = "neue Daten".toByteArray()
        server.sessionError = KontoNichtFreigegeben(identifier)
        auto(cloud)
        assertNull(blocking { store.lesen() })
        assertEquals(listOf("signInAgain"), notices.shown)
    }

    // Counter-check: an answer without identifier says so and shows no empty one.
    @Test
    fun withoutIdentifierTheTextSaysOnlyThatTheAccountIsNotLetIn() {
        val text = CloudErrors.describe(KontoNichtFreigegeben(null)).orEmpty()
        assertTrue(text, text.contains("nicht freigegeben"))
        assertFalse(text, text.contains("Kennung"))
    }

    @Test
    fun theNoticeComesAfterThreeDaysWithoutACurrentBackup() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.backUp().join() }
        val backedUp = now

        // Unchanged for 4 days: the backup is current, no notice.
        now = now.plus(Duration.ofDays(4))
        auto(cloud)
        assertTrue(notices.shown.isEmpty())

        // Changed, but the server is out: just under 3 days no notice, after that one.
        payload = "neue Daten".toByteArray()
        server.sessionError = SicherungTageslimit()
        val unchangedUntil = now
        now = unchangedUntil.plus(Duration.ofDays(3))
        auto(cloud)
        assertTrue(notices.shown.isEmpty())
        now = unchangedUntil.plus(Duration.ofDays(3)).plusSeconds(3600)
        auto(cloud)
        assertEquals(listOf("stale $backedUp"), notices.shown)
        now = now.plusSeconds(3600)
        auto(cloud)
        assertEquals(1, notices.shown.size)
        assertEquals(1, events().count { it.getString("ereignis") == "veraltet" })

        // Backed up again: the notice goes.
        server.sessionError = null
        auto(cloud)
        assertTrue(notices.shown.isEmpty())
        assertFalse(blocking { store.staleNoticeShown() })
    }

    // KRITISCH: the hourly rhythm runs only after the first backup by hand; switching off and
    // deleting the account stop it.
    @Test
    fun theScheduleRunsOnlyWhileTheAutomaticBackupMay() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.load().join() }
        assertEquals(0, schedule.starts)

        blocking { cloud.backUp().join() }
        assertEquals(1, schedule.starts)
        blocking { cloud.load().join() } // app start
        assertEquals(2, schedule.starts)

        blocking { cloud.setEnabled(false).join() }
        assertEquals(1, schedule.stops)
        assertEquals(2, schedule.starts)

        blocking { cloud.setEnabled(true).join() }
        assertEquals(3, schedule.starts)
        blocking { cloud.deleteAccount(activity).join() }
        assertEquals(2, schedule.stops)
        assertEquals(CloudPhase.Off, cloud.status.value.phase)
        assertEquals(3, schedule.starts)
    }

    // ---- Sharing, first part (B3d-1): device log, own bundle, contacts ----

    /** The setup on a device that can use X-Wing ([canXwing]) or not. */
    private fun setupEntersTheLog(canXwing: Boolean) {
        xwing = if (canXwing) FakeXwing() else null
        val cloud = cloud()
        ready(cloud)
        assertEquals(listOf(DEVICE to GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET), server.deviceLog.kinds())
        val bundle = Personenbuendel.pruefen(
            requireNotNull(server.people.bundles[account]), account, local.getValue(account).bund.person.oeffentlich.identitaet,
        )
        assertEquals(canXwing, bundle.kannXwing)
        assertEquals(canXwing, server.xwingKeys.stored != null)
        assertEquals(canXwing, event("identitaet").single().getJSONObject("felder").getBoolean("kann_xwing"))
        assertEquals(0, (cloud.status.value.phase as CloudPhase.Ready).logMismatch)
    }

    // KRITISCH (E-B3-1, E-B3-2, B3-9): the setup enters this device into the signed device log and
    // publishes the bundle; the X-Wing key goes in only from a device that can use it.
    @Test
    fun theSetupEntersThisDeviceInTheDeviceLogAndPublishesTheBundle() = setupEntersTheLog(canXwing = false)

    @Test
    fun theSetupOnAnAndroid17DevicePublishesTheXwingKey() = setupEntersTheLog(canXwing = true)

    // KRITISCH: a device that is not unlocked writes nothing into the log and publishes no bundle
    // (its keys are not confirmed yet; the server would refuse it anyway).
    @Test
    fun aDeviceThatIsNotUnlockedWritesNoLogEntryAndNoBundle() {
        val bund = existingAccount()
        local[account] = LokalerStand(bund, null)
        val cloud = cloud()
        blocking { cloud.setEnabled(true).join() }
        val job = cloud.signIn(activity)
        cloud.awaitPhase(CloudPhase.AskKey::class.java)
        cloud.submitKey(null)
        blocking { job.join() }
        blocking { cloud.openSharing().join() }
        assertTrue(server.deviceLog.entries.isEmpty())
        assertTrue(server.people.bundles.isEmpty())
        assertTrue(event("identitaet").isEmpty())
    }

    // The setup is done even when the device log is not reachable; the error is logged, not shown.
    @Test
    fun anUnreachableDeviceLogLeavesTheSetupDone() {
        server.deviceLog.error = IOException("weg")
        val cloud = cloud()
        val ready = ready(cloud)
        assertTrue(ready.unlocked)
        assertNull(cloud.status.value.error)
        val failed = event("fehlgeschlagen").single().getJSONObject("felder")
        assertEquals("SHARING", failed.getString("schritt"))
        assertEquals("NETWORK", failed.getString("art"))
    }

    /** Signing out with the device log reachable or not. */
    private fun signOutLocksInTheLog(logReachable: Boolean) {
        val cloud = cloud()
        backedUp(cloud)
        if (!logReachable) server.deviceLog.error = IOException("weg")
        blocking { cloud.signOut().join() }
        assertEquals(listOf(DEVICE), server.locked)
        val expected = listOf(GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET) +
            if (logReachable) listOf(GeraeteLogArt.GERAETE_LOG_ART_GESPERRT) else emptyList()
        assertEquals(expected, server.deviceLog.kinds().map { it.second })
        assertEquals(logReachable, event("abgemeldet").single().getJSONObject("felder").getBoolean("im_log"))
    }

    // KRITISCH (E-B3-2): signing out writes "gesperrt" into the device log first, while this device
    // may still write there; without the log it is locked on the server all the same.
    @Test
    fun signingOutLocksThisDeviceInTheDeviceLogFirst() = signOutLocksInTheLog(logReachable = true)

    @Test
    fun withoutTheDeviceLogSigningOutStillLocksOnTheServer() = signOutLocksInTheLog(logReachable = false)

    // KRITISCH: the hourly backup brings the identity up to date about once a day (a device from
    // before B3 enters itself, an update to Android 17 brings X-Wing), within the day not again.
    @Test
    fun theHourlyBackupBringsTheIdentityUpToDateDaily() {
        val cloud = cloud()
        backedUpByHand(cloud)
        // As before B3: nothing in the log, no bundle, nothing checked.
        server.deviceLog.entries.clear()
        server.people.bundles.clear()
        logstand.stand = null
        for (hour in 1..22) {
            now = now.plusSeconds(3600)
            auto(cloud)
        }
        assertTrue("within the day", server.deviceLog.entries.isEmpty())
        now = now.plusSeconds(3600)
        xwing = FakeXwing()
        auto(cloud)
        assertEquals(listOf(DEVICE to GeraeteLogArt.GERAETE_LOG_ART_FREIGESCHALTET), server.deviceLog.kinds())
        assertTrue("X-Wing after the update", server.people.offersXwing(account))
        assertEquals(2, event("identitaet").size)
    }

    // KRITISCH (A-9): set up but never backed up by hand, the hourly run leaves the identity alone too.
    @Test
    fun theHourlyBackupLeavesTheIdentityAloneUnlessItMayRun() {
        val cloud = cloud()
        ready(cloud)
        val servers = serversCreated
        now = now.plus(Duration.ofDays(2))
        auto(cloud)
        assertEquals(servers, serversCreated)
        assertEquals(1, event("identitaet").size)
    }

    // KRITISCH (E-B3-2): a device the server lists but the signed log does not know (or the other
    // way round) shows under Cloud and as an event, until a check finds none.
    @Test
    fun aDifferenceBetweenServerListAndDeviceLogShowsUnderCloud() {
        val cloud = cloud()
        ready(cloud)
        server.serverUnlocked = setOf(DEVICE, "e2".repeat(16))
        blocking { cloud.openSharing().join() }
        assertEquals(1, (cloud.status.value.phase as CloudPhase.Ready).logMismatch)
        val mismatch = event("log_abweichung").single().getJSONObject("felder")
        assertEquals(1, mismatch.getInt("nur_server"))
        assertEquals(0, mismatch.getInt("nur_log"))

        server.serverUnlocked = setOf(DEVICE)
        blocking { cloud.openSharing().join() }
        assertEquals(0, (cloud.status.value.phase as CloudPhase.Ready).logMismatch)
    }

    /** Another person with keys and a published bundle. */
    private inner class Person(val account: String, xwing: Boolean = false) {
        val bund: Schluesselbund = Schluesselbund.erzeugen()

        init {
            publish(xwing)
        }

        fun publish(xwing: Boolean) = blocking {
            val key = if (xwing) FakeXwing().let { it.laden(it.erzeugen()).oeffentlich } else null
            Kontakte.eigenesVeroeffentlichen(bund.person, account, server.people, key)
        }

        val fingerprint: String get() = bund.person.oeffentlich.identitaet.text
        val code: String get() = Kontaktcode(account, bund.person.oeffentlich.identitaet).text
    }

    private fun contacts(cloud: CloudBackup) = blocking { cloud.contacts.first() }

    // KRITISCH (E-B3-3): a contact is kept, with its name, only if the bundle on the server matches
    // the scanned code; otherwise nothing is stored.
    @Test
    fun aContactIsKeptOnlyIfTheBundleMatchesTheCode() {
        val cloud = cloud()
        ready(cloud)
        val anna = Person("a1".repeat(16))
        blocking { cloud.addContact(anna.code, "  Anna ").join() }
        assertEquals(listOf(Contact(anna.account, "Anna", anna.fingerprint, xwing = false)), contacts(cloud))
        assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { "„Anna“ ist als Kontakt gespeichert" in it })

        // Someone else's key under Bernd's code: refused.
        val bernd = Person("b2".repeat(16))
        val impostor = Kontaktcode(bernd.account, Schluesselbund.erzeugen().person.oeffentlich.identitaet).text
        blocking { cloud.addContact(impostor, "Bernd").join() }
        val error = cloud.status.value.error.orEmpty()
        assertTrue(error, "passt nicht zum gescannten Code" in error)
        assertEquals(listOf("Anna"), contacts(cloud).map { it.name })
        assertEquals("BUNDLE_INVALID", event("fehlgeschlagen").last().getJSONObject("felder").getString("art"))
    }

    // Codes that are no contact code, or of a person without a bundle, are refused with the reason.
    @Test
    fun anInvalidCodeOrAPersonWithoutBundleStoresNothing() {
        val cloud = cloud()
        ready(cloud)
        blocking { cloud.addContact("hallo", "Anna").join() }
        assertTrue(cloud.status.value.error.orEmpty(), cloud.status.value.error.orEmpty().startsWith("Kein gültiger Kontaktcode"))
        val nobody = Kontaktcode("c3".repeat(16), Schluesselbund.erzeugen().person.oeffentlich.identitaet).text
        blocking { cloud.addContact(nobody, "Carla").join() }
        assertTrue(cloud.status.value.error.orEmpty(), "noch nicht eingerichtet" in cloud.status.value.error.orEmpty())
        assertTrue(contacts(cloud).isEmpty())
    }

    // KRITISCH: scanned again with another fingerprint (the person set up anew), the new scan counts,
    // with a warning; scanned again with the same one, only the name changes.
    @Test
    fun aRescanReplacesTheKeyOnlyWithAWarning() {
        val cloud = cloud()
        ready(cloud)
        val anna = Person("a1".repeat(16))
        blocking { cloud.addContact(anna.code, "Anna").join() }
        blocking { cloud.addContact(anna.code, "Anna B.").join() }
        assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { "schon gespeichert" in it })
        assertEquals(listOf("Anna B."), contacts(cloud).map { it.name })

        server.people.bundles.remove(anna.account)
        val anew = Person(anna.account)
        blocking { cloud.addContact(anew.code, "Anna").join() }
        assertTrue(cloud.status.value.notes.toString(), cloud.status.value.notes.any { it.startsWith("Achtung") })
        assertEquals(listOf(anew.fingerprint), contacts(cloud).map { it.fingerprint })
        assertEquals("REPLACED", event("kontakt_aufgenommen").last().getJSONObject("felder").getString("art"))
    }

    // A second tap while the contact is checked does nothing (one step at a time).
    @Test
    fun aSecondTapAddsTheContactOnce() {
        val cloud = cloud()
        ready(cloud)
        val anna = Person("a1".repeat(16))
        val fetched = server.people.fetched
        val first = cloud.addContact(anna.code, "Anna")
        val second = cloud.addContact(anna.code, "Anna")
        blocking { first.join(); second.join() }
        assertEquals(fetched + 1, server.people.fetched)
        assertEquals(1, event("kontakt_aufgenommen").size)
    }

    // Opening "Teilen" fetches the contacts' bundles anew: a contact that got X-Wing shows it.
    @Test
    fun openingSharingFetchesTheContactsAnew() {
        val cloud = cloud()
        ready(cloud)
        val anna = Person("a1".repeat(16))
        blocking { cloud.addContact(anna.code, "Anna").join() }
        anna.publish(xwing = true)
        blocking { cloud.openSharing().join() }
        assertEquals(listOf(true), contacts(cloud).map { it.xwing })
    }

    // Removing a contact changes only this phone.
    @Test
    fun removingAContactChangesOnlyThisPhone() {
        val cloud = cloud()
        ready(cloud)
        val anna = Person("a1".repeat(16))
        blocking { cloud.addContact(anna.code, "Anna").join() }
        val bundles = server.people.bundles.toMap()
        blocking { cloud.deleteContact(anna.account).join() }
        assertTrue(contacts(cloud).isEmpty())
        assertEquals(bundles, server.people.bundles.toMap())
        assertEquals(1, event("kontakt_geloescht").size)
    }
}
