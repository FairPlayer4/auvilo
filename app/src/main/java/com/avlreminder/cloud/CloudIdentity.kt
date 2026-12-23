package com.avlreminder.cloud

import com.avlreminder.protokoll.EigeneOperationenAblage
import com.avlreminder.protokoll.Freigaben
import com.avlreminder.protokoll.Personenbuendel
import com.avlreminder.protokoll.Identitaet
import com.avlreminder.protokoll.Kontakte
import com.avlreminder.protokoll.Kontaktcode
import com.avlreminder.protokoll.LokaleAblage
import com.avlreminder.protokoll.LogstandAblage
import com.avlreminder.protokoll.Schluesselbund
import com.avlreminder.protokoll.XwingPlattform
import com.avlreminder.verbindung.AnmeldungAbgelehnt
import com.avlreminder.verbindung.KontoNichtFreigegeben
import com.avlreminder.verbindung.Sitzung
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

/**
 * Sharing, first part (B3d-1, backend E-B3-1 to E-B3-3): this device in the signed device log,
 * the own bundle on the server (with the X-Wing key while all devices can use it, B3-9) and the
 * contacts. The flows are `Identitaet` and `Kontakte` from `protokoll`; this connects them to the
 * app. Runs inside the steps of [CloudBackup], one at a time.
 *
 * @param xwing X-Wing of this device (`TinkXwing`), null = it cannot (older than Android 17).
 */
