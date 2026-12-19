package com.avlreminder.cloud

import android.os.Build
import com.avlreminder.protokoll.XwingPlattform
import com.avlreminder.protokoll.XwingVerfahren
import com.google.crypto.tink.Configuration
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.Key
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.config.TinkConfig2026
import com.google.crypto.tink.hybrid.HpkeParameters
import com.google.crypto.tink.hybrid.HpkePrivateKey
import java.security.GeneralSecurityException

/**
 * X-Wing for the share envelope (Backend B3-9, Frage 5): hybrid ML-KEM-768 + X25519 in HPKE,
 * through Tink, which hands it to the platform (`android.crypto.hpke.Hpke`, Conscrypt). Tink
 * offers it from Android 17 only; on the JVM and on older devices it is missing, and the device
 * shares classically (X25519) with a notice.
 *
 * `protokoll` wraps and checks the envelopes ([com.avlreminder.protokoll.Umschlaege]) and keeps
 * the private key on the server ([com.avlreminder.protokoll.XwingSchluessel], Weg A); this object
 * only supplies the algorithm. Checked on the emulator (API 37 and 34) and against test vectors
 * from Go (`TinkXwingTest`, `tools/xwing-vektoren`).
 */
object TinkXwing : XwingPlattform {
    /** Android 17: below, Tink's path through the platform is not documented (Frage 5). */
    const val MIN_SDK = 37

    /**
     * X-Wing, HKDF-SHA256 and ChaCha20-Poly1305 like the classical envelope, with Tink's prefix
     * (key ID in front of the ciphertext) like every keyset in `protokoll`.
     */
    val PARAMETERS: HpkeParameters = HpkeParameters.builder()
        .setKemId(HpkeParameters.KemId.X_WING)
        .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
        .setAeadId(HpkeParameters.AeadId.CHACHA20_POLY1305)
        .setVariant(HpkeParameters.Variant.TINK)
        .build()

    private val config: Configuration = TinkConfig2026.get()

    /**
     * Whether this device can use X-Wing: Android 17 or newer, and a trial run with a fresh key
     * works.
     *
     * KRITISCH: Neither alone is enough (anforderungen B3-9: "Läuft X-Wing nicht, gilt das Gerät
     * als älteres Gerät"). A device that says it can but cannot would offer an X-Wing key to its
     * contacts and could not open what they wrap for it; below Android 17 the platform path is
     * undocumented even where it happens to run.
     */
    fun available(): Boolean = available(Build.VERSION.SDK_INT, ::trial)

    /** [available] with the SDK level and the trial run given, for the tests. */
    internal fun available(sdk: Int, trial: () -> Boolean): Boolean = sdk >= MIN_SDK && trial()

    /** Generates a key and wraps and unwraps with it; false wherever that fails. */
    internal fun trial(): Boolean = try {
        val own = laden(erzeugen())
        own.entpacken(own.verpacken(own.oeffentlich, TRIAL, TRIAL_INFO), TRIAL_INFO).contentEquals(TRIAL)
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: RuntimeException) {
        // Platform or provider failing in another way (ProviderException, IllegalStateException):
        // this device cannot use it either.
        false
    }

    /** @throws GeneralSecurityException where the platform has no X-Wing. */
    override fun erzeugen(): ByteArray =
        TinkProtoKeysetFormat.serializeKeyset(KeysetHandle.generateNew(PARAMETERS, config), InsecureSecretKeyAccess.get(), config)

    /**
     * KRITISCH: Only a keyset with exactly one X-Wing key in [PARAMETERS]. The key comes from the
     * server (encrypted with the vault key, so only an own device could have put another there);
     * a classical key here would wrap envelopes marked X-Wing without post-quantum protection.
     */
    override fun laden(privat: ByteArray): XwingVerfahren {
        val handle = TinkProtoKeysetFormat.parseKeyset(privat, InsecureSecretKeyAccess.get(), config)
        if (onlyKey(handle) !is HpkePrivateKey) throw GeneralSecurityException("Kein privater X-Wing-Schlüssel")
        return Verfahren(handle)
    }

    /** The single key of [handle], if it has [PARAMETERS]. */
    private fun onlyKey(handle: KeysetHandle): Key {
        if (handle.size() != 1) throw GeneralSecurityException("X-Wing-Keyset mit ${handle.size()} Schlüsseln")
        val key = handle.primary.key
        if (key.parameters != PARAMETERS) throw GeneralSecurityException("Kein X-Wing-Schlüssel: ${key.parameters}")
        return key
    }

    private class Verfahren(private val privat: KeysetHandle) : XwingVerfahren {
        override val oeffentlich: ByteArray =
            TinkProtoKeysetFormat.serializeKeysetWithoutSecret(privat.publicKeysetHandle, config)

        /**
         * KRITISCH: [oeffentlich] comes from a contact's bundle. Signed by the contact, but still
         * only an X-Wing key in [PARAMETERS] is accepted: an envelope marked X-Wing must be X-Wing.
         * A keyset with a secret part Tink refuses already when parsing.
         */
        override fun verpacken(oeffentlich: ByteArray, klartext: ByteArray, info: ByteArray): ByteArray {
            val handle = TinkProtoKeysetFormat.parseKeysetWithoutSecret(oeffentlich, config)
            onlyKey(handle)
            return handle.getPrimitive(config, HybridEncrypt::class.java).encrypt(klartext, info)
        }

        override fun entpacken(chiffrat: ByteArray, info: ByteArray): ByteArray =
            privat.getPrimitive(config, HybridDecrypt::class.java).decrypt(chiffrat, info)
    }

    private val TRIAL = "avlreminder: X-Wing-Probe".toByteArray()
    private val TRIAL_INFO = "avlreminder/xwing-probe/v1\n".toByteArray()
}
