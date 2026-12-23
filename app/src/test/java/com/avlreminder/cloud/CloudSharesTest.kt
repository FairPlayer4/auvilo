package com.avlreminder.cloud

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.core.at
import com.avlreminder.core.model.Arrival
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.Place
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.SessionSpec
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.WhenAway
import com.avlreminder.core.reminder
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.TransitionResult
import com.avlreminder.core.scenarios.Simulation
import com.avlreminder.core.usecases.ReminderEngine
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.data.AvlDatabase
import com.avlreminder.data.RoomReminderRepository
import com.avlreminder.data.ShareProblem
import com.avlreminder.data.ShareState
import com.avlreminder.protokoll.FreigabenGrenze
import com.avlreminder.protokoll.FreigabenServer
import com.avlreminder.protokoll.EntschluesselnFehlgeschlagen
import com.avlreminder.protokoll.attrappen.NetzWeg
import com.google.protobuf.InvalidProtocolBufferException
import com.avlreminder.protokoll.Kontaktcode
import com.avlreminder.protokoll.LokaleAblage
import com.avlreminder.protokoll.LokalerStand
import com.avlreminder.protokoll.PersonenServer
import com.avlreminder.protokoll.Schluesselbund
import com.avlreminder.protokoll.SicherungsAblage
import com.avlreminder.protokoll.attrappen.FreigabenImSpeicher
import com.avlreminder.verbindung.AnmeldungAbgelehnt
import com.avlreminder.verbindung.Sitzung
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Two phones share a reminder over one server (design.md 18): each with its own database, engine
 * and keys. Encryption, signatures and the merging are the real ones from `protokoll`.
 */
