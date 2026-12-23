package com.avlreminder.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import com.avlreminder.core.rules.SharedChange
import com.avlreminder.core.rules.SharedDone
import com.avlreminder.core.rules.SharedItem
import com.avlreminder.core.rules.SharedReminder
import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.EigenesFeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.ElementHinzugefuegt
import com.avlreminder.protokoll.inhalt.v1.FeldGesetzt
import com.google.protobuf.ByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * KRITISCH (backend E-B3e-9): the values of a share as they are written down for both sides
 * (`proto/testvektoren/geteilte-werte.json`). The other phone may have another version of the app:
 * if this turns red, the two would no longer understand each other. Change the code, not the file.
 */
@RunWith(AndroidJUnit4::class)
class ShareVectorsTest {
    private val termin = Termin.Slot(LocalDate.of(2026, 12, 22), 2)
    private val point = "0123456789abcdef0123456789abcdef"

    private val expected = mapOf(
        "Titel" to SharedChange.Title("Bad putzen"),
        "Warum" to SharedChange.Why("Besuch kommt"),
        "kein Warum" to SharedChange.Why(null),
        "täglich, der erste Termin des Tages ist schon erledigt" to
            SharedChange.Takt(Schedule.Daily(listOf(LocalTime.of(8, 0), LocalTime.of(20, 30))), from = termin),
        "Wochentage" to SharedChange.Takt(
            Schedule.Weekdays(LocalTime.of(7, 5), setOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY)), from = Termin.Slot(LocalDate.of(2026, 12, 27)),
        ),
        "einmal, zum dritten Mal angesetzt" to SharedChange.Takt(Schedule.Once(LocalDateTime.of(2026, 12, 22, 18, 0)), Termin.Round(3)),
        "nach Erledigung" to SharedChange.Takt(
            Schedule.AfterDone(14, LocalTime.of(9, 0), LocalDate.of(2026, 12, 24)), from = Termin.Slot(LocalDate.of(2026, 12, 24)),
        ),
        "Frist" to SharedChange.Takt(
            Schedule.Deadline(LocalDateTime.of(2026, 12, 31, 12, 0), setOf(DayOfWeek.TUESDAY, DayOfWeek.SATURDAY), LocalTime.of(16, 0), LocalTime.of(20, 0), 45),
            Termin.Round(1),
        ),
        "Punkt der Checkliste an zweiter Stelle" to SharedChange.Item(SharedItem(point, "Spiegel"), 1),
        "erledigt" to SharedChange.Done(termin, SharedDone(Instant.parse("2026-12-22T19:35:00Z"))),
        "nur das Minimum" to SharedChange.Done(Termin.Round(3), SharedDone(Instant.parse("2026-12-22T17:05:30.250Z"), minimum = true)),
        "Erledigt zurückgenommen" to SharedChange.NotDone(termin),
        "Punkt abgehakt" to SharedChange.ItemDone(termin, point, Instant.parse("2026-12-22T19:30:00Z")),
        "Haken zurückgenommen" to SharedChange.ItemNotDone(termin, point),
    )

    private val vectors: Map<String, JSONObject> = JSONObject(File(System.getProperty("geteilte.werte")!!).readText()).getJSONArray("werte")
        .let { a -> List(a.length()) { a.getJSONObject(it) } }.associateBy { it.getString("name") }

    @Test
    fun everyVectorIsKnownHere() = assertEquals(expected.keys, vectors.keys)

    @Test
    fun valuesAreWrittenAsInTheVectors() {
        for ((name, change) in expected) {
            val a = ShareCodec.operations(listOf(change), null) { _, _ -> error("nothing to remove") }.single().single()
            val (where, value) = when (a.artCase) {
                Aenderung.ArtCase.FELD_GESETZT -> listOf("feld", a.feldGesetzt.pfad) to a.feldGesetzt.wert
                Aenderung.ArtCase.EIGENES_FELD_GESETZT -> listOf("eigenes_feld", a.eigenesFeldGesetzt.pfad) to a.eigenesFeldGesetzt.wert
                Aenderung.ArtCase.ELEMENT_HINZUGEFUEGT -> listOf("element", a.elementHinzugefuegt.liste, a.elementHinzugefuegt.elementId) to a.elementHinzugefuegt.wert
                else -> error("${a.artCase}")
            }
            val v = vectors.getValue(name)
            assertEquals(name, listOfNotNull(v.getString("art"), v.text("pfad"), v.text("liste"), v.text("element_id")), where)
            assertEquals(name, v.optJSONObject("wert")?.let(::plain), if (value.isEmpty) null else plain(JSONObject(value.toStringUtf8())))
        }
    }

    @Test
    fun theVectorsAreReadAsWhatTheyMean() {
        val nothing = SharedReminder("", null, Schedule.OnArrival)
        for ((name, v) in vectors) {
            val value = v.optJSONObject("wert")?.let { ByteString.copyFromUtf8(it.toString()) } ?: ByteString.EMPTY
            val a = Aenderung.newBuilder()
            when (v.getString("art")) {
                "feld" -> a.setFeldGesetzt(FeldGesetzt.newBuilder().setPfad(v.getString("pfad")).setWert(value))
                "eigenes_feld" -> a.setEigenesFeldGesetzt(EigenesFeldGesetzt.newBuilder().setPfad(v.getString("pfad")).setWert(value))
                "element" -> a.setElementHinzugefuegt(ElementHinzugefuegt.newBuilder().setListe(v.getString("liste")).setElementId(v.getString("element_id")).setWert(value))
            }
            assertEquals(name, listOf(expected[name]), ShareCodec.changes(listOf(a.build()), nothing))
        }
    }

    private fun JSONObject.text(key: String) = if (has(key)) getString(key) else null

    /** As Kotlin values, so that the order of the keys does not matter. */
    private fun plain(value: Any): Any = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
        is JSONArray -> List(value.length()) { plain(value.get(it)) }
        else -> value
    }
}
