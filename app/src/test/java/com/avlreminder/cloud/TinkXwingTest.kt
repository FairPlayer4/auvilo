package com.avlreminder.cloud

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.config.TinkConfig2026
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HpkePrivateKey
import com.google.crypto.tink.hybrid.HpkePublicKey
import com.google.crypto.tink.util.Bytes
import com.google.crypto.tink.util.SecretBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.experimental.runners.Enclosed
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.security.GeneralSecurityException

/**
 * [TinkXwing] on the JVM, where Tink has no X-Wing: when a device counts as able, and which
 * keysets it refuses. Wrapping and unwrapping for real run on the emulator
 * (`TinkXwingGeraetTest`); the X-Wing keys here are built from the Go test vectors.
 */
@RunWith(Enclosed::class)
class TinkXwingTest {
    class Availability {
        // Whether a key can be generated here depends on the JVM: Robolectric registers Conscrypt
        // (with XWING) for the whole test JVM once one of its tests ran. Wrapping still needs
        // Android 17, so the trial says no either way. Older devices: TinkXwingGeraetTest on API 34.
        @Test
        fun theTrialRunFailsWithoutThePlatform() {
            assertFalse(TinkXwing.trial())
        }
    }

    // KRITISCH: Both the version and the trial must say yes (B3-9).
    @RunWith(Parameterized::class)
    class VersionAndTrial(private val name: String, private val sdk: Int, private val trial: Boolean, private val expected: Boolean) {
        @Test
        fun decides() {
            assertEquals(name, expected, TinkXwing.available(sdk) { trial })
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun cases() = listOf(
                arrayOf<Any>("Android 17 with a working trial", 37, true, true),
                arrayOf<Any>("newer Android with a working trial", 38, true, true),
                arrayOf<Any>("Android 17 with a failing trial", 37, false, false),
                // Android 12 to 16 may run it through an S extension, undocumented (Frage 5).
                arrayOf<Any>("Android 16 with a working trial", 36, true, false),
                arrayOf<Any>("Android 14 with a working trial", 34, true, false),
            )
        }
    }

    class Loading {
        @Test
        fun takesAnXwingKeyset() {
            val loaded = TinkXwing.laden(privateKeyset(Vectors.xwing()))
            val public = TinkProtoKeysetFormat.parseKeysetWithoutSecret(loaded.oeffentlich, CONFIG).primary.key as HpkePublicKey
            assertEquals(TinkXwing.PARAMETERS, public.parameters)
            assertArrayEquals(Vectors.publicKey, public.publicKeyBytes.toByteArray())
        }
    }

    // KRITISCH: A key that is not X-Wing would wrap envelopes marked X-Wing without
    // post-quantum protection.
    @RunWith(Parameterized::class)
    class LoadingRefuses(private val name: String, private val keyset: () -> ByteArray) {
        @Test
        fun refuses() {
            assertThrows(name, GeneralSecurityException::class.java) { TinkXwing.laden(keyset()) }
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun cases() = listOf(
                case("classical X25519 keyset") { privateKeyset(generated(CLASSICAL)) },
                case("P-256 keyset") { privateKeyset(generated(P256)) },
                case("symmetric keyset") { privateKeyset(generated(PredefinedAeadParameters.XCHACHA20_POLY1305)) },
                case("X-Wing keyset without the private part") { publicKeyset(Vectors.xwing().publicKeysetHandle) },
                case("two X-Wing keys") { privateKeyset(Vectors.xwing(second = true)) },
                case("X-Wing without the Tink prefix") { privateKeyset(Vectors.xwing(TinkXwing.PARAMETERS.with(HpkeParameters.Variant.NO_PREFIX))) },
                case("X-Wing with AES-256-GCM") { privateKeyset(Vectors.xwing(TinkXwing.PARAMETERS.with(aead = HpkeParameters.AeadId.AES_256_GCM))) },
                case("no keyset at all") { byteArrayOf(10, 3, 1, 2, 3) },
            )
        }
    }

