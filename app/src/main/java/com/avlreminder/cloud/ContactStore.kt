package com.avlreminder.cloud

import com.avlreminder.data.AvlDatabase
import com.avlreminder.data.ContactEntity
import com.avlreminder.protokoll.BuendelUngueltig
import com.avlreminder.protokoll.Fingerabdruck
import com.avlreminder.protokoll.GespeicherterKontakt
import com.avlreminder.protokoll.KontaktAblage
import com.avlreminder.protokoll.Personenbuendel
import com.avlreminder.schnittstelle.v1.Buendel
import com.google.protobuf.InvalidProtocolBufferException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant

/**
 * A contact as the settings show it. [xwing]: the person offers an X-Wing key (post-quantum,
 * backend B3-9); null = the stored bundle no longer checks out (changed on this phone).
 */
data class Contact(val account: String, val name: String, val fingerprint: String, val xwing: Boolean?)

/**
 * The contacts in the app's database (`contact`), for `Kontakte` in `protokoll`. That checks every
 * bundle against the scanned fingerprint before it gets here; this only keeps them, with the name.
 *
 * KRITISCH: [speichern] keeps the names: `Kontakte` hands over the whole list without them. A new
 * contact starts without a name, [rename] sets it right after.
 */
class ContactStore(private val db: AvlDatabase, private val now: () -> Instant = Instant::now) : KontaktAblage {
    private val dao = db.contacts()

    override fun laden(): List<GespeicherterKontakt> = dao.all().map { GespeicherterKontakt(it.account, it.fingerprint, it.bundle) }

    override fun speichern(kontakte: List<GespeicherterKontakt>) = db.runInTransaction {
        val known = dao.all().associateBy { it.account }
        for (k in kontakte) {
            val old = known[k.kontoId]
            when {
                old == null -> dao.insert(ContactEntity(account = k.kontoId, fingerprint = k.fingerabdruck, bundle = k.buendel, name = "", addedAt = now()))
                old.fingerprint != k.fingerabdruck || !old.bundle.contentEquals(k.buendel) -> dao.setKeys(k.kontoId, k.fingerabdruck, k.buendel)
            }
        }
        (known.keys - kontakte.map { it.kontoId }.toSet()).forEach { dao.delete(it) }
    }

    fun observe(): Flow<List<Contact>> = dao.observe().map { list -> list.map(::contact) }

    /** The contacts whose stored bundle still checks out, by account; a damaged one is left out. */
    fun bundles(): Map<String, Personenbuendel> = dao.all().mapNotNull { e -> bundle(e)?.let { e.account to it } }.toMap()

    fun rename(account: String, name: String) {
        dao.rename(account, name)
    }

    /** Reminders shared with the person stay here, but are no longer compared. */
    fun delete(account: String) = db.runInTransaction {
        dao.delete(account)
        db.shares().endWith(account)
    }

    private fun contact(e: ContactEntity) = Contact(e.account, e.name, e.fingerprint, bundle(e)?.kannXwing)

    private fun bundle(e: ContactEntity): Personenbuendel? = try {
        Personenbuendel.pruefen(Buendel.parseFrom(e.bundle), e.account, Fingerabdruck.ausText(e.fingerprint))
    } catch (_: BuendelUngueltig) {
        null
    } catch (_: InvalidProtocolBufferException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
