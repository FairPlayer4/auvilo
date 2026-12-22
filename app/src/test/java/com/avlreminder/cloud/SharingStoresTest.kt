package com.avlreminder.cloud

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.data.AvlDatabase
import com.avlreminder.protokoll.EigeneOperation
import com.avlreminder.protokoll.GespeicherterKontakt
import com.avlreminder.protokoll.Kontakte
import com.avlreminder.protokoll.Logstand
import com.avlreminder.protokoll.Schluesselbund
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

/** Where sharing (B3d-1) keeps its state on the phone: the checked device log and the contacts. */
@RunWith(AndroidJUnit4::class)
class SharingStoresTest {
    @get:Rule val tmp = TemporaryFolder()

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AvlDatabase::class.java)
        .allowMainThreadQueries().build()
    private val contacts = ContactStore(db) { Instant.parse("2026-12-20T10:00:00Z") }

    @After
    fun close() = db.close()

    // ---- LogstandFile ----

    @Test
    fun theCheckedLogStateComesBackAsStored() {
        val stand = Logstand(3, "ab".repeat(32))
        LogstandFile(tmp.root, "konto-1").speichern(stand)
        assertEquals(stand, LogstandFile(tmp.root, "konto-1").laden())
        assertFalse("no temporary file left", File(tmp.root, "${LogstandFile.NAME}.tmp").exists())
    }

    // KRITISCH: the state of another account never counts for this one (it would let the server
    // of this account be compared against the wrong log).
    @Test
    fun theStateOfAnotherAccountCountsAsNothingSeen() {
        LogstandFile(tmp.root, "konto-1").speichern(Logstand(3, "ab".repeat(32)))
        assertNull(LogstandFile(tmp.root, "konto-2").laden())
    }

    @Test
    fun aDamagedFileCountsAsNothingSeen() {
        File(tmp.root, LogstandFile.NAME).writeText("{\"account\":\"konto-1\",\"number\":")
        assertNull(LogstandFile(tmp.root, "konto-1").laden())
    }

    @Test
    fun savingNothingDeletesTheFile() {
        val file = LogstandFile(tmp.root, "konto-1")
        file.speichern(Logstand(1, "cd".repeat(32)))
        file.speichern(null)
        assertFalse(File(tmp.root, LogstandFile.NAME).exists())
        assertNull(file.laden())
    }

    // ---- OwnOperationsFile ----

    // KRITISCH (backend B3-5): the last own operation is what a server that drops one is measured by.
    @Test
    fun theLastOwnOperationOfEveryShareComesBack() {
        val first = EigeneOperation(4, "op-4")
        val second = EigeneOperation(9, "op-9")
        OwnOperationsFile(tmp.root, "konto-1").run { speichern("s1", first); speichern("s2", first); speichern("s1", second) }
        val file = OwnOperationsFile(tmp.root, "konto-1")
        assertEquals(listOf(second, first), listOf(file.laden("s1"), file.laden("s2")))
        assertNull(file.laden("s3"))
        assertNull("another account", OwnOperationsFile(tmp.root, "konto-2").laden("s1"))
    }

    // KRITISCH (backend E-B3e-6): both live in one file; remembering one must not forget the other.
    @Test
    fun theHighestNumberSeenComesBackNextToTheOwnOperation() {
        val own = EigeneOperation(4, "op-4")
        OwnOperationsFile(tmp.root, "konto-1").run { gesehenSpeichern("s1", 7); speichern("s1", own); gesehenSpeichern("s2", 2) }
        val file = OwnOperationsFile(tmp.root, "konto-1")
        assertEquals(listOf(7L, 2L, 0L), listOf(file.gesehen("s1"), file.gesehen("s2"), file.gesehen("s3")))
        assertEquals(own, file.laden("s1"))
        assertEquals("another account", 0L, OwnOperationsFile(tmp.root, "konto-2").gesehen("s1"))
    }

    // ---- ContactStore ----

    /** A person's bundle as the server holds it, checked later against [person]'s fingerprint. */
    private fun bundle(account: String, person: Schluesselbund, xwing: Boolean = false): GespeicherterKontakt = runBlocking {
        val server = FakePeople()
        val key = if (xwing) FakeXwing().let { it.laden(it.erzeugen()).oeffentlich } else null
        Kontakte.eigenesVeroeffentlichen(person.person, account, server, key)
        GespeicherterKontakt(account, person.person.oeffentlich.identitaet.text, server.bundles.getValue(account).toByteArray())
    }

    private fun GespeicherterKontakt.with(fingerprint: String = fingerabdruck, bundle: ByteArray = buendel) =
        GespeicherterKontakt(kontoId, fingerprint, bundle)

    private fun shown() = runBlocking { contacts.observe().first() }

    // KRITISCH: `Kontakte` hands over the whole list without names; saving it keeps every name,
    // also of a contact whose key changed, and removes only who is missing.
    @Test
    fun savingTheListKeepsTheNamesAndRemovesOnlyWhoIsMissing() {
        val anna = bundle("a1".repeat(16), Schluesselbund.erzeugen())
        val bernd = bundle("b2".repeat(16), Schluesselbund.erzeugen())
        contacts.speichern(listOf(anna, bernd))
        contacts.rename(anna.kontoId, "Anna")
        contacts.rename(bernd.kontoId, "Bernd")

        val annaAnew = bundle(anna.kontoId, Schluesselbund.erzeugen())
        contacts.speichern(listOf(annaAnew))
        val stored = contacts.laden().single()
        assertEquals(annaAnew.fingerabdruck, stored.fingerabdruck)
        assertTrue(annaAnew.buendel.contentEquals(stored.buendel))
        assertEquals(listOf("Anna" to annaAnew.fingerabdruck), shown().map { it.name to it.fingerprint })
    }

    @Test
    fun contactsAreShownByNameWithTheirKeyKind() {
        val zoe = bundle("a1".repeat(16), Schluesselbund.erzeugen(), xwing = true)
        val bernd = bundle("b2".repeat(16), Schluesselbund.erzeugen())
        contacts.speichern(listOf(zoe, bernd))
        contacts.rename(zoe.kontoId, "zoe")
        contacts.rename(bernd.kontoId, "Bernd")
        assertEquals(listOf("Bernd" to false, "zoe" to true), shown().map { it.name to it.xwing })
    }

    // KRITISCH: a stored bundle that no longer fits the scanned fingerprint shows as broken,
    // never as a valid contact.
    @Test
    fun aBundleThatNoLongerFitsShowsAsBroken() {
        val anna = bundle("a1".repeat(16), Schluesselbund.erzeugen())
        val other = bundle("b2".repeat(16), Schluesselbund.erzeugen())
        contacts.speichern(listOf(anna.with(bundle = other.buendel)))
        assertNull(shown().single().xwing)
        contacts.speichern(listOf(anna.with(bundle = byteArrayOf(1, 2, 3))))
        assertNull(shown().single().xwing)
        contacts.speichern(listOf(anna.with(fingerprint = "kein Fingerabdruck")))
        assertNull(shown().single().xwing)
    }

    @Test
    fun deletingRemovesOnlyThatContact() {
        val anna = bundle("a1".repeat(16), Schluesselbund.erzeugen())
        val bernd = bundle("b2".repeat(16), Schluesselbund.erzeugen())
        contacts.speichern(listOf(anna, bernd))
        contacts.delete(anna.kontoId)
        assertEquals(listOf(bernd.kontoId), contacts.laden().map { it.kontoId })
        assertTrue(shown().none { it.account == anna.kontoId })
    }
}
