package com.avlreminder.cloud

import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import com.avlreminder.core.rules.Shared
import com.avlreminder.core.rules.SharedChange
import com.avlreminder.core.rules.SharedDone
import com.avlreminder.core.rules.SharedItem
import com.avlreminder.core.rules.SharedReminder
import com.avlreminder.core.rules.SharedRemote
import com.avlreminder.core.rules.Validation
import com.avlreminder.protokoll.Freigabeinhalt
import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.EigenesFeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.ElementHinzugefuegt
import com.avlreminder.protokoll.inhalt.v1.FeldGesetzt
import com.google.protobuf.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * The shared part of a reminder as the values of a share (design.md 18; backend E-B3-7, whose
 * values are bytes only the app reads): small JSON with a version, so that later fields need no
 * new format. Common fields `titel`, `warum`, `takt` and the list `punkte`; fields of each person
 * `erledigt/<termin>` and `haken/<termin>/<punkt>` (backend E-B3e-1). [Termin] is the name.
 *
 * KRITISCH: What comes in was written by another person's phone. Every value is read on its own,
 * cut to its longest length, and what does not fit is passed over: nobody can stop the comparison
 * or the app with a strange value.
 */
object ShareCodec {
    const val MAX_TITLE = 200
    const val MAX_WHY = 2000

    /** At most so many bytes of changes in one operation; the server takes 16 KiB encrypted. */
    const val MAX_OPERATION = 8 shl 10

    /** The own ids are 32 digits. */
    private const val MAX_ID = 64
    private const val VERSION = 1
    private const val TITLE = "titel"
    private const val WHY = "warum"
    private const val TAKT = "takt"
    private const val ITEMS = "punkte"
    private const val DONE = "erledigt/"
    private const val ITEMS_DONE = "haken/"
    private const val ROUND = "runde"
    private const val OPEN = "offen"

    // --- Sending ------------------------------------------------------------------------------

    /**
     * [changes] as operations' contents, each small enough. [content]: the share as it is now,
     * only needed to remove a point; [remove] names what it removes (`Freigaben.entfernen`).
     *
     * KRITISCH: "Erledigt" and the ticks are own fields: whatever is sent here, those of the other
     * person stay.
     */
    fun operations(changes: List<SharedChange>, content: Freigabeinhalt?, remove: (list: String, id: String) -> Aenderung): List<List<Aenderung>> {
        fun gone(list: String, id: String) = if (content?.listen?.get(list)?.containsKey(id) == true) remove(list, id) else null
        val all = changes.mapNotNull { c ->
            when (c) {
                is SharedChange.Title -> field(TITLE, text(c.text, MAX_TITLE))
                is SharedChange.Why -> field(WHY, c.text?.takeIf { it.isNotBlank() }?.let { text(it, MAX_WHY) })
                is SharedChange.Takt -> field(TAKT, takt(c.schedule, c.round, c.from))
                is SharedChange.Item -> element(ITEMS, c.item.id, text(c.item.title, MAX_TITLE).put("pos", c.position))
                is SharedChange.ItemGone -> gone(ITEMS, c.id)
                is SharedChange.Done -> own(DONE + c.termin, done(c.done))
                is SharedChange.NotDone -> own(DONE + c.termin, null)
                is SharedChange.ItemDone -> own("$ITEMS_DONE${c.termin}/${c.id}", json().put("am", c.at.toString()))
                is SharedChange.ItemNotDone -> own("$ITEMS_DONE${c.termin}/${c.id}", null)
            }
        }
        val chunks = mutableListOf<MutableList<Aenderung>>()
        var size = 0
        for (a in all) {
            if (chunks.isEmpty() || size + a.serializedSize > MAX_OPERATION) {
                chunks += mutableListOf<Aenderung>()
                size = 0
            }
            chunks.last() += a
            size += a.serializedSize
        }
        return chunks
    }

    private fun json() = JSONObject().put("v", VERSION)
    private fun text(text: String, max: Int) = json().put("text", text.cut(max))
    private fun bytes(o: JSONObject?) = o?.let { ByteString.copyFromUtf8(it.toString()) } ?: ByteString.EMPTY

    /** Null empties the field. */
    private fun field(path: String, value: JSONObject?): Aenderung =
        Aenderung.newBuilder().setFeldGesetzt(FeldGesetzt.newBuilder().setPfad(path).setWert(bytes(value))).build()

