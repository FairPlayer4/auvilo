package com.avlreminder.cloud

import com.avlreminder.core.model.Character
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.ports.ReminderRepository
import com.avlreminder.core.rules.Presets
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.SharedLocal
import com.avlreminder.core.rules.SharedReminder
import com.avlreminder.core.usecases.ReminderEngine
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.core.usecases.SharedOutcome
import com.avlreminder.data.ShareDao
import com.avlreminder.data.ShareEntity
import com.avlreminder.data.ShareProblem
import com.avlreminder.data.ShareState
import com.avlreminder.protokoll.EigeneOperationenAblage
import com.avlreminder.protokoll.FreigabeNichtGefunden
import com.avlreminder.protokoll.FreigabeStand
import com.avlreminder.protokoll.FreigabeUngueltig
import com.avlreminder.protokoll.Freigaben
import com.avlreminder.protokoll.GeoeffneteFreigabe
import com.avlreminder.protokoll.GeraetOhneXwing
import com.avlreminder.protokoll.KontaktOhneXwing
import com.avlreminder.protokoll.LogGestoert
import com.avlreminder.protokoll.UmschlagNichtErlaubt
import com.avlreminder.protokoll.UmschlagUngueltig
import com.avlreminder.schnittstelle.v1.Stufe
import com.avlreminder.verbindung.Sitzung
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.UUID

/** The engine, one command at a time (`AppGraph.withEngine`). */
interface ShareEngine {
    suspend fun <T> withEngine(block: suspend (ReminderEngine) -> T): T
}

/** When the phones compare (E-B3d-3); replaced in tests. */
interface ShareSchedule {
    /** As soon as there is network: something here is still to be sent. */
    fun now()

    /** Every 15 minutes while a reminder is shared. */
    fun periodic(on: Boolean)

    /** Once at [at], shortly before a shared termin. */
    fun at(at: Instant)
}

/** The notification of an invitation; replaced in tests. */
interface ShareNotices {
    fun invitation(id: Long, name: String, title: String)
    fun invitationGone(id: Long)
}

/** With whom a reminder is shared, for the screens. [active]: it is still being compared. */
data class SharedWith(
    val name: String,
    val active: Boolean,
    val classic: Boolean = false,
    val problem: ShareProblem? = null,
    /** The last comparison that worked, or since when it is shared; [reason]: why the last one did not. */
    val syncedAt: Instant? = null,
    val reason: String? = null,
    /** The other person's phone no longer has X-Wing and cannot open it (backend E-B3e-7). */
    val partnerWithoutXwing: Boolean = false,
) {
    /** One of the phones cannot open it: only sharing it anew helps. */
    val renewable: Boolean get() = active && (problem == ShareProblem.XWING || partnerWithoutXwing)
}

/** How sharing ended. */
sealed interface ShareResult {
    data object Shared : ShareResult
    data class Failed(val reason: String) : ShareResult

    /** The contact's phone no longer has X-Wing: share it only classically encrypted? (backend E-B3e-7) */
    data object AskWithoutXwing : ShareResult
}

/** "Anna möchte ‚…‘ mit dir teilen". */
data class ShareInvitation(val id: Long, val name: String, val title: String)

data class SharesView(val byReminder: Map<Long, SharedWith> = emptyMap(), val invitations: List<ShareInvitation> = emptyList())

/**
 * Reminders shared with another person (design.md 18): sharing, invitations and the comparison of
 * both phones. The share itself is `Freigaben` from `protokoll`, the rules are `Shared` and the
 * engine; this connects them.
 *
 * What is still to be sent is no queue but the difference between the reminder and the state both
 * phones last agreed on ([ShareEntity.base]): it survives everything the database survives and
 * can never contradict the reminder.
 *
 * KRITISCH: An alarm never waits for this, and nothing here can stop the app: errors end in the
 * log or as a text.
 *
 * @param line one conversation with the server at a time, together with the steps of [CloudBackup]:
 *   a sign-out must not meet a comparison that renews the session it just deleted.
 * @param rejected what the app does when the server ends the sign-in ([CloudBackup.rejected]).
 */