@RunWith(AndroidJUnit4::class)
class CloudSharesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** One store for both phones (the app has one per process); [Phone.use] puts the session of the phone in. */
    private val store = CloudStore(context)
    private val people = FakePeople()
    private val server = FreigabenImSpeicher()
    private val phones = mutableListOf<Phone>()

    private inner class Phone(val name: String, digit: String, var xwing: FakeXwing? = FakeXwing()) : CloudServer {
        val account = digit.repeat(32)
        private val session = Sitzung(account, "d$digit".repeat(16), "token-$name", 4_000_000_000)
        private val bund = Schluesselbund.erzeugen()
        val db = Room.inMemoryDatabaseBuilder(context, AvlDatabase::class.java).allowMainThreadQueries().build()
        val repo = RoomReminderRepository(db)
        val sim = Simulation(at(26, 6), repo)
        val contacts = ContactStore(db) { sim.clock.now }
        val own = MemoryOwnOperations()
        val events = CloudLog(tmp.newFolder("diag-$name"), header = { emptyMap() }, clock = { sim.clock.now })
        val logged = mutableListOf<String>()

        /** What was planned and shown. */
        val planned = mutableListOf<String>()
        val shown = mutableMapOf<Long, String>()
        val rejections = mutableListOf<CloudStep>()
        val line = Mutex()
        private val log = FakeDeviceLog()
        private val xwingKeys = FakeXwingKeys()
        private val logstand = MemoryLogstand()
        private val keys: (String) -> LokaleAblage = {
            object : LokaleAblage {
                override fun laden() = LokalerStand(bund, null)
                override fun speichern(stand: LokalerStand) = Unit
                override fun loeschen() = Unit
            }
        }
        val identity = CloudIdentity(store, keys, { logstand }, { xwing }, contacts, events, { logged += it }, { sim.clock.now })

        /** What the person does while the phones compare. */
        var meanwhile: (suspend () -> Unit)? = null

        val shares = CloudShares(
            store, { this }, identity, { own }, db.shares(),
            object : ShareEngine {
                override suspend fun <T> withEngine(block: suspend (ReminderEngine) -> T): T = block(sim.engine)
            },
            repo, events,
            object : ShareSchedule {
                override fun now() { planned += "now" }
                override fun periodic(on: Boolean) { planned += "periodic $on" }
                override fun at(at: Instant) { planned += "at $at" }
            },
            object : ShareNotices {
                override fun invitation(id: Long, name: String, title: String) { shown[id] = "$name: $title" }
                override fun invitationGone(id: Long) { shown -= id }
            },
            line, { step, _ -> rejections += step }, { logged += it }, { sim.clock.now },
        )

        init {
            phones += this
        }

        suspend fun use() {
            store.setEnabled(true)
            store.setUnlocked(true)
            store.speichern(session)
        }

        suspend fun publish() {
            use()
            identity.refresh(this, session)
        }

        suspend fun scan(other: Phone) {
            use()
            identity.addContact(this, session, Kontaktcode(other.account, other.bund.person.oeffentlich.identitaet).text, other.name)
        }

        suspend fun sync() {
            use()
            shares.sync()
        }

        suspend fun sharing(id: Long, with: Phone, withoutXwing: Boolean = false): ShareResult {
            use()
            return shares.share(id, with.account, withoutXwing)
        }

        /** Null if it worked, otherwise the reason. */
        suspend fun share(id: Long, with: Phone): String? = when (val r = sharing(id, with)) {
            ShareResult.Shared -> null
            is ShareResult.Failed -> r.reason
            ShareResult.AskWithoutXwing -> "asks"
        }

        suspend fun accept(id: Long): String? {
            use()
            return shares.accept(id)
        }

        /** What the app does not offer (B4): another member in [share]. */
        suspend fun letIn(other: Phone, share: String) {
            use()
            identity.sharing(this, session, own)!!.aufnehmen(share, identity.contactBundle(this, session, other.account)!!)
        }

        suspend fun view() = shares.view.first()

        /** With whom the reminder is shared, and whether it is still compared. */
        suspend fun sharedWith(id: Long) = view().byReminder[id]?.let { it.name to it.active }
        suspend fun row() = db.shares().of(account).single()
        suspend fun reminder() = repo.reminders().single()
        suspend fun done(id: Long, minimum: Boolean = false): Occurrence {
            val o = sim.open(id)
            val result = sim.engine.act(o.id, Action.Complete(minimum))
            check(result is TransitionResult.Ok) { "$result" }
            return o
        }

        fun eventIds() = events.lines().drop(1).map { JSONObject(it).getString("ereignis") }

        // The server as this phone sees it; the backup is not used here.
        override suspend fun session() = session
        override suspend fun <T> withSession(block: suspend (Sitzung) -> T): T = block(session)
        override fun deviceLog() = log
        override fun people(): PersonenServer = people
        override fun xwingKeys() = xwingKeys
        override fun shares() = server.fuer(account).let { s ->
            object : FreigabenServer by s {
                override suspend fun umschlaegeHolen(freigabeId: String) = s.umschlaegeHolen(freigabeId).also { meanwhile?.let { m -> meanwhile = null; m() } }
            }
        }
        override suspend fun unlockedDevices(token: String) = setOf(session.geraetId)
        override suspend fun signIn(idToken: suspend (nonce: String) -> String) = error("unused")
        override suspend fun renew() = session
        override fun keyBackups() = error("unused")
        override fun unlocking() = error("unused")
        override fun dataBackups(token: String): SicherungsAblage = error("unused")
        override fun diagnosis(token: String) = error("unused")
        override fun deletion(token: String) = error("unused")
        override fun deletionNews(): DeletionNews? = null
        override suspend fun lock(token: String, device: String) = Unit
    }

    private val kevin by lazy { Phone("Kevin", "a") }
    private val anna by lazy { Phone("Anna", "b") }

    @After
    fun close() = phones.forEach { it.db.close() }

    private fun time(at: Instant) = phones.forEach { it.sim.clock.now = at }

    private suspend fun meet(a: Phone = kevin, b: Phone = anna) {
        a.publish()
        b.publish()
        a.scan(b)
        b.scan(a)
    }

    private val bathroom = reminder(Schedule.Daily(LocalTime.of(18, 0))).copy(title = "Bad putzen", why = "Besuch kommt")

    /** Kevin shares [r] with Anna and she accepts; the ids of the reminder on both phones. */
    private suspend fun shared(r: Reminder = bathroom): Pair<Long, Long> {
        meet()
        val id = kevin.sim.create(r)
        assertNull(kevin.share(id, anna))
        anna.sync()
        assertNull(anna.accept(anna.view().invitations.single().id))
        return id to anna.reminder().id
    }

    // --- Invitation ---------------------------------------------------------------------------

    // KRITISCH: only accepting creates the reminder, with the own defaults: what is private to one
    // person (strictness, proof, goal …) never reaches the other phone.
    @Test
    fun anInvitationBecomesAReminderWithTheOwnDefaultsOnlyWhenAccepted() = runBlocking {
        meet()
        val id = kevin.sim.create(
            bathroom.copy(
                strictness = Strictness.STRICT, proof = ProofSpec.PHOTO, goal = "ganz", minimum = "nur Waschbecken",
                checklist = listOf(ChecklistItem(title = "Spiegel"), ChecklistItem(title = "Boden")),
            ),
        )
        assertNull(kevin.share(id, anna))
        anna.sync()
        assertTrue(anna.repo.reminders().isEmpty())
        val invitation = anna.view().invitations.single()
        assertEquals("Kevin" to "Bad putzen", invitation.name to invitation.title)
        assertEquals("Kevin: Bad putzen", anna.shown[invitation.id])

        assertNull(anna.accept(invitation.id))
        val r = anna.reminder()
        assertEquals(listOf("Bad putzen", "Besuch kommt"), listOf(r.title, r.why))
        assertEquals(bathroom.schedule, r.schedule)
        assertEquals(listOf("Spiegel", "Boden"), r.checklist.map { it.title })
        assertEquals(kevin.reminder().checklist.map { it.sharedId }, r.checklist.map { it.sharedId })
        assertEquals(Strictness.NORMAL, r.strictness)
        assertEquals(listOf(null, null), listOf(r.goal, r.minimum))
        assertFalse(r.proof.needsEvidence)
        assertTrue(anna.shown.isEmpty())
        assertTrue(anna.view().invitations.isEmpty())
        assertEquals("Kevin" to true, anna.sharedWith(r.id))
        assertEquals("Anna" to true, kevin.sharedWith(id))
        // It rings here on its own.
        assertEquals(at(26, 18), anna.sim.open(r.id).dueAt)
    }

    @Test
    fun aDeclinedInvitationDoesNotComeBack() = runBlocking {
        meet()
        assertNull(kevin.share(kevin.sim.create(bathroom), anna))
        anna.sync()
        anna.shares.decline(anna.view().invitations.single().id)
        anna.sync()
        assertTrue(anna.view().invitations.isEmpty() && anna.shown.isEmpty() && anna.repo.reminders().isEmpty())
        assertEquals(ShareState.DECLINED, anna.row().state)
        assertNull("the title is forgotten", anna.row().title)
        assertNotNull(anna.accept(anna.row().id))
    }

    // KRITISCH: only someone whose code was scanned can put something on this phone's screen.
    @Test
    fun aStrangerCannotInvite() = runBlocking {
        val stranger = Phone("Fremd", "c")
        meet()
        stranger.publish()
        stranger.scan(kevin)
        assertNull(stranger.share(stranger.sim.create(bathroom), kevin))
        server.aufrufe.clear()
        kevin.sync()
        assertTrue(kevin.view().invitations.isEmpty() && kevin.shown.isEmpty())
        assertEquals(listOf("auflisten"), server.aufrufe.map { it.second })
    }

    // A one-off that is over: says so, and the invitation stays to be declined.
    @Test
    fun anInvitationToSomethingPastSaysSo() = runBlocking {
        meet()
        assertNull(kevin.share(kevin.sim.create(reminder(Schedule.Once(LocalDateTime.of(2026, 10, 26, 18, 0)))), anna))
        anna.sync()
        time(at(28, 9))
        assertTrue(anna.accept(anna.view().invitations.single().id)!!.contains("Vergangenheit"))
        assertEquals(1, anna.view().invitations.size)
        assertTrue(anna.repo.reminders().isEmpty())
    }

    @Test
    fun withAnOlderPhoneItIsClassicAndBothSeeIt() = runBlocking {
        val old = Phone("Alt", "c", xwing = null)
        meet(kevin, old)
        val id = kevin.sim.create(bathroom)
        assertNull(kevin.share(id, old))
        old.sync()
        assertNull(old.accept(old.view().invitations.single().id))
        assertTrue(kevin.view().byReminder.getValue(id).classic)
        assertTrue(old.view().byReminder.values.single().classic)
        // Both with Android 17: protected.
        meet()
        val second = kevin.sim.create(bathroom.copy(title = "Küche"))
        assertNull(kevin.share(second, anna))
        assertFalse(kevin.view().byReminder.getValue(second).classic)
    }

    // KRITISCH (backend E-B3e-7): Anna has an older phone now. Nothing is shared, and the known key
    // stays, until Kevin agreed on the screen.
    @Test
    fun aContactThatLostXwingIsAskedAbout() = runBlocking {
        val (first, _) = shared()
        anna.xwing = null
        anna.publish()
        val second = kevin.sim.create(bathroom.copy(title = "Küche"))
        assertEquals(ShareResult.AskWithoutXwing, kevin.sharing(second, anna))
        assertEquals(1, server.freigaben.size)
        assertEquals(listOf(true), kevin.identity.contacts().first().map { it.xwing })
        assertFalse(kevin.view().byReminder.getValue(first).renewable)

        assertEquals(ShareResult.Shared, kevin.sharing(second, anna, withoutXwing = true))
        assertTrue(kevin.view().byReminder.getValue(second).classic)
        // The one from before she cannot open any more: here it says so, and can be shared anew.
        assertTrue(kevin.view().byReminder.getValue(first).renewable)
        assertFalse(kevin.view().byReminder.getValue(second).renewable)
        assertNull(kevin.share(first, anna))
        assertEquals(listOf(true, false), kevin.view().byReminder.getValue(first).let { listOf(it.classic, it.renewable) })
        anna.sync()
        assertEquals(setOf("Bad putzen", "Küche"), anna.view().invitations.map { it.title }.toSet())
    }

    // The same from the other side: the phone that cannot open it says so, and the rest goes on.
    @Test
    fun aPhoneWithoutXwingSaysThatItCannotOpenTheShare() = runBlocking {
        val (_, annas) = shared()
        kevin.sim.engine.save(kevin.reminder().copy(title = "Neu"))
        kevin.sync()
        val xwing = anna.xwing
        anna.xwing = null
        anna.sync()
        assertEquals(ShareProblem.XWING, anna.view().byReminder.getValue(annas).problem)
        assertTrue(anna.view().byReminder.getValue(annas).renewable)
        assertEquals(0, anna.eventIds().count { it == "freigabe_gestoert" })
        assertNotNull(anna.sim.open(annas))
        // The newer phone is back: it goes on by itself.
        anna.xwing = xwing
        anna.sync()
        assertNull(anna.view().byReminder.getValue(annas).problem)
        assertEquals("Neu", anna.reminder().title)
    }

    // --- Doing it for both ----------------------------------------------------------------------

    // KRITISCH: done by one, it no longer rings for the other, and the next one is planned.
    @Test
    fun whatOnePersonDoesIsDoneForBoth() = runBlocking {
        val (id, annas) = shared()
        time(at(26, 18, 5))
        val ringing = checkNotNull(anna.sim.engine.onAlarm(anna.sim.open(annas).id)).occurrence
        kevin.done(id)
        kevin.sync()
        anna.sync()
        val closed = anna.repo.occurrence(ringing.id)!!
        assertEquals(Resolution.BY_OTHER, closed.resolution)
        assertFalse("the alarm goes silent", ringing.id in anna.sim.showing)
        assertEquals(at(27, 18), anna.sim.open(annas).dueAt)
        // It counts only for who did it, and does not come back to them as done by the other.
        kevin.sync()
        assertEquals(Resolution.GOAL, kevin.repo.lastResolved(id)!!.resolution)
    }

    @Test
    fun takenBackItIsOpenAgainForBoth() = runBlocking {
        val (id, annas) = shared()
        time(at(26, 18, 5))
        val o = kevin.done(id)
        kevin.sync()
        anna.sync()
        assertTrue(kevin.sim.engine.reopen(o.id) is TransitionResult.Ok)
        kevin.sync()
        anna.sync()
        assertEquals(at(26, 18), anna.sim.open(annas).dueAt)
        assertEquals(at(26, 18), kevin.sim.open(id).dueAt)
    }

    // KRITISCH (backend b3e-entwurf.md, "Was heute schiefgeht"): Anna moves the time, Kevin has not
    // seen it yet and does it at the old one. It is the same termin: it does not ring for Anna.
    @Test
    fun doneAtTheOldTimeItIsAlsoDoneAtTheNewOne() = runBlocking {
        val (id, annas) = shared()
        time(at(26, 17))
        anna.sim.engine.save(anna.reminder().copy(schedule = Schedule.Daily(LocalTime.of(20, 0))))
        anna.sync()
        time(at(26, 18, 5))
        kevin.done(id)
        kevin.sync()
        anna.sync()
        assertEquals(at(27, 20), anna.sim.open(annas).dueAt)
        assertEquals(at(27, 20), kevin.sim.open(id).dueAt)
    }

    // KRITISCH: done once and set anew, it rings again for both; the round goes with the schedule.
    @Test
    fun aOneOffSetAnewIsOpenForBothAgain() = runBlocking {
        fun once(day: Int) = Schedule.Once(LocalDateTime.of(2026, 10, day, 18, 0))
        val (id, annas) = shared(bathroom.copy(schedule = once(26)))
        time(at(26, 18, 5))
        kevin.done(id)
        kevin.sync()
        anna.sync()
        assertNull(anna.repo.openOccurrence(annas))
        assertTrue(kevin.sim.engine.save(kevin.reminder().copy(schedule = once(28), active = true)) is SaveResult.Saved)
        kevin.sync()
        anna.sync()
        assertEquals(at(28, 18), anna.sim.open(annas).dueAt)
        assertEquals(kevin.sim.open(id).termin, anna.sim.open(annas).termin)
        anna.done(annas)
        anna.sync()
        kevin.sync()
        assertNull(kevin.repo.openOccurrence(id))
    }

    // KRITISCH: the ticks belong to who made them; taking back the own one leaves the other's.
    @Test
    fun bothTickAndOneTakesItBack() = runBlocking {
        val (id, annas) = shared(bathroom.copy(checklist = listOf(ChecklistItem(title = "Spiegel"), ChecklistItem(title = "Boden"))))
        time(at(26, 18, 5))
        suspend fun Phone.tick(reminder: Long, item: Int) =
            assertTrue(sim.engine.act(sim.open(reminder).id, Action.CheckItem(reminder().checklist[item].id)) is TransitionResult.Ok)
        kevin.tick(id, 0)
        kevin.sync()
        anna.sync()
        assertEquals(listOf(true), anna.repo.itemsDone(anna.sim.open(annas).id).map { it.byOther })
        anna.tick(annas, 1)
        anna.sync()
        kevin.sync()
        // Complete: Kevin's list closes too, and both points show who did them.
        val done = kevin.repo.lastResolved(id)!!
        assertEquals(kevin.reminder().checklist.map { it.id to (it.title == "Boden") }, kevin.repo.itemsDone(done.id).map { it.itemId to it.byOther }.sortedBy { it.first })
    }

    // KRITISCH: "Rückgängig" while the phones still compare: what went out already is taken back.
    @Test
    fun takenBackWhileItIsSentItIsOpenAgainForBoth() = runBlocking {
        val (id, annas) = shared()
        time(at(26, 18, 5))
        val o = kevin.done(id)
        server.danach = { _, method -> if (method == "anhaengen") kevin.meanwhile = { assertTrue(kevin.sim.engine.reopen(o.id) is TransitionResult.Ok) }; null }
        kevin.sync()
        server.danach = { _, _ -> null }
        assertEquals("taken back during the comparison", at(26, 18), kevin.sim.open(id).dueAt)
        kevin.sync()
        anna.sync()
        assertEquals(at(26, 18), kevin.sim.open(id).dueAt)
        assertEquals(at(26, 18), anna.sim.open(annas).dueAt)
    }

    // Sent, then the network broke: the older title must not overwrite the other person's newer one.
    @Test
    fun whatWasSentBeforeABreakIsNotSentAgain() = runBlocking {
        shared()
        kevin.sim.engine.save(kevin.reminder().copy(title = "Von Kevin"))
        lostAnswer { kevin.sync() }
        anna.sync()
        assertEquals("Von Kevin", anna.reminder().title)
        anna.sim.engine.save(anna.reminder().copy(title = "Von Anna"))
        anna.sync()
        repeat(2) { listOf(kevin, anna).forEach { it.sync() } }
        assertEquals(listOf("Von Anna", "Von Anna"), listOf(kevin, anna).map { it.reminder().title })
    }

    /** The operations arrive, their answers do not. */
    private suspend fun lostAnswer(block: suspend () -> Unit) {
        server.danach = { _, method -> NetzWeg().takeIf { method == "anhaengen" } }
        block()
        server.danach = { _, _ -> null }
    }

    // KRITISCH (backend E-B3e-4): "Erledigt" arrived, only the answer did not. Taken back before the
    // next comparison, Anna must learn it; otherwise it would never ring for anybody again.
    @Test
    fun takenBackAfterALostAnswerTheOtherPersonLearnsIt() = runBlocking {
        val (id, annas) = shared()
        time(at(26, 18, 5))
        val o = kevin.done(id)
        lostAnswer { kevin.sync() }
        anna.sync()
        assertEquals(at(27, 18), anna.sim.open(annas).dueAt)
        assertTrue(kevin.sim.engine.reopen(o.id) is TransitionResult.Ok)
        kevin.sync()
        anna.sync()
        assertEquals(at(26, 18), anna.sim.open(annas).dueAt)
        assertEquals(at(26, 18), kevin.sim.open(id).dueAt)
    }

    // More than one operation, broken after the first: only the rest goes out, and nothing twice.
    @Test
    fun brokenBetweenTwoOperationsOnlyTheRestIsSent() = runBlocking {
        shared()
        val before = server.freigaben.values.single().log.size
        val points = (1..20).map { ChecklistItem(title = "ß".repeat(200) + it) }
        kevin.sim.engine.save(kevin.reminder().copy(why = "ä".repeat(2000), checklist = points))
        lostAnswer { kevin.sync() }
        assertEquals(before + 1, server.freigaben.values.single().log.size)
        server.aufrufe.clear()
        kevin.sync()
        anna.sync()
        assertEquals("ä".repeat(2000), anna.reminder().why)
        assertEquals(20, anna.reminder().checklist.size)
        val whole = server.aufrufe.count { it.second == "anhaengen" }
        assertTrue("$whole", whole in 1..2)
        server.aufrufe.clear()
        repeat(2) { listOf(kevin, anna).forEach { it.sync() } }
        assertEquals("nothing goes back and forth", 0, server.aufrufe.count { it.second == "anhaengen" })
    }

    // KRITISCH (backend E-B3e-4): Kevin restores a backup from before he did it. His phone does not
    // know the completion any more; it must not report it to Anna as taken back.
    @Test
    fun afterAnOlderBackupNothingIsReportedAsTakenBack() = runBlocking {
        val (id, annas) = shared()
        kevin.sync()
        val backup = kevin.row()
        // In advance: changing the title of one whose time has passed would move it to tomorrow.
        time(at(26, 17))
        val o = kevin.done(id)
        kevin.sim.engine.save(kevin.reminder().copy(title = "Neu"))
        kevin.sync()
        anna.sync()
        // The database as it was: the termin open, the old title, and the mark `MarkRestored` sets.
        assertTrue(kevin.sim.engine.reopen(o.id) is TransitionResult.Ok)
        kevin.sim.engine.save(kevin.reminder().copy(title = "Bad putzen"))
        kevin.db.shares().update(backup.copy(fromBackup = true))
        kevin.sync()
        anna.sync()
        assertEquals("Anna keeps it closed", at(27, 18), anna.sim.open(annas).dueAt)
        assertEquals(listOf("Neu", "Neu"), listOf(kevin, anna).map { it.reminder().title })
        assertFalse(kevin.row().fromBackup)

        // From here on the log counts again: done and taken back after a lost answer.
        val again = kevin.done(id)
        lostAnswer { kevin.sync() }
        assertTrue(kevin.sim.engine.reopen(again.id) is TransitionResult.Ok)
        kevin.sync()
        anna.sync()
        assertEquals(at(26, 18), anna.sim.open(annas).dueAt)
    }

    // The mark ends with the first look at the log, also if nothing can be sent then.
    @Test
    fun theMarkOfABackupEndsAlthoughSendingFails() = runBlocking {
        shared()
        kevin.sim.engine.save(kevin.reminder().copy(title = "Neu"))
        kevin.db.shares().update(kevin.row().copy(fromBackup = true))
        server.fail(IOException("kein Netz"), "anhaengen")
        kevin.sync()
        server.fail(null)
        assertFalse(kevin.row().fromBackup)
        kevin.sync()
        anna.sync()
        assertEquals("Neu", anna.reminder().title)
    }

    // KRITISCH (F3): when Kevin did it before sharing is not in the log, and Anna's phone does not ring for it.
    @Test
    fun whatWasDoneBeforeSharingStaysPrivate() = runBlocking {
        meet()
        val id = kevin.sim.create(bathroom)
        time(at(26, 12))
        kevin.done(id)
        assertNull(kevin.share(id, anna))
        anna.sync()
        assertNull(anna.accept(anna.view().invitations.single().id))
        val annas = anna.reminder().id
        assertEquals(at(27, 18), anna.sim.open(annas).dueAt)
        assertTrue(anna.repo.recentResolved(annas, 9).isEmpty())
        kevin.shares.changed()
        assertTrue(ShareCodec.read(kevin.row().base!!)!!.done.isNotEmpty())
        time(at(27, 18, 5))
        kevin.done(id)
        kevin.sync()
        anna.sync()
        assertEquals(at(28, 18), anna.sim.open(annas).dueAt)
    }

    @Test
    fun changesOfTextsPointsAndScheduleArriveInBothDirections() = runBlocking {
        val (id, annas) = shared(bathroom.copy(checklist = listOf(ChecklistItem(title = "Spiegel"), ChecklistItem(title = "Boden"))))
        val a = anna.reminder()
        anna.sim.engine.save(a.copy(title = "Bad", why = null, checklist = a.checklist.drop(1) + ChecklistItem(title = "Müll")))
        anna.sync()
        kevin.sync()
        val k = kevin.reminder()
        assertEquals(listOf("Bad", null), listOf(k.title, k.why))
        assertEquals(listOf("Boden", "Müll"), k.checklist.map { it.title })

        kevin.sim.engine.save(k.copy(schedule = Schedule.Daily(LocalTime.of(20, 0))))
        assertTrue(kevin.sim.engine.act(kevin.sim.open(id).id, Action.CheckItem(k.checklist.first().id)) is TransitionResult.Ok)
        kevin.sync()
        anna.sync()
        assertEquals(at(26, 20), anna.sim.open(annas).dueAt)
        assertEquals(listOf(anna.reminder().checklist.first().id), anna.repo.itemsDone(anna.sim.open(annas).id).map { it.itemId })
        assertEquals("nothing goes back and forth", kevin.reminder().checklist.map { it.sharedId }, anna.reminder().checklist.map { it.sharedId })
    }

    // KRITISCH: what was done without network is not lost: it goes out with the next comparison,
    // in order and once.
    @Test
    fun withoutNetworkTheChangeGoesOutLater() = runBlocking {
        val (id, annas) = shared()
        time(at(26, 18, 5))
        kevin.done(id)
        server.fail(IOException("kein Netz"))
        kevin.sync()
        kevin.planned.clear()
        kevin.shares.changed()
        assertTrue("now" in kevin.planned)
        server.fail(null)
        server.aufrufe.clear()
        kevin.sync()
        assertEquals(1, server.aufrufe.count { it.second == "anhaengen" })
        anna.sync()
        assertEquals(at(27, 18), anna.sim.open(annas).dueAt)
        kevin.planned.clear()
        kevin.shares.changed()
        assertFalse("everything is sent", "now" in kevin.planned)
    }

    // KRITISCH: the server refuses to take it (the limit of a day): the app looks for something to
    // send after every command of the engine, so a failed comparison must not be one itself.
    // Otherwise one would start the next, without a pause, until the battery is empty.
    @Test
    fun aRefusedChangeDoesNotStartOneComparisonAfterTheOther() = runBlocking {
        val (id, annas) = shared(bathroom.copy(checklist = listOf(ChecklistItem(title = "Spiegel"))))
        time(at(26, 18, 5))
        kevin.done(id)
        server.fail(FreigabenGrenze(), "anhaengen")
        val before = kevin.sim.commands
        kevin.sync()
        assertEquals(before, kevin.sim.commands)
        server.fail(null)
        kevin.sync()
        anna.sync()
        assertEquals(at(27, 18), anna.sim.open(annas).dueAt)
    }

    // KRITISCH: a change made while the phones compare is neither lost nor undone.
    @Test
    fun aChangeDuringTheComparisonIsKept() = runBlocking {
        val (_, annas) = shared()
        kevin.sim.engine.save(kevin.reminder().copy(title = "Von Kevin"))
        kevin.sync()
        anna.meanwhile = { anna.sim.engine.save(anna.reminder().copy(why = "Von Anna")) }
        anna.sync()
        kevin.sync()
        for (p in listOf(kevin, anna)) assertEquals(p.name, listOf("Von Kevin", "Von Anna"), p.reminder().let { listOf(it.title, it.why) })
        assertNotNull(anna.sim.open(annas))
    }

    // During a session nothing closes from outside; afterwards the rest follows, although the
    // server has nothing new.
    @Test
    fun duringASessionItWaitsAndFollowsLater() = runBlocking {
        val (id, annas) = shared()
        anna.sim.engine.save(anna.reminder().copy(session = SessionSpec()))
        anna.sync()
        time(at(26, 18, 5))
        val o = checkNotNull(anna.sim.engine.onAlarm(anna.sim.open(annas).id)).occurrence
        assertTrue(anna.sim.engine.start(o.id) is TransitionResult.Ok)
        // Today, and tomorrow in advance.
        kevin.done(id)
        kevin.done(id)
        kevin.sync()
        anna.sync()
        assertTrue(anna.repo.occurrence(o.id)!!.isRunning)
        assertTrue(anna.row().incomplete)
        // KRITISCH: waiting for the session must not start one comparison after the other.
        anna.planned.clear()
        anna.shares.changed()
        assertFalse("now" in anna.planned)

        assertTrue(anna.sim.engine.act(o.id, Action.Abort) is TransitionResult.Ok)
        anna.sync()
        assertEquals(at(28, 18), anna.sim.open(annas).dueAt)
        assertFalse(anna.row().incomplete)
    }

    // KRITISCH: the proof screen was open when the other person finished it. Left without a proof the
    // same termin goes on; the next comparison must close it, although the server has nothing new.
    @Test
    fun afterAnAbandonedProofWhatTheOtherPersonDidStillArrives() = runBlocking {
        val (id, annas) = shared()
        anna.sim.engine.save(anna.reminder().copy(proof = ProofSpec.PHOTO))
        anna.sync()
        time(at(26, 18, 5))
        val o = checkNotNull(anna.sim.engine.onAlarm(anna.sim.open(annas).id)).occurrence
        assertTrue(anna.sim.engine.act(o.id, Action.StartProof(at(26, 18, 15))) is TransitionResult.Ok)
        kevin.done(id)
        kevin.sync()
        anna.sync()
        assertTrue("nothing closes the open proof", anna.repo.occurrence(o.id)!!.isOpen)

        assertTrue(anna.sim.engine.act(o.id, Action.AbortProof(at(26, 18, 10))) is TransitionResult.Ok)
        time(at(26, 18, 11))
        anna.sync()
        assertEquals(Resolution.BY_OTHER, anna.repo.occurrence(o.id)!!.resolution)
        assertEquals(at(27, 18), anna.sim.open(annas).dueAt)
    }

    // --- When, and what it costs ------------------------------------------------------------------

    @Test
    fun withNothingNewItIsOneRequest() = runBlocking {
        shared()
        kevin.sync()
        anna.sync()
        server.aufrufe.clear()
        kevin.sync()
        anna.sync()
        assertEquals(listOf("auflisten", "auflisten"), server.aufrufe.map { it.second })
    }

    // When it last worked is kept (for the hints of B3e-3), but not written every quarter of an
    // hour: each write would make the next automatic backup a new one.
    @Test
    fun theLastComparisonIsKnownToTheHour() = runBlocking {
        shared()
        kevin.sync()
        val first = kevin.row().syncedAt!!
        time(first.plusSeconds(59 * 60))
        kevin.sync()
        assertEquals(first, kevin.row().syncedAt)
        time(first.plusSeconds(60 * 60))
        kevin.sync()
        assertEquals(first.plusSeconds(60 * 60), kevin.row().syncedAt)
    }

    // Backend E-B3e-8: why it does not work is known at the reminder, until it works again.
    @Test
    fun theReasonOfAFailedComparisonIsKnownUntilItWorks() = runBlocking {
        val (id, _) = shared()
        kevin.sync()
        assertNull(kevin.view().byReminder.getValue(id).reason)
        server.fail(IOException("kein Netz"))
        kevin.sync()
        val shown = kevin.view().byReminder.getValue(id)
        assertEquals("Kein Netz oder Server nicht erreichbar.", shown.reason)
        assertEquals(kevin.row().syncedAt, shown.syncedAt)
        server.fail(null)
        kevin.sync()
        assertNull(kevin.view().byReminder.getValue(id).reason)
    }

    // KRITISCH (backend E-B3e-8): whatever goes wrong with one share, the others are compared.
    @Test
    fun aFailingShareDoesNotKeepTheOthersFromBeingCompared() = runBlocking {
        val (first, _) = shared()
        val second = kevin.sim.create(bathroom.copy(title = "Küche"))
        assertNull(kevin.share(second, anna))
        for (error in listOf(EntschluesselnFehlgeschlagen("kaputt"), InvalidProtocolBufferException("kaputt"), IllegalStateException(), FreigabenGrenze())) {
            for (id in listOf(first, second)) kevin.sim.engine.save(kevin.repo.reminder(id)!!.let { it.copy(why = "$error $id") })
            var calls = 0
            server.vorher = { _, method -> error.takeIf { method == "anhaengen" && calls++ == 0 } }
            kevin.sync()
            server.fail(null)
            val reasons = listOf(first, second).map { kevin.view().byReminder.getValue(it).reason }
            assertNotNull("$error", reasons[0])
            assertNull("$error", reasons[1])
            assertEquals("$error: the second one is sent", 2, calls)
            kevin.sync()
            assertNull(kevin.view().byReminder.getValue(first).reason)
        }
    }

    // KRITISCH: whoever shares nothing sends nothing; nor does anyone switched off or signed out.
    @Test
    fun withoutContactsOrSwitchedOffNothingTouchesTheNetwork() = runBlocking {
        kevin.sync()
        assertTrue(server.aufrufe.isEmpty())
        val (id, _) = shared()
        server.aufrufe.clear()
        store.setEnabled(false)
        kevin.shares.sync()
        assertTrue(kevin.shares.share(id, anna.account) is ShareResult.Failed)
        store.setEnabled(true)
        store.setUnlocked(false)
        kevin.shares.sync()
        store.clear()
        kevin.shares.sync()
        assertTrue(server.aufrufe.isEmpty())
    }

    @Test
    fun itIsComparedRegularlyAndShortlyBeforeTheNextTermin() = runBlocking {
        shared()
        kevin.planned.clear()
        kevin.shares.changed()
        assertEquals(listOf("periodic true", "at ${at(26, 17, 50)}"), kevin.planned)
        kevin.sim.engine.delete(kevin.reminder().id)
        kevin.shares.changed()
        assertEquals("periodic false", kevin.planned.last())
    }

    // KRITISCH: a comparison never runs beside a step of the cloud backup (a sign-out must not be
    // undone by a renewed session); it waits for it.
    @Test
    fun itWaitsForARunningStep() = runBlocking {
        shared()
        kevin.use()
        server.aufrufe.clear()
        kevin.line.lock()
        val job = async { kevin.shares.sync() }
        delay(300)
        assertTrue(server.aufrufe.isEmpty())
        // Signed out meanwhile: nothing is sent any more.
        store.clear()
        kevin.line.unlock()
        job.await()
        assertTrue(server.aufrufe.isEmpty())
        assertNull(store.lesen())
    }

    // --- The end, and what can go wrong -----------------------------------------------------------

    // KRITISCH: a reminder with a place never leaves the phone.
    @Test
    fun aReminderWithAPlaceIsNotShared() = runBlocking {
        meet()
        val place = kevin.sim.place(Place(name = "Zuhause", lat = 50.0, lon = 8.0, radiusMeters = 150))
        val id = kevin.sim.create(bathroom.copy(arrival = Arrival(place, WhenAway.DROP)))
        server.aufrufe.clear()
        assertTrue(kevin.share(id, anna)!!.contains("Ort"))
        assertTrue(server.aufrufe.isEmpty() && server.freigaben.isEmpty())
    }

    @Test
    fun aSharedReminderIsNotSharedTwice() = runBlocking {
        val (id, _) = shared()
        assertEquals("Dieser Reminder ist schon geteilt.", kevin.share(id, anna))
        assertEquals(1, server.freigaben.size)
    }

    // Deleted here it stays with the other person and does not come back as an invitation.
    @Test
    fun deletedHereItStaysWithTheOtherPerson() = runBlocking {
        val (id, annas) = shared()
        anna.sim.engine.delete(annas)
        anna.shares.changed()
        anna.sync()
        assertEquals(ShareState.ENDED, anna.row().state)
        assertTrue(anna.view().invitations.isEmpty() && anna.repo.reminders().isEmpty())
        time(at(26, 18, 5))
        kevin.done(id)
        kevin.sync()
        assertEquals(at(27, 18), kevin.sim.open(id).dueAt)
        assertNull(kevin.row().problem)
    }

    // KRITISCH (backend B3-5): the server leaves out an operation: nothing more is taken over, the
    // person sees it, the event has no contents, and the reminder goes on ringing.
    @Test
    fun aGapInTheLogStopsTheComparisonAndShowsIt() = runBlocking {
        val (id, annas) = shared()
        val share = server.freigaben.values.single()
        val whole = share.log.toList()
        kevin.sim.engine.save(kevin.reminder().copy(title = "Geheim 1"))
        kevin.sync()
        val left = share.log.last()
        kevin.sim.engine.save(kevin.reminder().copy(title = "Geheim 2"))
        kevin.sync()
        val complete = share.log.toList()
        share.show(complete - left)
        anna.sync()
        assertEquals(ShareProblem.LOG, anna.view().byReminder.getValue(annas).problem)
        assertEquals("Bad putzen", anna.reminder().title)
        assertNotNull(anna.sim.open(annas))
        assertEquals(1, anna.eventIds().count { it == "freigabe_gestoert" })
        // Asked again, but reported once.
        anna.sync()
        assertEquals(1, anna.eventIds().count { it == "freigabe_gestoert" })

        // Fitting again, it goes on by itself.
        share.show(complete)
        anna.sync()
        assertNull(anna.view().byReminder.getValue(annas).problem)
        assertEquals("Geheim 2", anna.reminder().title)
        // Everything back to an older state: noticed as well.
        share.show(whole)
        kevin.sync()
        assertEquals(ShareProblem.LOG, kevin.view().byReminder.getValue(id).problem)
    }

    // The other person deleted their account: the reminder goes on here and can be shared again.
    @Test
    fun goneOnTheServerItGoesOnHereAndCanBeSharedAgain() = runBlocking {
        val (id, _) = shared()
        // As the server does it: only the person leaves, the share and its log stay.
        server.kontoLoeschen(anna.account)
        kevin.sync()
        assertEquals(ShareProblem.GONE, kevin.view().byReminder.getValue(id).problem)
        assertNotNull(kevin.sim.open(id))
        assertNull(kevin.share(id, anna))
        assertEquals("Anna" to true, kevin.sharedWith(id))
        assertNull(kevin.view().byReminder.getValue(id).problem)
        anna.sync()
        assertEquals(1, anna.view().invitations.size)
    }

    // KRITISCH: one share that cannot be compared must not keep the others from it.
    @Test
    fun aDisturbedShareDoesNotStopTheOthers() = runBlocking {
        shared()
        val second = kevin.sim.create(bathroom.copy(title = "Küche"))
        assertNull(kevin.share(second, anna))
        val first = server.freigaben.values.first()
        first.show(first.log.drop(1))
        anna.sync()
        assertEquals(listOf("Küche"), anna.view().invitations.map { it.title })
    }

    // After an older backup the own share is not on the phone: no invitation from oneself.
    @Test
    fun anOwnShareWithoutItsReminderIsNoInvitation() = runBlocking {
        shared()
        kevin.db.shares().deleteOf(kevin.account)
        kevin.sync()
        assertTrue(kevin.view().invitations.isEmpty())
        assertEquals(ShareState.ENDED, kevin.row().state)
    }

    @Test
    fun withoutTheContactTheReminderStaysButIsNoLongerCompared() = runBlocking {
        val (id, _) = shared()
        kevin.identity.deleteContact(anna.account)
        assertEquals("der anderen Person" to false, kevin.sharedWith(id))
        assertNotNull(kevin.sim.open(id))
        server.aufrufe.clear()
        kevin.sync()
        assertTrue(server.aufrufe.isEmpty())
    }

    // KRITISCH: the server ended the sign-in: the app must hear of it (A-13).
    @Test
    fun aRejectedSignInReachesTheApp() = runBlocking {
        shared()
        server.fail(AnmeldungAbgelehnt())
        kevin.sync()
        assertEquals(listOf(CloudStep.SHARE_SYNC), kevin.rejections)
    }

    // KRITISCH: neither the diagnosis nor the log ever holds a title, a point or a name.
    @Test
    fun noContentsInTheLogs() = runBlocking {
        val (id, _) = shared(bathroom.copy(checklist = listOf(ChecklistItem(title = "Spiegel"))))
        server.freigaben.values.single().let { it.show(it.log.drop(2)) }
        kevin.sync()
        anna.sync()
        kevin.sim.engine.delete(id)
        kevin.shares.changed()
        for (p in listOf(kevin, anna)) {
            val all = (p.events.lines() + p.logged).joinToString("\n")
            assertTrue(all.isNotEmpty())
            for (secret in listOf("Bad putzen", "Besuch", "Spiegel", "Anna", "Kevin")) assertFalse("$secret in: $all", secret in all)
        }
    }

    // KRITISCH (backend E-B3e-6): the phone has read it, a running session kept it from taking all
    // over, and then the server shows less. That must be noticed also after such a half comparison.
    @Test
    fun aShorterLogIsNoticedAfterAComparisonThatDidNotTakeOverEverything() = runBlocking {
        val (_, annas) = shared()
        val share = server.freigaben.values.single()
        val before = share.log.toList()
        kevin.sim.engine.save(kevin.reminder().copy(title = "Neu"))
        kevin.sync()
        anna.sync()
        // What the comparison with SharedOutcome.PARTLY leaves behind.
        anna.db.shares().update(anna.row().copy(incomplete = true))
        share.show(before)
        anna.sync()
        assertEquals(ShareProblem.LOG, anna.view().byReminder.getValue(annas).problem)
    }

    // KRITISCH (backend E-B3e-6): Kevin's phone (or somebody with it) lets a third person in. Anna
    // shared with Kevin only: nothing more is taken over or sent, and she sees it.
    @Test
    fun aThirdPersonInTheLogStopsTheComparison() = runBlocking {
        val (_, annas) = shared()
        val carl = Phone("Carl", "c")
        carl.publish()
        kevin.scan(carl)
        kevin.letIn(carl, server.freigaben.keys.single())
        kevin.sim.engine.save(kevin.reminder().copy(title = "Zu dritt"))
        kevin.sync()
        val sent = server.freigaben.values.single().log.size
        anna.sim.engine.save(anna.reminder().copy(title = "Nur für Kevin"))
        anna.sync()
        assertEquals(ShareProblem.LOG, anna.view().byReminder.getValue(annas).problem)
        assertEquals("Nur für Kevin", anna.reminder().title)
        assertEquals(sent, server.freigaben.values.single().log.size)
    }

    // The person who invited deleted their account: nobody is left to share with.
    @Test
    fun anInvitationEndsWithTheAccountOfThePersonWhoInvited() = runBlocking {
        meet()
        val id = kevin.sim.create(bathroom)
        assertNull(kevin.share(id, anna))
        anna.sync()
        assertEquals(1, anna.view().invitations.size)
        server.kontoLoeschen(kevin.account)
        anna.sync()
        assertTrue(anna.view().invitations.isEmpty())
        assertEquals(ShareState.ENDED, anna.row().state)
    }
}