    /** As [field], but each person has their own value under the path. */
    private fun own(path: String, value: JSONObject?): Aenderung =
        Aenderung.newBuilder().setEigenesFeldGesetzt(EigenesFeldGesetzt.newBuilder().setPfad(path).setWert(bytes(value))).build()

    private fun element(list: String, id: String, value: JSONObject): Aenderung =
        Aenderung.newBuilder().setElementHinzugefuegt(ElementHinzugefuegt.newBuilder().setListe(list).setElementId(id).setWert(bytes(value))).build()

    // --- Reading ------------------------------------------------------------------------------

    /**
     * What the operations of this phone in the log say it sent (backend E-B3e-4), the reverse of
     * [operations]. [local] is what is here: a text sent cut counts as the own long one.
     */
    fun changes(sent: List<Aenderung>, local: SharedReminder): List<SharedChange> = sent.mapNotNull { a ->
        fun full(text: String, own: String?, max: Int) = if (own?.cut(max) == text) own else text
        when (a.artCase) {
            Aenderung.ArtCase.FELD_GESETZT -> a.feldGesetzt.let { f ->
                val value = f.wert.toByteArray()
                when (f.pfad) {
                    TITLE -> parse(value) { readText(it, MAX_TITLE) }?.let { SharedChange.Title(full(it, local.title, MAX_TITLE)) }
                    WHY -> if (value.isEmpty()) SharedChange.Why(null) else parse(value) { readText(it, MAX_WHY) }?.let { SharedChange.Why(full(it, local.why, MAX_WHY)) }
                    TAKT -> parse(value, ::readTakt)
                    else -> null
                }
            }
            Aenderung.ArtCase.ELEMENT_HINZUGEFUEGT -> a.elementHinzugefuegt.takeIf { it.liste == ITEMS }?.let { e ->
                val own = local.items.firstOrNull { it.id == e.elementId }?.title
                parse(e.wert.toByteArray()) { o -> readText(o, MAX_TITLE)?.let { SharedChange.Item(SharedItem(e.elementId, full(it, own, MAX_TITLE)), o.getInt("pos")) } }
            }
            Aenderung.ArtCase.ELEMENT_ENTFERNT -> a.elementEntfernt.takeIf { it.liste == ITEMS }?.let { SharedChange.ItemGone(it.elementId) }
            Aenderung.ArtCase.EIGENES_FELD_GESETZT -> a.eigenesFeldGesetzt.let { f -> ownChange(f.pfad, f.wert.toByteArray()) }
            else -> null
        }
    }

    private fun ownChange(path: String, value: ByteArray): SharedChange? = when {
        path.startsWith(DONE) -> termin(path.removePrefix(DONE))?.let { t ->
            if (value.isEmpty()) SharedChange.NotDone(t) else parse(value, ::readDone)?.let { SharedChange.Done(t, it) }
        }
        path.startsWith(ITEMS_DONE) -> termin(path.removePrefix(ITEMS_DONE).substringBeforeLast('/'))?.let { t ->
            val id = path.substringAfterLast('/')
            if (value.isEmpty()) SharedChange.ItemNotDone(t, id) else parse(value, ::readTick)?.let { SharedChange.ItemDone(t, id, it) }
        }
        else -> null
    }

