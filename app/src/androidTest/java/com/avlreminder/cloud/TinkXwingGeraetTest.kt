package com.avlreminder.cloud

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.avlreminder.protokoll.Personenbuendel
import com.avlreminder.protokoll.Personenschluessel
import com.avlreminder.protokoll.SymmetrischerSchluessel
import com.avlreminder.protokoll.UmschlagUngueltig
import com.avlreminder.protokoll.Umschlaege
import com.avlreminder.protokoll.XwingSchluessel
import com.avlreminder.protokoll.XwingSchluesselServer
import com.avlreminder.protokoll.XwingSchluesselVorhanden
import com.avlreminder.schnittstelle.v1.Stufe
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.config.TinkConfig2026
import com.google.crypto.tink.hybrid.HpkePrivateKey
import com.google.crypto.tink.hybrid.HpkePublicKey
import com.google.crypto.tink.util.Bytes
import com.google.crypto.tink.util.SecretBytes
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.experimental.runners.Enclosed
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.security.GeneralSecurityException

/**
 * [TinkXwing] on the real platform (Backend Frage 5 (b)): the CI job "X-Wing" runs it on the
 * emulator with API 37 and API 34. On API 37 everything with X-Wing runs; on API 34 the device
 * must count as older and generate no key. Tests that need X-Wing are skipped below Android 17,
 * the ones for older devices from Android 17 on, so each job runs its half.
 */
@RunWith(Enclosed::class)
class TinkXwingGeraetTest {
    class Platform {
        // KRITISCH: A device offers X-Wing exactly when it can use it (B3-9).
        @Test
        fun availableExactlyFromAndroid17() {
            assertEquals(Build.VERSION.SDK_INT >= TinkXwing.MIN_SDK, TinkXwing.available())
        }

        @Test
        fun belowAndroid17NoKeyIsGenerated() {
            assumeTrue(Build.VERSION.SDK_INT < TinkXwing.MIN_SDK)
            assertThrows(GeneralSecurityException::class.java) { TinkXwing.erzeugen() }
        }
    }

    class Wrapping {
        @Before
        fun onlyWithXwing() = assumeTrue(Build.VERSION.SDK_INT >= TinkXwing.MIN_SDK)

        @Test
        fun wrapsAndUnwrapsWithAFreshKey() {
            val own = TinkXwing.laden(TinkXwing.erzeugen())
            assertArrayEquals(KEY, own.entpacken(own.verpacken(own.oeffentlich, KEY, INFO), INFO))
        }

        @Test
        fun everyKeyIsNew() {
            val a = TinkXwing.laden(TinkXwing.erzeugen())
            val b = TinkXwing.laden(TinkXwing.erzeugen())
            assertFalse(a.oeffentlich.contentEquals(b.oeffentlich))
        }

        @Test
        fun anotherKeyDoesNotUnwrap() {
            val a = TinkXwing.laden(TinkXwing.erzeugen())
            val b = TinkXwing.laden(TinkXwing.erzeugen())
            val wrapped = a.verpacken(a.oeffentlich, KEY, INFO)
            assertThrows(GeneralSecurityException::class.java) { b.entpacken(wrapped, INFO) }
        }

        @Test
        fun wrapsForTheGoKey() {
            val own = TinkXwing.laden(TinkXwing.erzeugen())
            val wrapped = own.verpacken(Vectors.publicKeyset(), KEY, INFO)
            assertArrayEquals(KEY, TinkXwing.laden(Vectors.privateKeyset()).entpacken(wrapped, INFO))
        }
    }

    /** Ciphertexts from Go (`tools/xwing-vektoren`): Tink must speak the same X-Wing. */
    @RunWith(Parameterized::class)
    class GoVectors(private val name: String, private val info: ByteArray, private val plain: ByteArray, private val sealed: ByteArray) {
        @Before
        fun onlyWithXwing() = assumeTrue(Build.VERSION.SDK_INT >= TinkXwing.MIN_SDK)

        @Test
        fun opens() {
            assertArrayEquals(name, plain, TinkXwing.laden(Vectors.privateKeyset()).entpacken(Vectors.withPrefix(sealed), info))
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun cases() = Vectors.cases.map { arrayOf<Any>(it.name, it.info, it.plain, it.sealed) }
        }
    }

    // KRITISCH: Only the unchanged ciphertext, for this info and this key, opens.
    @RunWith(Parameterized::class)
    class GoVectorsRefused(private val name: String, private val change: (sealed: ByteArray, info: ByteArray) -> Pair<ByteArray, ByteArray>) {
        @Before
        fun onlyWithXwing() = assumeTrue(Build.VERSION.SDK_INT >= TinkXwing.MIN_SDK)

        @Test
        fun refuses() {
            val case = Vectors.cases.first()
            val (sealed, info) = change(case.sealed, case.info)
            val own = TinkXwing.laden(Vectors.privateKeyset())
            assertThrows(name, GeneralSecurityException::class.java) { own.entpacken(sealed, info) }
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun cases() = listOf(
                change("other info") { sealed, _ -> Vectors.withPrefix(sealed) to "andere info".toByteArray() },
                change("byte changed in the encapsulated key") { sealed, info -> Vectors.withPrefix(sealed.flipped(10)) to info },
                change("byte changed in the ciphertext") { sealed, info -> Vectors.withPrefix(sealed.flipped(sealed.size - 20)) to info },
                change("last byte changed") { sealed, info -> Vectors.withPrefix(sealed.flipped(sealed.size - 1)) to info },
                change("prefix of another key") { sealed, info -> Vectors.withPrefix(sealed, id = 7) to info },
                change("without the prefix") { sealed, info -> sealed to info },
            )

            private fun change(name: String, f: (ByteArray, ByteArray) -> Pair<ByteArray, ByteArray>) = arrayOf<Any>(name, f)

            private fun ByteArray.flipped(at: Int) = copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
        }
    }