class CloudShares(
    private val store: CloudStore,
    private val server: () -> CloudServer,
    private val identity: CloudIdentity,
    private val own: (account: String) -> EigeneOperationenAblage,
    private val dao: ShareDao,
    private val engine: ShareEngine,
    private val reminders: ReminderRepository,
    private val events: CloudLog,
    private val schedule: ShareSchedule,
    private val notices: ShareNotices,
    private val line: Mutex,
    private val rejected: suspend (CloudStep, Throwable) -> Unit,
    private val log: (String) -> Unit,
    private val clock: () -> Instant,
    private val newId: () -> String = { UUID.randomUUID().toString().replace("-", "") },
) {
    /** Why the last comparison did not work: of a share by its row, null for the whole run. */
    private val reasons = MutableStateFlow<Map<Long?, String>>(emptyMap())

    val view: Flow<SharesView> = combine(dao.observe(), identity.contacts(), reasons) { rows, contacts, reasons ->
        val names = contacts.associate { it.account to it.name }
        val classic = contacts.filter { it.xwing == false }.map { it.account }.toSet()
        SharesView(
            // The newest counts: shared again after the first share was gone.
            byReminder = rows.filter { it.reminderId != null }.associate {
                it.reminderId!! to SharedWith(
                    name(names[it.partner]), it.state == ShareState.ACTIVE, it.classic, it.problem,
                    syncedAt = it.syncedAt ?: it.createdAt, reason = reasons[it.id] ?: reasons[null],
                    partnerWithoutXwing = !it.classic && it.partner in classic,
                )
            },
            invitations = rows.filter { it.state == ShareState.INVITED }.map { ShareInvitation(it.id, names[it.partner].inviting(), it.title.orEmpty()) },
        )
    }

    /** As in "geteilt mit …" and "erledigt von …". */
    private fun name(known: String?) = known?.ifBlank { null } ?: "der anderen Person"

    private fun String?.inviting() = this?.ifBlank { null } ?: "Ein Kontakt"

    // --- Comparing ----------------------------------------------------------------------------

    /**
     * Compares all shares with the server and looks for invitations. Called at the app start, by
     * the workers and after own changes; one request if there is nothing new, none without contacts.
     */
    suspend fun sync() {
        // Only the database until here: most people share nothing.
        if (dao.active().isEmpty() && identity.contactAccounts().isEmpty()) return
        val failed = online(CloudStep.SHARE_SYNC) { server, session ->
            compareAll(server, session)
            null
        }
        // The cloud backup at work is no reason; the next comparison follows soon.
        if (failed != BUSY) because(null, failed)
        plan()
    }

    /**
     * After every command of the engine: sends own changes soon. Asks only the database and the
     * engine, never the network, and does nothing without a shared reminder.
     */
    suspend fun changed() {
        val rows = dao.active()
        if (rows.isEmpty()) return
        var waiting = false
        for (row in rows) {
            val here = engine.withEngine { it.shared(row.reminderId!!) }
            if (here == null) ended(row) else if (row.problem == null && waiting(row, here)) waiting = true
        }
        if (waiting) schedule.now()
        plan()
    }

    private fun because(row: Long?, reason: String?) = reasons.update { if (reason == null) it - row else it + (row to reason) }

    /** Something to send, or another occurrence is open than the one compared last. */
    private fun waiting(row: ShareEntity, here: SharedLocal): Boolean =
        row.appliedTo != here.openId || Shared.changes(row.base?.let(ShareCodec::read), here).isNotEmpty()

    /** Plans the next comparisons: every 15 minutes, and shortly before the next shared termin. */
    private suspend fun plan() {
        val rows = dao.active()
        schedule.periodic(rows.isNotEmpty())
        Shared.nextFetch(rows.mapNotNull { reminders.openOccurrence(it.reminderId!!) }, clock())?.let(schedule::at)
    }

    /** The keys and the own bundle are only asked for once there is something to do. */
    private inner class Sharing(private val server: CloudServer, private val session: Sitzung) {
        val account: String get() = session.kontoId
        val device: String get() = session.geraetId
        private var sharing: Freigaben? = null

        suspend fun get(): Freigaben? = sharing ?: identity.sharing(server, session, own(account))?.also { sharing = it }
    }

    private suspend fun compareAll(server: CloudServer, session: Sitzung) {
        val rows = dao.of(session.kontoId)
        val there = server.shares().auflisten().associateBy { it.freigabeId }
        val sharing = Sharing(server, session)
        for (row in rows) {
            when (row.state) {
                ShareState.ACTIVE -> each(row) { compare(row, there[row.share] ?: throw FreigabeNichtGefunden(row.share), sharing) }
                // Gone, or the person who invited deleted their account: nobody is left to share with.
                ShareState.INVITED -> if (row.partner !in there[row.share]?.mitglieder.orEmpty()) ended(row)
                ShareState.DECLINED, ShareState.ENDED -> Unit
            }
        }
        val known = rows.map { it.share }.toSet()
        for (stand in there.values) if (stand.freigabeId !in known) each(null) { invited(stand, sharing) }
    }

    /**
     * KRITISCH (backend E-B3e-8): one share must not keep the others from being compared. Only what
     * every share would meet ends the whole run ([CloudErrors.endsTheRun]).
     */
    private suspend fun each(row: ShareEntity?, block: suspend () -> Unit) {
        try {
            block()
            row?.let { because(it.id, null) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FreigabeNichtGefunden) {
            if (row != null) problem(row, ShareProblem.GONE, e)
        } catch (e: Exception) {
            if (CloudErrors.endsTheRun(e)) throw e
            if (row == null) return failed(CloudStep.SHARE_SYNC, e)
            when (e) {
                is GeraetOhneXwing -> problem(row, ShareProblem.XWING, e)
                is LogGestoert, is UmschlagUngueltig, is UmschlagNichtErlaubt, is FreigabeUngueltig -> problem(row, ShareProblem.LOG, e)
                else -> {
                    failed(CloudStep.SHARE_SYNC, e)
                    because(row.id, CloudErrors.describe(e))
                }
            }
        }
    }

    /**
     * Sends what changed here since [ShareEntity.base], then takes over what both phones put together.
     *
     * KRITISCH: in this order. Taken over first, the older state of the other phone would undo the
     * change just made here.
     *
     * KRITISCH (backend E-B3e-4): the log says what is sent, not the server's answer. Own operations
     * after [ShareEntity.number] belong to what both agree on: an answer may have been lost, or the
     * network broke between two operations. Not so right after restoring a backup: what came after
     * it is unknown here, and would be reported to the other person as taken back.
     */
    private suspend fun compare(row: ShareEntity, stand: FreigabeStand, sharing: Sharing) {
        val reminderId = row.reminderId!!
        // The other person deleted their account: the server keeps the share for the one who is left.
        if (stand.mitglieder.none { it != sharing.account }) throw FreigabeNichtGefunden(row.share)
        // KRITISCH: whom the person shared with; anybody else in the signed log disturbs it (E-B3e-6).
        val partner = setOf(row.partner)
        val here = engine.withEngine { it.shared(reminderId) } ?: return ended(row)
        val asBefore = row.problem == null && !row.incomplete && !row.fromBackup && row.number == stand.letzteNummer
        if (asBefore && !waiting(row, here)) return synced(row)
        val shares = sharing.get() ?: return
        var course = shares.oeffnen(row.share, partner).checked()
        val known = row.base?.let(ShareCodec::read)
        val read = when {
            row.fromBackup -> course.end().also { dao.known(row.id, it) }
            // Without a readable state the whole log tells what was sent.
            known == null -> 0
            else -> row.number
        }
        val own = course.operationen.filter { it.nummer > read && it.absender == sharing.account && it.inhalt.geraet == sharing.device }
        var base: SharedReminder? = null
        repeat(TRIES) {
            val local = engine.withEngine { it.prepareShared(reminderId, newId = newId) } ?: return ended(row)
            val agreed = base ?: Shared.sent(known ?: Shared.beginning(local), ShareCodec.changes(own.flatMap { it.inhalt.aenderungenList }, local.state))
            val operations = ShareCodec.operations(Shared.changes(agreed, local), course.inhalt) { list, id -> shares.entfernen(course, list, id) }
            for (o in operations) shares.aendern(row.share, o, partner)
            if (operations.isNotEmpty()) {
                // Right away, so that what is taken back before the end is noticed as something to send.
                dao.sent(row.id, ShareCodec.write(local.state))
                course = shares.oeffnen(row.share, partner).checked()
            }
            base = local.state

            val last = course.end()
            val remote = ShareCodec.remote(course.inhalt, sharing.account, local.state)
            val outcome = engine.withEngine {
                it.applyShared(reminderId, local.state, remote) { after, outcome ->
                    dao.update(
                        row.copy(
                            base = ShareCodec.write(after.state), appliedTo = after.openId, problem = null,
                            number = last, incomplete = outcome != SharedOutcome.APPLIED, syncedAt = clock(), fromBackup = false,
                        ),
                    )
                }
            }
            events.record(CloudEvent.SHARE_SYNCED, mapOf("gesendet" to operations.size, "ergebnis" to outcome))
            log("cloud: share compared ($outcome, ${operations.size} operation(s) sent)")
            when (outcome) {
                SharedOutcome.APPLIED, SharedOutcome.PARTLY -> return
                SharedOutcome.GONE -> return ended(row)
                SharedOutcome.CHANGED -> Unit
            }
        }
    }

    /** The number of the last operation, readable or not. */
    private fun GeoeffneteFreigabe.end(): Long = (operationen.map { it.nummer } + nichtLesbar.map { it.nummer }).max()

    /** Nothing new, but it worked. */
    private suspend fun synced(row: ShareEntity) {
        val now = clock()
        if (Shared.noteSynced(row.syncedAt, now)) dao.synced(row.id, now)
    }

    /** KRITISCH: after a gap or two different courses in the log nothing of it counts (backend B3-5). */
    private fun GeoeffneteFreigabe.checked(): GeoeffneteFreigabe = also { f -> f.stoerung?.let { throw LogGestoert(it) } }

    private suspend fun problem(row: ShareEntity, problem: ShareProblem, e: Exception?) {
        if (row.problem == problem) return
        // Read again: what was sent meanwhile stays remembered.
        dao.update((dao.byId(row.id) ?: return).copy(problem = problem))
        when (problem) {
            ShareProblem.LOG -> events.record(CloudEvent.SHARE_DISTURBED, error = e)
            ShareProblem.GONE -> events.record(CloudEvent.SHARE_GONE, error = e)
            // Nobody's fault and nothing to look into: an older phone.
            ShareProblem.XWING -> Unit
        }
        log("cloud: share $problem")
    }

    /** The reminder was deleted here, or the invitation is no longer there. */
    private suspend fun ended(row: ShareEntity) {
        dao.update(row.copy(state = ShareState.ENDED, title = null, base = null))
        if (row.state == ShareState.INVITED) notices.invitationGone(row.id)
        events.record(CloudEvent.SHARE_ENDED)
        log("cloud: share ended here")
    }

    // --- Sharing ------------------------------------------------------------------------------

    /**
     * Shares the reminder with the contact [partner].
     *
     * KRITISCH (backend E-B3e-7): has the person's phone lost X-Wing, nothing is shared until this
     * person agreed to classic encryption on the screen ([withoutXwing]).
     */
    suspend fun share(reminderId: Long, partner: String, withoutXwing: Boolean = false): ShareResult {
        var ask = false
        val result = online(CloudStep.SHARE) { server, session ->
            val before = dao.active().firstOrNull { it.reminderId == reminderId }
            val again = before == null || before.problem == ShareProblem.GONE || view.first().byReminder[reminderId]?.renewable == true
            if (!again) return@online "Dieser Reminder ist schon geteilt."
            val reminder = reminders.reminder(reminderId) ?: return@online "Reminder nicht gefunden"
            Shared.problem(reminder, hasOpen = reminders.openOccurrence(reminderId) != null)?.let { return@online it }
            val bundle = try {
                identity.contactBundle(server, session, partner, withoutXwing)
            } catch (e: KontaktOhneXwing) {
                ask = true
                log("cloud: sharing asks (contact without X-Wing)")
                return@online CloudErrors.describe(e)
            } ?: return@online "Der Schlüssel dieses Kontakts ist ungültig. Bitte erneut scannen."
            val shares = identity.sharing(server, session, own(session.kontoId)) ?: return@online NOT_READY
            val local = engine.withEngine { it.prepareShared(reminderId, first = true, newId = newId) } ?: return@online "Reminder nicht gefunden"
            // E-B3d-5: the best both can do; classic shows a hint at the reminder.
            val level = shares.besteStufe(listOf(bundle))
            val classic = level == Stufe.STUFE_KLASSISCH
            val id = shares.anlegen(listOf(bundle), level)
            before?.let { ended(it) }
            dao.insert(
                ShareEntity(
                    share = id, account = session.kontoId, partner = partner, reminderId = reminderId,
                    state = ShareState.ACTIVE, classic = classic, createdAt = clock(),
                    // KRITISCH: what was done before sharing is not sent (backend E-B3e-5).
                    base = ShareCodec.write(Shared.beginning(local)),
                ),
            )
            events.record(CloudEvent.SHARED, mapOf("xwing" to !classic))
            log("cloud: reminder shared")
            null
        }
        // The contents go out with the first comparison; if that fails, with the next one.
        if (result == null) {
            sync()
            changed()
        }
        return if (ask) ShareResult.AskWithoutXwing else result?.let(ShareResult::Failed) ?: ShareResult.Shared
    }

    /**
     * A share this phone does not know: an invitation, if a contact made it for the two of us.
     *
     * KRITISCH: `Freigaben.einladung` decides (backend E-B3e-6): by the signed log, not by the
     * server's list; nobody else than a scanned contact can put something on this phone's screen.
     */
    private suspend fun invited(stand: FreigabeStand, sharing: Sharing) {
        // Saves preparing the keys for what cannot be one.
        if (stand.mitglieder.none { it in identity.contactAccounts() }) return
        val invitation = (sharing.get() ?: return).einladung(stand) ?: return
        val partner = invitation.partner
        val open = invitation.freigabe
        val row = ShareEntity(
            share = stand.freigabeId, account = sharing.account, partner = partner, state = ShareState.INVITED,
            classic = open.verwaltung.stufe == Stufe.STUFE_KLASSISCH, createdAt = clock(),
        )
        if (invitation.selbstAngelegt) {
            // Shared from here, but the reminder is not on this phone (an older backup was restored).
            dao.insert(row.copy(state = ShareState.ENDED))
            return
        }
        val remote = ShareCodec.remote(open.inhalt, sharing.account, null)
        // Without contents yet (they follow right after), or from a newer app: asked again next time.
        val title = remote.title ?: return
        if (remote.schedule == null) return
        val id = dao.insert(row.copy(title = title))
        events.record(CloudEvent.SHARE_INVITED, mapOf("xwing" to !row.classic))
        log("cloud: invitation to a shared reminder")
        val name = identity.contacts().first().firstOrNull { it.account == partner }?.name
        notices.invitation(id, name.inviting(), title)
    }

    /**
     * *Annehmen*: creates the reminder with this person's own defaults (E-B3d-5). Null if it
     * worked, otherwise the reason.
     */
    suspend fun accept(id: Long): String? {
        val result = online(CloudStep.SHARE_ANSWER) { server, session ->
            val row = dao.byId(id)?.takeIf { it.state == ShareState.INVITED } ?: return@online "Diese Einladung gibt es nicht mehr."
            if (row.account != session.kontoId) return@online "Diese Einladung gehört zu einem anderen Konto."
            val shares = identity.sharing(server, session, own(session.kontoId)) ?: return@online NOT_READY
            val remote = ShareCodec.remote(shares.oeffnen(row.share, setOf(row.partner)).checked().inhalt, session.kontoId, null)
            val title = remote.title
            val takt = remote.schedule
            if (title == null || takt == null) return@online "Die Einladung lässt sich nicht lesen. Vielleicht hilft eine neuere App-Version."
            val reminder = Presets.newReminder(title, takt, clock(), Strictness.NORMAL).copy(
                character = Character.DOCUMENT,
                why = remote.why?.ifEmpty { null },
                checklist = remote.items.map { ChecklistItem(title = it.title, sharedId = it.id) },
            )
            val base = SharedReminder(title, reminder.why, takt, remote.items, round = remote.round)
            val saved = engine.withEngine {
                it.acceptShared(reminder, remote.round ?: remote.from) { reminderId ->
                    dao.update(row.copy(state = ShareState.ACTIVE, reminderId = reminderId, base = ShareCodec.write(base), number = 0, title = null))
                }
            }
            if (saved is SaveResult.Invalid) return@online "Nicht möglich: ${saved.problems.joinToString("; ")}"
            notices.invitationGone(id)
            events.record(CloudEvent.SHARE_ACCEPTED)
            log("cloud: invitation accepted")
            null
        }
        // Takes over what is done already.
        if (result == null) sync()
        return result
    }

    /** *Ablehnen*: only here; the other person does not learn it (E-B3d-5). */
    suspend fun decline(id: Long) {
        val row = dao.byId(id)?.takeIf { it.state == ShareState.INVITED } ?: return
        dao.update(row.copy(state = ShareState.DECLINED, title = null))
        notices.invitationGone(id)
        events.record(CloudEvent.SHARE_DECLINED)
        log("cloud: invitation declined")
    }

    // --- The way to the server ------------------------------------------------------------------

    /**
     * Runs [block] with a session, one conversation at a time. Returns its text, or that of the
     * error.
     *
     * KRITISCH: Switched off, signed out or not unlocked, nothing touches the network. A step that
     * waits for the person (the key on the screen) may hold [line] for long; then this gives up.
     */
    private suspend fun online(step: CloudStep, block: suspend (CloudServer, Sitzung) -> String?): String? {
        if (!store.enabled() || !store.unlocked() || store.lesen() == null) return NOT_READY
        var held = false
        try {
            withTimeoutOrNull(WAIT_MS) {
                line.lock()
                held = true
            }
            if (!held) return BUSY
            // Signed out or reset while waiting.
            if (!store.enabled() || store.lesen() == null) return NOT_READY
            val s = server()
            // The keys and the contacts are read blocking.
            return withContext(Dispatchers.IO) { s.withSession { block(s, it) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failed(step, e)
            rejected(step, e)
            return CloudErrors.describe(e) ?: "Abgebrochen."
        } finally {
            if (held) line.unlock()
        }
    }

    private fun failed(step: CloudStep, e: Throwable) {
        events.record(CloudEvent.FAILED, CloudErrors.failure(step, e), e)
        log("cloud: sharing failed (${CloudErrors.logDetail(e)})")
    }

    companion object {
        private const val NOT_READY = "Teilen braucht das eingerichtete Cloud-Backup (Einstellungen → Cloud)."

        private const val BUSY = "Das Cloud-Backup arbeitet gerade. Gleich noch einmal versuchen."

        /** Comparisons in a row while the person keeps changing the reminder; then the next one goes on. */
        private const val TRIES = 3

        /** How long to wait for a running step of the cloud backup. */
        private const val WAIT_MS = 30_000L
    }
}