    /**
     * The merged content of the share as the engine takes it over. [local] is what is here: a text
     * that is only the cut version of the own one, and a point that cannot be read, stay as they are.
     */
    fun remote(content: Freigabeinhalt, account: String, local: SharedReminder?): SharedRemote {
        val done = mutableMapOf<Termin, SharedDone>()
        val cleared = mutableSetOf<Termin>()
        val ticks = mutableMapOf<Termin, MutableMap<String, Instant>>()
        for ((path, values) in content.eigeneFelder) {
            // KRITISCH: who did it is the signed sender, never something in the path or the value.
            val theirs = values.filterKeys { it != account }.values.map { it.wert }
            if (path.startsWith(DONE)) {
                val termin = termin(path.removePrefix(DONE)) ?: continue
                theirs.firstNotNullOfOrNull { parse(it, ::readDone) }?.let { done[termin] = it }
                if (theirs.isNotEmpty() && theirs.all { it.isEmpty() }) cleared += termin
            } else if (path.startsWith(ITEMS_DONE)) {
                val termin = termin(path.removePrefix(ITEMS_DONE).substringBeforeLast('/')) ?: continue
                val at = theirs.mapNotNull { value -> parse(value, ::readTick) }.minOrNull() ?: continue
                ticks.getOrPut(termin) { mutableMapOf() }[path.substringAfterLast('/')] = at
            }
        }
        val takt = content.felder[TAKT]?.let { parse(it.wert, ::readTakt) }
        val own = local?.items.orEmpty().associateBy { it.id }
        val items = content.listen[ITEMS].orEmpty().filterKeys { it.length <= MAX_ID }.mapNotNull { (id, e) ->
            val read = parse(e.wert) { o -> readText(o, MAX_TITLE)?.let { it to o.getInt("pos") } }
            val here = own[id]
            when {
                read != null -> Triple(read.second, id, if (here != null && here.title.cut(MAX_TITLE) == read.first) here.title else read.first)
                here != null -> Triple(local!!.items.indexOf(here), id, here.title)
                else -> null
            }
        }
        return SharedRemote(
            title = content.felder[TITLE]?.let { f -> parse(f.wert) { readText(it, MAX_TITLE) } }?.takeIf { it != local?.title?.cut(MAX_TITLE) },
            why = content.felder[WHY]?.let { f -> if (f.wert.isEmpty()) "" else parse(f.wert) { readText(it, MAX_WHY) } }
                ?.takeIf { it != local?.why?.cut(MAX_WHY) },
            schedule = takt?.schedule,
            items = items.sortedWith(compareBy({ it.first }, { it.second })).take(Validation.MAX_ITEMS).map { SharedItem(it.second, it.third) },
            done = done, cleared = cleared, itemsDone = ticks, round = takt?.round, from = takt?.from,
        )
    }

    /** Null for what cannot be read, also of a later version. */
    private fun <T> parse(value: ByteArray, read: (JSONObject) -> T?): T? = runCatching {
        JSONObject(value.decodeToString()).takeIf { it.getInt("v") == VERSION }?.let(read)
    }.getOrNull()

    private fun readText(o: JSONObject, max: Int): String? = o.getString("text").cut(max).takeIf { it.isNotBlank() }

    /** Only in the exact form this app writes, so that one termin never has two names. */
    private fun termin(text: String): Termin? = Termin.parse(text)?.takeIf {
        when (it) {
            is Termin.Slot -> it.day.year in YEARS && it.number <= MAX_NUMBER
            is Termin.Round -> it.number <= MAX_NUMBER
        }
    }

    /** Far more than a day or a reminder ever gets; the next number must still fit. */
    private const val MAX_NUMBER = 100_000

    // KRITISCH: a date far outside any calendar would pass the reading and then crash the planning of
    // the alarms, at every start again.
    private val YEARS = 2000..2200
    private fun dateTime(text: String): LocalDateTime = LocalDateTime.parse(text).also { require(it.year in YEARS) }
    private fun date(text: String): LocalDate = LocalDate.parse(text).also { require(it.year in YEARS) }
    private fun instant(text: String): Instant = Instant.parse(text).also { require(it.atOffset(ZoneOffset.UTC).year in YEARS) }

    /** Not in the middle of an emoji. */
    private fun String.cut(max: Int): String =
        if (length <= max) this else take(if (this[max - 1].isHighSurrogate()) max - 1 else max)

    // --- Values -------------------------------------------------------------------------------

    private fun done(d: SharedDone) = json().put("am", d.at.toString()).put("wie", if (d.minimum) "minimum" else "fertig")
    private fun readDone(o: JSONObject) = SharedDone(instant(o.getString("am")), minimum = o.getString("wie") == "minimum")

    private fun readTick(o: JSONObject) = instant(o.getString("am"))

    private fun times(times: List<LocalTime>) = JSONArray(times.map { it.toString() })
    private fun days(days: Set<DayOfWeek>) = JSONArray(days.map { it.value }.sorted())

    private fun takt(s: Schedule, round: Termin.Round?, from: Termin.Slot? = null): JSONObject =
        schedule(s).apply { if (s is Schedule.Once || s is Schedule.Deadline) put(ROUND, round?.number ?: 1) else put(OPEN, from?.toString()) }

    /** The schedule with its round (a one-off or a deadline) or the termin that was open over there. */
    private fun readTakt(o: JSONObject): SharedChange.Takt? {
        val s = readSchedule(o) ?: return null
        val once = s is Schedule.Once || s is Schedule.Deadline
        return if (once) SharedChange.Takt(s, Termin.Round(o.getInt(ROUND).also { require(it in 1..MAX_NUMBER) }))
        else SharedChange.Takt(s, from = termin(o.optString(OPEN)) as? Termin.Slot)
    }

