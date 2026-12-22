package com.avlreminder.cloud

import com.avlreminder.protokoll.BuendelVersionVeraltet
import com.avlreminder.protokoll.EigeneOperation
import com.avlreminder.protokoll.EigeneOperationenAblage
import com.avlreminder.protokoll.FreigabeNichtGefunden
import com.avlreminder.protokoll.FreigabeStand
import com.avlreminder.protokoll.FreigabenServer
import com.avlreminder.protokoll.GeraeteLogServer
import com.avlreminder.protokoll.LogNummerVergeben
import com.avlreminder.protokoll.Logstand
import com.avlreminder.protokoll.LogstandAblage
import com.avlreminder.protokoll.NeueOperation
import com.avlreminder.protokoll.PersonenServer
import com.avlreminder.protokoll.ServerOperation
import com.avlreminder.protokoll.XwingPlattform
import com.avlreminder.protokoll.XwingSchluesselServer
import com.avlreminder.protokoll.XwingSchluesselVorhanden
import com.avlreminder.protokoll.XwingVerfahren
import com.avlreminder.schnittstelle.v1.Buendel
import com.avlreminder.schnittstelle.v1.BuendelInhalt
import com.avlreminder.schnittstelle.v1.GeraeteLogArt
import com.avlreminder.schnittstelle.v1.GeraeteLogEintrag
import com.avlreminder.schnittstelle.v1.GeraeteLogInhalt
import com.avlreminder.schnittstelle.v1.Umschlag
import com.avlreminder.schnittstelle.v1.UmschlagInhalt
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.config.TinkConfig2026
import com.google.crypto.tink.hybrid.HpkeParameters

/*
 * The servers of sharing (backend B3) for the app's tests, like the test doubles in `protokoll`:
 * they keep what the real server keeps and refuse what it refuses. The flows themselves are tested
 * there (IdentitaetTest, KontakteTest, GeraetelogTest).
 */

/** The signed device log of one account: appends only with the next number. */
class FakeDeviceLog : GeraeteLogServer {
    val entries = mutableListOf<GeraeteLogEintrag>()

    /** Thrown by the next call, then cleared. */
    var error: Throwable? = null

    override suspend fun anhaengen(eintrag: GeraeteLogEintrag) {
        error?.let { error = null; throw it }
        val number = GeraeteLogInhalt.parseFrom(eintrag.inhalt).nummer
        if (number != entries.size + 1L) throw LogNummerVergeben()
        entries += eintrag
    }

    override suspend fun holen(ab: Long): List<GeraeteLogEintrag> {
        error?.let { error = null; throw it }
        return entries.drop((ab - 1).toInt()).take(100)
    }

    /** Device and kind of each entry, in order. */
    fun kinds(): List<Pair<String, GeraeteLogArt>> = entries.map { e ->
        GeraeteLogInhalt.parseFrom(e.inhalt).let { it.geraetId to it.art }
    }
}

/** The bundles of all accounts: a new one needs a higher version. */
class FakePeople : PersonenServer {
    val bundles = mutableMapOf<String, Buendel>()
    var fetched = 0

    override suspend fun buendelHolen(kontoId: String): Buendel? {
        fetched++
        return bundles[kontoId]
    }

    override suspend fun buendelVeroeffentlichen(buendel: Buendel) {
        val content = BuendelInhalt.parseFrom(buendel.inhalt)
        val old = bundles[content.kontoId]?.let { BuendelInhalt.parseFrom(it.inhalt).version } ?: 0
        if (content.version <= old) throw BuendelVersionVeraltet()
        bundles[content.kontoId] = buendel
    }

    /** Whether the bundle of [account] offers an X-Wing key. */
    fun offersXwing(account: String): Boolean = !BuendelInhalt.parseFrom(bundles.getValue(account).inhalt).verpackenXwing.isEmpty
}

/** The place of the account's X-Wing key: only once. */
class FakeXwingKeys : XwingSchluesselServer {
    var stored: ByteArray? = null

    override suspend fun holen() = stored?.copyOf()

    override suspend fun ablegen(chiffrat: ByteArray) {
        if (stored != null) throw XwingSchluesselVorhanden()
        stored = chiffrat.copyOf()
    }
}

/** The checked state of the device log in memory, like `LogstandFile`. */
class MemoryLogstand : LogstandAblage {
    var stand: Logstand? = null

    override fun laden() = stand

    override fun speichern(stand: Logstand?) {
        this.stand = stand
    }
}

/**
 * Stands in for X-Wing, which Tink offers only on Android 17: HPKE with P-256 (like `ErsatzXwing`
 * in `protokoll`). Real X-Wing runs on the emulator (TinkXwingGeraetTest).
 */
class FakeXwing : XwingPlattform {
    var created = 0