    // KRITISCH: The public key comes from a contact's bundle; only X-Wing may wrap an
    // envelope marked X-Wing.
    @RunWith(Parameterized::class)
    class WrappingRefuses(private val name: String, private val public: () -> ByteArray) {
        @Test
        fun refuses() {
            val own = TinkXwing.laden(privateKeyset(Vectors.xwing()))
            assertThrows(name, GeneralSecurityException::class.java) { own.verpacken(public(), KEY, INFO) }
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun cases() = listOf(
                case("classical X25519 key") { publicKeyset(generated(CLASSICAL).publicKeysetHandle) },
                case("P-256 key") { publicKeyset(generated(P256).publicKeysetHandle) },
                case("two X-Wing keys") { publicKeyset(Vectors.xwing(second = true).publicKeysetHandle) },
                case("X-Wing keyset with the private part") { privateKeyset(Vectors.xwing()) },
                case("X-Wing without the Tink prefix") {
                    publicKeyset(Vectors.xwing(TinkXwing.PARAMETERS.with(HpkeParameters.Variant.NO_PREFIX)).publicKeysetHandle)
                },
            )
        }
    }

    private companion object {
        val CONFIG = TinkConfig2026.get()
        val KEY = ByteArray(32) { it.toByte() }
        val INFO = "avlreminder/umschlag/v2\nf\n1\nkonto-b".toByteArray()
        val CLASSICAL: HpkeParameters = TinkXwing.PARAMETERS.with(kem = HpkeParameters.KemId.DHKEM_X25519_HKDF_SHA256)
        val P256: HpkeParameters = TinkXwing.PARAMETERS.with(kem = HpkeParameters.KemId.DHKEM_P256_HKDF_SHA256)

        fun case(name: String, keyset: () -> ByteArray) = arrayOf<Any>(name, keyset)

        fun generated(parameters: com.google.crypto.tink.Parameters): KeysetHandle = KeysetHandle.generateNew(parameters, CONFIG)

        fun privateKeyset(handle: KeysetHandle): ByteArray =
            TinkProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get(), CONFIG)

        fun publicKeyset(handle: KeysetHandle): ByteArray = TinkProtoKeysetFormat.serializeKeysetWithoutSecret(handle, CONFIG)

        fun HpkeParameters.with(
            variant: HpkeParameters.Variant = this.variant,
            kem: HpkeParameters.KemId = kemId,
            aead: HpkeParameters.AeadId = aeadId,
        ): HpkeParameters = HpkeParameters.builder().setKemId(kem).setKdfId(kdfId).setAeadId(aead).setVariant(variant).build()
    }
}

/** The key pair from `tools/xwing-vektoren` (Go), as Tink keysets. */
internal object Vectors {
    // Read without org.json, which is only a stub on the plain JVM.
    private val json = File("src/androidTest/assets/xwing-vektoren.json").readText()
    val publicKey: ByteArray = hex(field("oeffentlich"))
    private val privateKey: ByteArray = hex(field("privat"))

    private fun field(name: String) = requireNotNull(Regex("\"$name\": \"([0-9a-f]+)\"").find(json)) { name }.groupValues[1]

    fun xwing(parameters: HpkeParameters = TinkXwing.PARAMETERS, second: Boolean = false): KeysetHandle {
        val builder = KeysetHandle.newBuilder().addEntry(KeysetHandle.importKey(key(parameters, ID)).makePrimary())
        if (second) builder.addEntry(KeysetHandle.importKey(key(parameters, ID + 1)))
        return builder.build()
    }

    private fun key(parameters: HpkeParameters, id: Int): HpkePrivateKey {
        val idRequirement = if (parameters.hasIdRequirement()) id else null
        val public = HpkePublicKey.create(parameters, Bytes.copyFrom(publicKey), idRequirement)
        return HpkePrivateKey.create(public, SecretBytes.copyFrom(privateKey, InsecureSecretKeyAccess.get()))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private const val ID = 0x2a2a2a2a
}