    /** Weg A and the envelope in `protokoll`, with the real X-Wing. */
    class WithProtokoll {
        @Before
        fun onlyWithXwing() = assumeTrue(Build.VERSION.SDK_INT >= TinkXwing.MIN_SDK)

        // KRITISCH: Two devices of one person end up with the same key (Weg A).
        @Test
        fun theSecondDeviceTakesTheStoredKey(): Unit = runBlocking {
            val vault = SymmetrischerSchluessel.erzeugen()
            val server = OneSlot()
            val first = XwingSchluessel.besorgen(vault, ACCOUNT_B, server, TinkXwing)
            val second = XwingSchluessel.besorgen(vault, ACCOUNT_B, server, TinkXwing)
            assertArrayEquals(first.privat, second.privat)
            val wrapped = first.verfahren.verpacken(first.verfahren.oeffentlich, KEY, INFO)
            assertArrayEquals(KEY, second.verfahren.entpacken(wrapped, INFO))
        }

        @Test
        fun envelopeWithXwingOpensForTheRecipientOnly(): Unit = runBlocking {
            val a = Personenschluessel.erzeugen()
            val b = Personenschluessel.erzeugen()
            val bXwing = XwingSchluessel.besorgen(SymmetrischerSchluessel.erzeugen(), ACCOUNT_B, OneSlot(), TinkXwing).verfahren
            val aXwing = TinkXwing.laden(TinkXwing.erzeugen())
            val bundleA = Personenbuendel.erzeugen(a, ACCOUNT_A, 1)
            val bundleB = Personenbuendel.erzeugen(b, ACCOUNT_B, 1, bXwing.oeffentlich)
            val shareKey = SymmetrischerSchluessel.erzeugen()
            val envelope = Umschlaege.verpacken(shareKey, SHARE, 1, bundleB, Stufe.STUFE_XWING, a, ACCOUNT_A, aXwing)
            val bundles = mapOf(ACCOUNT_A to bundleA, ACCOUNT_B to bundleB)

            val opened = Umschlaege.entpacken(envelope, SHARE, ACCOUNT_B, b, bundles::get, bXwing)
            assertEquals(Stufe.STUFE_XWING, opened.stufe)
            assertArrayEquals(KEY, opened.schluessel.entschluesseln(shareKey.verschluesseln(KEY, INFO), INFO))
            // Without X-Wing, or with another X-Wing key, it does not open.
            assertThrows(UmschlagUngueltig::class.java) { Umschlaege.entpacken(envelope, SHARE, ACCOUNT_B, b, bundles::get, null) }
            assertThrows(UmschlagUngueltig::class.java) { Umschlaege.entpacken(envelope, SHARE, ACCOUNT_B, b, bundles::get, aXwing) }
            Unit
        }
    }
}

/** The slot on the server, written once (like `XwingSchluesselAblegen`). */
private class OneSlot : XwingSchluesselServer {
    private var stored: ByteArray? = null

    override suspend fun holen(): ByteArray? = stored?.copyOf()

    override suspend fun ablegen(chiffrat: ByteArray) {
        if (stored != null) throw XwingSchluesselVorhanden()
        stored = chiffrat.copyOf()
    }
}

/** The test vectors from `tools/xwing-vektoren` (Go), as Tink keysets. */
internal object Vectors {
    class Case(val name: String, val info: ByteArray, val plain: ByteArray, val sealed: ByteArray)

    private val json = JSONObject(
        InstrumentationRegistry.getInstrumentation().context.assets.open("xwing-vektoren.json").use { String(it.readBytes()) },
    )
    private val public = Bytes.copyFrom(hex(json.getString("oeffentlich")))
    private val private = hex(json.getString("privat"))
    val cases: List<Case> = (0 until json.getJSONArray("faelle").length()).map {
        val c = json.getJSONArray("faelle").getJSONObject(it)
        Case(c.getString("name"), hex(c.getString("info")), hex(c.getString("klartext")), hex(c.getString("chiffrat")))
    }

    private fun key(): HpkePrivateKey =
        HpkePrivateKey.create(HpkePublicKey.create(TinkXwing.PARAMETERS, public, ID), SecretBytes.copyFrom(private, InsecureSecretKeyAccess.get()))

    private fun handle() = KeysetHandle.newBuilder().addEntry(KeysetHandle.importKey(key()).makePrimary()).build()

    fun privateKeyset(): ByteArray = TinkProtoKeysetFormat.serializeKeyset(handle(), InsecureSecretKeyAccess.get(), CONFIG)

    fun publicKeyset(): ByteArray = TinkProtoKeysetFormat.serializeKeysetWithoutSecret(handle().publicKeysetHandle, CONFIG)

    /** Tink's prefix: version byte 1, then the key ID (big-endian), then Go's enc || ct. */
    fun withPrefix(sealed: ByteArray, id: Int = ID): ByteArray =
        byteArrayOf(1, (id ushr 24).toByte(), (id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte()) + sealed

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private const val ID = 0x2a2a2a2a
    private val CONFIG = TinkConfig2026.get()
}

private const val ACCOUNT_A = "konto-a"
private const val ACCOUNT_B = "konto-b"
private const val SHARE = "f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0f0"
private val KEY = ByteArray(32) { it.toByte() }
private val INFO = "avlreminder/umschlag/v2\n$SHARE\n1\n$ACCOUNT_B".toByteArray()