    override fun erzeugen(): ByteArray {
        created++
        val handle = KeysetHandle.generateNew(PARAMETERS, CONFIG)
        return TinkProtoKeysetFormat.serializeKeyset(handle, InsecureSecretKeyAccess.get(), CONFIG)
    }

    override fun laden(privat: ByteArray): XwingVerfahren {
        val handle = TinkProtoKeysetFormat.parseKeyset(privat, InsecureSecretKeyAccess.get(), CONFIG)
        return object : XwingVerfahren {
            override val oeffentlich: ByteArray = TinkProtoKeysetFormat.serializeKeysetWithoutSecret(handle.publicKeysetHandle, CONFIG)

            override fun verpacken(oeffentlich: ByteArray, klartext: ByteArray, info: ByteArray): ByteArray =
                TinkProtoKeysetFormat.parseKeysetWithoutSecret(oeffentlich, CONFIG).getPrimitive(CONFIG, HybridEncrypt::class.java).encrypt(klartext, info)

            override fun entpacken(chiffrat: ByteArray, info: ByteArray): ByteArray =
                handle.getPrimitive(CONFIG, HybridDecrypt::class.java).decrypt(chiffrat, info)
        }
    }

    private companion object {
        val CONFIG = TinkConfig2026.get()
        val PARAMETERS: HpkeParameters = HpkeParameters.builder()
            .setKemId(HpkeParameters.KemId.DHKEM_P256_HKDF_SHA256)
            .setKdfId(HpkeParameters.KdfId.HKDF_SHA256)
            .setAeadId(HpkeParameters.AeadId.AES_256_GCM)
            .setVariant(HpkeParameters.Variant.TINK)
            .build()
    }
}

/**
 * The shares of all accounts, with the rules of the server (backend `dienst/teilen.go`) as far as
 * the phone notices them: only members, an envelope for each, a log with running numbers.
 * [of] is the server as one account sees it.
 */
class FakeShareServer {
    class Share(val members: List<String>, val envelopes: List<Umschlag>, var log: List<ServerOperation> = emptyList())

    val shares = linkedMapOf<String, Share>()

    /** Every request, in order: account and method. */
    val requests = mutableListOf<Pair<String, String>>()

    /** Thrown by every call while set (no network), or only by [failing]. */
    var error: Throwable? = null
    var failing: String? = null

    fun of(account: String): FreigabenServer = object : FreigabenServer {
        private fun called(method: String) {
            requests += account to method
            if (failing == null || failing == method) error?.let { throw it }
        }

        private fun share(id: String) = shares[id]?.takeIf { account in it.members } ?: throw FreigabeNichtGefunden(id)

        private fun append(share: Share, op: NeueOperation): Long {
            check(op.chiffrat.size <= 16 shl 10) { "operation too large: ${op.chiffrat.size}" }
            val number = (share.log.maxOfOrNull { it.nummer } ?: 0) + 1
            share.log += ServerOperation(number, op.operationId, account, op.chiffrat)
            return number
        }

        override suspend fun anlegen(freigabeId: String, mitglieder: List<String>, umschlaege: List<Umschlag>, erste: NeueOperation) {
            called("anlegen")
            check(freigabeId !in shares && mitglieder.first() == account)
            shares[freigabeId] = Share(mitglieder, umschlaege).also { append(it, erste) }
        }

        override suspend fun auflisten(): List<FreigabeStand> {
            called("auflisten")
            return shares.filter { account in it.value.members }.map { (id, s) -> FreigabeStand(id, s.members, s.log.maxOf { it.nummer }) }
        }

        override suspend fun mitgliedHinzufuegen(freigabeId: String, kontoId: String, umschlag: Umschlag, operation: NeueOperation) = error("B4")
        override suspend fun umschlagAblegen(freigabeId: String, umschlag: Umschlag) = error("B4")

        override suspend fun umschlaegeHolen(freigabeId: String): List<Umschlag> {
            called("umschlaegeHolen")
            return share(freigabeId).envelopes.filter { UmschlagInhalt.parseFrom(it.inhalt).empfaenger == account }
        }

        override suspend fun anhaengen(freigabeId: String, operation: NeueOperation): Long {
            called("anhaengen")
            return append(share(freigabeId), operation)
        }

        override suspend fun operationenHolen(freigabeId: String, ab: Long): List<ServerOperation> {
            called("operationenHolen")
            return share(freigabeId).log.filter { it.nummer >= ab }.take(100)
        }
    }
}

/** The last own operations in memory, like `OwnOperationsFile`. */
class MemoryOwnOperations : EigeneOperationenAblage {
    val last = mutableMapOf<String, EigeneOperation>()

    override fun laden(freigabeId: String) = last[freigabeId]

    override fun speichern(freigabeId: String, letzte: EigeneOperation) {
        last[freigabeId] = letzte
    }
}