    private fun schedule(s: Schedule): JSONObject = when (s) {
        is Schedule.Daily -> json().put("art", "taeglich").put("zeiten", times(s.times))
        is Schedule.Weekdays -> json().put("art", "wochentage").put("zeiten", times(s.times)).put("tage", days(s.days))
        is Schedule.Once -> json().put("art", "einmal").put("am", s.at.toString())
        is Schedule.AfterDone -> json().put("art", "nach_erledigung").put("tage", s.intervalDays).put("zeit", s.time.toString()).put("ab", s.firstOn?.toString())
        is Schedule.Deadline -> json().put("art", "frist").put("bis", s.due.toString()).put("tage", days(s.days))
            .put("von", s.from.toString()).put("ende", s.until.toString()).put("alle", s.intervalMinutes)
        // KRITISCH: a place never leaves the phone (E-B3d-1); Shared.problem keeps it from getting here.
        Schedule.OnArrival -> error("Takt mit Ort lässt sich nicht teilen")
        is Schedule.DayGoal -> error(Shared.DAY_GOAL)
    }

    private fun readSchedule(o: JSONObject): Schedule? {
        fun times() = o.getJSONArray("zeiten").let { a -> List(a.length()) { LocalTime.parse(a.getString(it)) } }.also { require(it.size <= Validation.MAX_TIMES) }
        fun days() = o.getJSONArray("tage").let { a -> List(a.length()) { DayOfWeek.of(a.getInt(it)) } }.toSet()
        return when (o.getString("art")) {
            "taeglich" -> Schedule.Daily(times())
            "wochentage" -> Schedule.Weekdays(times(), days())
            "einmal" -> Schedule.Once(dateTime(o.getString("am")))
            "nach_erledigung" -> Schedule.AfterDone(
                o.getInt("tage").also { require(it <= MAX_INTERVAL_DAYS) }, LocalTime.parse(o.getString("zeit")),
                o.optString("ab").takeIf { it.isNotEmpty() }?.let(::date),
            )
            "frist" -> Schedule.Deadline(
                dateTime(o.getString("bis")), days(), LocalTime.parse(o.getString("von")), LocalTime.parse(o.getString("ende")), o.getInt("alle"),
            )
            else -> null
        }
    }

    /** Ten years; more is no reminder but a broken value (dates would leave their range). */
    private const val MAX_INTERVAL_DAYS = 3660

    // --- What both phones agree on (share.base) -------------------------------------------------

    fun write(s: SharedReminder): String = json()
        .put(TITLE, s.title).put(WHY, s.why)
        .put(TAKT, if (s.schedule == Schedule.OnArrival) null else takt(s.schedule, s.round))
        .put(ITEMS, JSONArray(s.items.map { JSONObject().put("id", it.id).put("text", it.title) }))
        .put("erledigt", JSONObject().apply { s.done.forEach { (t, d) -> put(t.toString(), done(d)) } })
        .put("abgehakt", JSONObject().apply {
            s.itemsDone.forEach { (t, items) -> put(t.toString(), JSONObject().apply { items.forEach { (id, at) -> put(id, at.toString()) } }) }
        })
        .toString()

    /** Null if it cannot be read: then everything here is sent again, which changes nothing twice. */
    fun read(base: String): SharedReminder? = runCatching {
        val o = JSONObject(base).also { require(it.getInt("v") == VERSION) }
        val items = o.getJSONArray(ITEMS)
        val takt = if (o.has(TAKT)) readTakt(o.getJSONObject(TAKT))!! else SharedChange.Takt(Schedule.OnArrival)
        SharedReminder(
            title = o.getString(TITLE), why = if (o.has(WHY)) o.getString(WHY) else null,
            schedule = takt.schedule, round = takt.round,
            items = List(items.length()) { i -> items.getJSONObject(i).let { SharedItem(it.getString("id"), it.getString("text")) } },
            done = o.getJSONObject("erledigt").entries { d -> readDone(d as JSONObject) }.mapKeys { Termin.parse(it.key)!! },
            itemsDone = o.getJSONObject("abgehakt").entries { e -> (e as JSONObject).entries { Instant.parse(it as String) } }.mapKeys { Termin.parse(it.key)!! },
        )
    }.getOrNull()

    private fun <T> JSONObject.entries(value: (Any) -> T): Map<String, T> = keys().asSequence().associateWith { value(get(it)) }
}
