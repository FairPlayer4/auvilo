package com.avlreminder.cloud

import com.avlreminder.protokoll.EigeneOperation
import com.avlreminder.protokoll.EigeneOperationenAblage
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * What this device remembers of the log of each share (backend B3-5, E-B3e-6): its own last
 * operation and the highest number it has read. In
 * `filesDir/backend/freigaben.json` next to the keys, so that resetting deletes it as well:
 *
 *   {"account": "<kontoId>", "last": {"<share>": {"number": 3, "operation": "<id>"}}, "seen": {"<share>": 7}}
 *
 * KRITISCH: With it the device notices when the server leaves out what it sent or showed before. It must not go into
 * the backup: a restored older state would make the server look dishonest. A file of another account
 * or a damaged one counts as "nothing sent yet", like on a new device.
 */
class OwnOperationsFile(private val dir: File, private val account: String) : EigeneOperationenAblage {
    private val file get() = File(dir, NAME)

    override fun laden(freigabeId: String): EigeneOperation? = runCatching {
        read().optJSONObject(LAST)?.optJSONObject(freigabeId)?.let { EigeneOperation(it.getLong("number"), it.getString("operation")) }
    }.getOrNull()

    override fun speichern(freigabeId: String, letzte: EigeneOperation) {
        put(LAST, freigabeId, JSONObject().put("number", letzte.nummer).put("operation", letzte.operationId))
    }

    override fun gesehen(freigabeId: String): Long = read().optJSONObject(SEEN)?.optLong(freigabeId) ?: 0

    override fun gesehenSpeichern(freigabeId: String, nummer: Long) = put(SEEN, freigabeId, nummer)

    /** Changes one value and keeps all others, those of the other kind as well. */
    private fun put(kind: String, share: String, value: Any) {
        val all = read()
        all.put(kind, (all.optJSONObject(kind) ?: JSONObject()).put(share, value))
        dir.mkdirs()
        val tmp = File(dir, "$NAME.tmp")
        tmp.writeText(all.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun read(): JSONObject = runCatching {
        if (file.exists()) JSONObject(file.readText()).takeIf { it.getString("account") == account } else null
    }.getOrNull() ?: JSONObject().put("account", account)

    companion object {
        const val NAME = "freigaben.json"
        private const val LAST = "last"
        private const val SEEN = "seen"
    }
}