class CloudIdentity(
    private val store: CloudStore,
    private val keys: (account: String) -> LokaleAblage,
    private val logState: (account: String) -> LogstandAblage,
    private val xwing: () -> XwingPlattform?,
    private val contacts: ContactStore,
    private val events: CloudLog,
    private val log: (String) -> Unit,
    private val clock: () -> Instant,
) {
    /**
     * KRITISCH: Only a set-up, unlocked device writes into the device log and publishes the bundle
     * (the server refuses the others); its keys are complete only then. Null = not such a device.
     */
    private suspend fun bund(account: String): Schluesselbund? {
        if (!store.unlocked()) return null
        val local = keys(account).laden() ?: return null
        if (local.offenesBackup != null) return null
        return local.bund
    }

    private fun identity(server: CloudServer, session: Sitzung, bund: Schluesselbund, platform: XwingPlattform?) = Identitaet(
        session.kontoId, session.geraetId, bund, server.deviceLog(), server.people(), server.xwingKeys(), platform, logState(session.kontoId),
    )

    /**
     * Brings this device's entry in the device log and the own bundle up to date (E-B3-1, E-B3-2;
     * devices from before B3 enter themselves here), then compares the log with the server's list
     * of devices. A difference is remembered for the hint under *Cloud* and logged as an event.
     * Safe to repeat. Returns false when this device may not (not unlocked, keys incomplete).
     */
    suspend fun refresh(server: CloudServer, session: Sitzung): Boolean {
        val bund = bund(session.kontoId) ?: return false
        val platform = xwing()
        val identity = identity(server, session, bund, platform)
        val ready = identity.einrichten()
        val diff = identity.abweichungen(server.unlockedDevices(session.token))
        val mismatch = diff.nurServer.size + diff.nurLog.size
        store.setIdentityChecked(clock(), mismatch)
        events.record(
            CloudEvent.IDENTITY,
            mapOf("kann_xwing" to (platform != null), "xwing_im_buendel" to ready.buendel.kannXwing, "geraete" to ready.log.freigeschaltet().size),
        )
        log("cloud: identity up to date")
        if (mismatch > 0) {
            events.record(CloudEvent.LOG_MISMATCH, mapOf("nur_server" to diff.nurServer.size, "nur_log" to diff.nurLog.size))
            log("cloud: device log differs from the server's list")
        }
        return true
    }

    /** [refresh] after the setup; a failure is logged, the setup stays done. */
    suspend fun afterSetUp(server: CloudServer, session: Sitzung) = quietly { refresh(server, session) }

    /**
     * About once a day from the hourly backup ([DAILY]), so that an update to Android 17 brings
     * X-Wing and a difference in the device log shows up without the person opening anything.
     * Only under the conditions of the automatic backup itself (A-9): switched on, unlocked and
     * backed up by hand once. Errors are logged; only a rejected sign-in goes on to the step,
     * which handles it.
     */
    suspend fun daily(server: () -> CloudServer) {
        if (!store.enabled() || !store.unlocked()) return
        val known = store.lesen() ?: return
        if (store.lastBackup(known.kontoId) == null) return
        val checked = store.identityChecked()
        if (checked != null && Duration.between(checked, clock()) < DAILY) return
        quietly {
            val s = server()
            s.withSession { refresh(s, it) }
        }
    }

    /**
     * Before signing out: "gesperrt" into the device log, so that the other devices no longer count
     * this one (E-B3-2). Returns false when this device has no entry to change (not unlocked).
     */
    suspend fun lockThisDevice(server: CloudServer, session: Sitzung): Boolean {
        val bund = bund(session.kontoId) ?: return false
        identity(server, session, bund, xwing()).diesesGeraetSperren()
        return true
    }

    fun contacts(): Flow<List<Contact>> = contacts.observe()

    /**
     * Takes in a scanned contact code ([text], E-B3-3) under [name]: fetches the person's bundle
     * and checks it against the code (`Kontakte.hinzufuegen`).
     *
     * KRITISCH: Stored is only a bundle that matches the scanned fingerprint; otherwise this
     * throws and nothing changes. [name] stays on this phone and never goes into a log.
     */
    suspend fun addContact(server: CloudServer, session: Sitzung, text: String, name: String): Kontakte.Hinzugefuegt {
        val cleaned = name.trim().take(MAX_NAME)
        require(cleaned.isNotEmpty()) { "Name fehlt" }
        val code = Kontaktcode.lesen(text)
        val result = Kontakte(session.kontoId, contacts, server.people()).hinzufuegen(code)
        contacts.rename(code.kontoId, cleaned)
        events.record(CloudEvent.CONTACT_ADDED, mapOf("art" to ContactKind.of(result), "xwing" to result.buendel.kannXwing))
        log("cloud: contact ${ContactKind.of(result)}")
        return result
    }

    /**
     * Fetches the bundles of all contacts anew (a contact may have got X-Wing). A bundle that does
     * not check out leaves the known one (`Kontakte.aktualisieren`); that is logged, not shown.
     */
    suspend fun refreshContacts(server: CloudServer, session: Sitzung) {
        val kontakte = Kontakte(session.kontoId, contacts, server.people())
        for (c in contacts.laden()) {
            try {
                kontakte.aktualisieren(c.kontoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is AnmeldungAbgelehnt || e is KontoNichtFreigegeben) throw e
                events.record(CloudEvent.FAILED, CloudErrors.failure(CloudStep.SHARING, e), e)
                log("cloud: contact not updated (${CloudErrors.logDetail(e)})")
            }
        }
    }

    /**
     * What sharing works with (design.md 18): the own keys, brought up to date like in [refresh], and
     * the bundles of the contacts. Null when this device may not (not unlocked, keys incomplete).
     */
    suspend fun sharing(server: CloudServer, session: Sitzung, own: EigeneOperationenAblage): Freigaben? {
        val bund = bund(session.kontoId) ?: return null
        val ready = identity(server, session, bund, xwing()).einrichten()
        val bundles = contacts.bundles()
        return Freigaben(
            session.kontoId, session.geraetId, bund.person, ready.buendel, server.shares(), own, bundles::get, ready.xwing?.verfahren,
            jetzt = { clock().toEpochMilli() },
        )
    }

    /**
     * The own bundle of the contact [account], fetched anew: the person may have got X-Wing meanwhile.
     *
     * KRITISCH: without it now, this throws `KontaktOhneXwing` and the known bundle stays, unless the
     * person agreed to it on the screen ([withoutXwing], backend E-B3e-7).
     */
    suspend fun contactBundle(server: CloudServer, session: Sitzung, account: String, withoutXwing: Boolean = false): Personenbuendel? {
        if (account !in contacts.bundles()) return null
        return Kontakte(session.kontoId, contacts, server.people()).aktualisieren(account, withoutXwing)
    }

    /** The accounts of the contacts with a valid bundle; only they can invite. */
    suspend fun contactAccounts(): Set<String> = withContext(Dispatchers.IO) { contacts.bundles().keys }

    fun deleteContact(account: String) {
        contacts.delete(account)
        events.record(CloudEvent.CONTACT_DELETED)
        log("cloud: contact deleted")
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is AnmeldungAbgelehnt || e is KontoNichtFreigegeben) throw e
            events.record(CloudEvent.FAILED, CloudErrors.failure(CloudStep.SHARING, e), e)
            log("cloud: identity not brought up to date (${CloudErrors.logDetail(e)})")
        }
    }

    companion object {
        /** How old the last check may be before the hourly backup brings the identity up to date again. */
        val DAILY: Duration = Duration.ofHours(23)

        /** Longest contact name; longer ones are cut. */
        const val MAX_NAME = 40
    }
}

/** How [CloudIdentity.addContact] ended, for [CloudEvent.CONTACT_ADDED]. */
enum class ContactKind {
    NEW, KNOWN, REPLACED;

    companion object {
        fun of(r: Kontakte.Hinzugefuegt) = when (r) {
            is Kontakte.Hinzugefuegt.Neu -> NEW
            is Kontakte.Hinzugefuegt.Bekannt -> KNOWN
            is Kontakte.Hinzugefuegt.Ersetzt -> REPLACED
        }
    }
}
