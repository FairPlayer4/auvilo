package com.avlreminder.cloud

import com.avlreminder.protokoll.Logstand
import com.avlreminder.protokoll.LogstandAblage
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * How far this device has checked the device log of an account (backend E-B3-2), in
 * `filesDir/backend/geraetelog.json` next to the keys, so that resetting deletes it as well:
 *
 *   {"account": "<kontoId>", "number": 3, "hash": "<hex>"}
 *
 * KRITISCH: With it the server cannot hide entries this device has seen (`LogRueckschritt`). A
 * file of another account or a damaged one counts as "nothing seen": the log is then trusted as
 * the server sends it, like on a new device. Saving null (no entry yet) deletes it.
 */
class LogstandFile(private val dir: File, private val account: String) : LogstandAblage {
    private val file get() = File(dir, NAME)

    override fun laden(): Logstand? {
        if (!file.exists()) return null
        return runCatching {
            val o = JSONObject(file.readText())
            if (o.getString("account") != account) return null
            Logstand(o.getLong("number"), o.getString("hash"))
        }.getOrNull()
    }

    override fun speichern(stand: Logstand?) {
        if (stand == null) {
            file.delete()
            return
        }
        val o = JSONObject().put("account", account).put("number", stand.nummer).put("hash", stand.hash)
        dir.mkdirs()
        val tmp = File(dir, "$NAME.tmp")
        tmp.writeText(o.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val NAME = "geraetelog.json"
    }
}
