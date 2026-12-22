package com.avlreminder.cloud

import com.avlreminder.protokoll.EigeneOperation
import com.avlreminder.protokoll.EigeneOperationenAblage
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The last operation of this device in each share (backend B3-5), in
 * `filesDir/backend/freigaben.json` next to the keys, so that resetting deletes it as well:
 *
 *   {"account": "<kontoId>", "last": {"<share>": {"number": 3, "operation": "<id>"}}}
 *
 * KRITISCH: With it the device notices when the server leaves out what it sent. It must not go into
 * the backup: a restored older state would make the server look dishonest. A file of another account
 * or a damaged one counts as "nothing sent yet", like on a new device.
 */
class OwnOperationsFile(private val dir: File, private val account: String) : EigeneOperationenAblage {
    private val file get() = File(dir, NAME)

    override fun laden(freigabeId: String): EigeneOperation? = runCatching {
        read()?.optJSONObject(freigabeId)?.let { EigeneOperation(it.getLong("number"), it.getString("operation")) }
    }.getOrNull()

    override fun speichern(freigabeId: String, letzte: EigeneOperation) {
        val last = read() ?: JSONObject()
        last.put(freigabeId, JSONObject().put("number", letzte.nummer).put("operation", letzte.operationId))
        dir.mkdirs()
        val tmp = File(dir, "$NAME.tmp")
        tmp.writeText(JSONObject().put("account", account).put("last", last).toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun read(): JSONObject? = runCatching {
        if (!file.exists()) return null
        JSONObject(file.readText()).takeIf { it.getString("account") == account }?.getJSONObject("last")
    }.getOrNull()

    companion object {
        const val NAME = "freigaben.json"
    }
}
