package com.avlreminder.cloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Termin
import com.avlreminder.core.rules.SharedChange
import com.avlreminder.core.rules.SharedDone
import com.avlreminder.core.rules.SharedItem
import com.avlreminder.core.rules.SharedReminder
import com.avlreminder.core.rules.SharedRemote
import com.avlreminder.protokoll.Freigabeinhalt
import com.avlreminder.protokoll.GeleseneOperation
import com.avlreminder.protokoll.inhalt.v1.Aenderung
import com.avlreminder.protokoll.inhalt.v1.EigenesFeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.ElementEntfernt
import com.avlreminder.protokoll.inhalt.v1.ElementHinzugefuegt
import com.avlreminder.protokoll.inhalt.v1.FeldGesetzt
import com.avlreminder.protokoll.inhalt.v1.OperationInhalt
import com.avlreminder.protokoll.inhalt.v1.Uhr
import com.google.protobuf.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** The values of a share (design.md 18): what goes out comes back, and strange values do no harm. */
@RunWith(AndroidJUnit4::class)
class ShareCodecTest {
    private val termin = Termin.Slot(LocalDate.of(2026, 12, 22), 2)
    private val on = LocalDateTime.parse("2026-12-22T18:00")
    private val at = Instant.parse("2026-12-22T17:05:00Z")
    private var number = 0L

    /** One operation of [sender] in the log, as `Freigaben.oeffnen` hands it over. */
    private fun operation(sender: String, changes: List<Aenderung>): GeleseneOperation {
        number++
        val content = OperationInhalt.newBuilder().setOperationId("op$number").setAbsender(sender)
            .setUhr(Uhr.newBuilder().setMillis(number)).addAllAenderungen(changes).build()
        return GeleseneOperation(number, content, ByteArray(32))
    }

    private fun send(sender: String, vararg changes: SharedChange) =
        ShareCodec.operations(changes.toList(), null) { _, _ -> error("nothing to remove") }.map { operation(sender, it) }

    private fun raw(path: String, value: String) =
        operation("anna", listOf(Aenderung.newBuilder().setFeldGesetzt(FeldGesetzt.newBuilder().setPfad(path).setWert(ByteString.copyFromUtf8(value))).build()))

    private fun rawOwn(path: String, value: String) =
        operation("anna", listOf(Aenderung.newBuilder().setEigenesFeldGesetzt(EigenesFeldGesetzt.newBuilder().setPfad(path).setWert(ByteString.copyFromUtf8(value))).build()))

    private fun rawItem(list: String, id: String, value: String) = operation(
        "anna",
        listOf(Aenderung.newBuilder().setElementHinzugefuegt(ElementHinzugefuegt.newBuilder().setListe(list).setElementId(id).setWert(ByteString.copyFromUtf8(value))).build()),
    )

    private fun read(vararg operations: GeleseneOperation, local: SharedReminder? = null): SharedRemote =
        ShareCodec.remote(Freigabeinhalt.aus(operations.toList()), "kevin", local)

    private val schedules = listOf(
        Schedule.Daily(LocalTime.of(18, 0)),
        Schedule.Daily(listOf(LocalTime.of(8, 0), LocalTime.of(20, 30))),
        Schedule.Weekdays(LocalTime.of(7, 5), setOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY)),
        Schedule.Once(on),
        Schedule.AfterDone(14, LocalTime.of(9, 0)),
        Schedule.AfterDone(3, LocalTime.of(9, 0), LocalDate.of(2026, 12, 24)),
        Schedule.Deadline(on, setOf(DayOfWeek.TUESDAY), LocalTime.of(16, 0), LocalTime.of(20, 0), 45),
    )

    // KRITISCH: every schedule that can be shared arrives as it was, also through the stored base.
    @Test
    fun everyScheduleComesBackAsItWas() {
        for (s in schedules) {
            val round = if (s is Schedule.Once || s is Schedule.Deadline) Termin.Round(3) else null
            val there = read(*send("anna", SharedChange.Takt(s, round)).toTypedArray())
            assertEquals(s to round, there.schedule to there.round)
            for (t in listOf(termin, Termin.Round(3))) {
                val base = SharedReminder("Bad", "sauber", s, listOf(SharedItem("p1", "Spiegel")), mapOf(t to SharedDone(at, true)), mapOf(t to mapOf("p1" to at)), round)
                assertEquals(base, ShareCodec.read(ShareCodec.write(base)))
            }
        }
        val bare = SharedReminder("Bad", null, schedules.first())
        assertEquals(bare, ShareCodec.read(ShareCodec.write(bare)))
    }

    @Test
    fun aBrokenBaseCountsAsNothingSentYet() {
        for (broken in listOf("", "{}", "{\"v\":2}", ShareCodec.write(SharedReminder("Bad", null, schedules.first())).dropLast(5))) {
            assertNull(broken, ShareCodec.read(broken))
        }
    }

    // KRITISCH: who did it is the signed sender: the own completion never comes back as the other's.
    @Test
    fun onlyTheOtherPersonsCompletionsCountAsDone() {
        val other = Termin.Round(2)
        val remote = read(
            *send("kevin", SharedChange.Done(termin, SharedDone(at))).toTypedArray(),
            *send("anna", SharedChange.Done(other, SharedDone(at, minimum = true))).toTypedArray(),
        )
        assertEquals(mapOf(other to SharedDone(at, minimum = true)), remote.done)
        assertTrue(remote.cleared.isEmpty())
    }

    // KRITISCH (backend E-B3e-1): each person has their own "Erledigt" and ticks. Both did it, one
    // takes it back: the other one's stays, whoever came last.
    @Test
    fun takingBackNeverRemovesTheOtherPersonsCompletion() {
        val done = arrayOf(SharedChange.Done(termin, SharedDone(at)), SharedChange.ItemDone(termin, "p1", at))
        val back = arrayOf(SharedChange.NotDone(termin), SharedChange.ItemNotDone(termin, "p1"))
        val mineBack = read(*(send("anna", *done) + send("kevin", *done) + send("kevin", *back)).toTypedArray())
        assertEquals(mapOf(termin to SharedDone(at)), mineBack.done)
        assertEquals(mapOf(termin to mapOf("p1" to at)), mineBack.itemsDone)
        assertTrue(mineBack.cleared.isEmpty())

        val theirsBack = read(*(send("anna", *done) + send("kevin", *done) + send("anna", *back)).toTypedArray())
        assertTrue(theirsBack.done.isEmpty() && theirsBack.itemsDone.isEmpty())
        assertEquals(setOf(termin), theirsBack.cleared)
    }

    // KRITISCH: only an own field says who did it. In a common field anybody could write for both.
    @Test
    fun aCompletionInACommonFieldDoesNotCount() {
        val value = "{\"v\":1,\"am\":\"$at\",\"wie\":\"fertig\"}"
        val remote = read(raw("erledigt/$termin", value), rawItem("haken/$termin", "p1", value), raw("haken/$termin/p1", value))
        assertTrue(remote.done.isEmpty() && remote.itemsDone.isEmpty())
        assertEquals(mapOf(termin to SharedDone(at)), read(rawOwn("erledigt/$termin", value)).done)
    }

    // KRITISCH (backend E-B3e-4): what the log says this phone sent is what it meant to send, also a
    // text that went out cut; otherwise it would be sent again with every comparison.
    @Test
    fun theOwnOperationsInTheLogSayWhatWasSent() {
        val long = SharedReminder("a".repeat(300), "w".repeat(3000), schedules.first(), listOf(SharedItem("p1", "ß".repeat(300))))
        val changes = listOf(
            SharedChange.Title(long.title), SharedChange.Why(long.why), SharedChange.Takt(long.schedule, from = termin), SharedChange.Item(long.items.first(), 0),
            SharedChange.Done(termin, SharedDone(at, minimum = true)), SharedChange.NotDone(Termin.Round(1)),
            SharedChange.ItemDone(termin, "p1", at), SharedChange.ItemNotDone(termin, "p2"), SharedChange.Why(null),
        )
        val sent = ShareCodec.operations(changes, null) { _, _ -> error("nothing to remove") }.flatten()
        assertEquals(changes, ShareCodec.changes(sent, long))
        val gone = Aenderung.newBuilder().setElementEntfernt(ElementEntfernt.newBuilder().setListe("punkte").setElementId("p1")).build()
        assertEquals(listOf(SharedChange.ItemGone("p1")), ShareCodec.changes(listOf(gone), long))
    }

    @Test
    fun aStrangeOpenTerminIsPassedOver() {
        fun takt(open: String) = read(raw("takt", "{\"v\":1,\"art\":\"taeglich\",\"zeiten\":[\"08:00\"],\"offen\":\"$open\"}"))
        assertEquals(termin, takt("$termin").from)
        for (open in listOf("", "gestern", "runde/2", "2026-12-22/02", "9999-12-22/1")) {
            assertNull(open, takt(open).from)
            assertEquals(open, Schedule.Daily(LocalTime.of(8, 0)), takt(open).schedule)
        }
    }

    // KRITISCH: values of another phone, broken or meant to do harm, are passed over one by one;
    // the good ones next to them still count.
    @Test
    fun strangeValuesArePassedOver() {
        val takts = listOf(
            "kein json", "[]", "{\"v\":2,\"art\":\"taeglich\",\"zeiten\":[\"08:00\"]}", "{\"v\":1,\"art\":\"neu\"}",
            "{\"v\":1,\"art\":\"taeglich\",\"zeiten\":[]}", "{\"v\":1,\"art\":\"taeglich\",\"zeiten\":[\"25:00\"]}",
            "{\"v\":1,\"art\":\"wochentage\",\"zeiten\":[\"08:00\"],\"tage\":[8]}",
            // A year far away would crash the planning of the alarms.
            "{\"v\":1,\"art\":\"einmal\",\"runde\":1,\"am\":\"+999999999-01-01T00:00\"}",
            // Without its round, or with one nobody can count on from.
            "{\"v\":1,\"art\":\"einmal\",\"am\":\"2026-12-22T18:00\"}",
            "{\"v\":1,\"art\":\"einmal\",\"runde\":0,\"am\":\"2026-12-22T18:00\"}",
            "{\"v\":1,\"art\":\"einmal\",\"runde\":2147483647,\"am\":\"2026-12-22T18:00\"}",
            "{\"v\":1,\"art\":\"nach_erledigung\",\"tage\":2000000000,\"zeit\":\"08:00\"}",
            "{\"v\":1,\"art\":\"nach_erledigung\",\"tage\":0,\"zeit\":\"08:00\"}",
        )
        for (t in takts) assertNull(t, read(raw("takt", t)).schedule)
        val remote = read(
            raw("titel", "{\"v\":1,\"text\":\"  \"}"),
            raw("warum", "{\"v\":1}"),
            // No termin, the same one under another name, a year and numbers far away.
            *listOf("gestern", "2026-12-22T18:00", "2026-12-22/02", "9999-12-22/1", "2026-12-22/2147483647", "runde/2147483647")
                .map { rawOwn("erledigt/$it", "{\"v\":1,\"am\":\"$at\",\"wie\":\"fertig\"}") }.toTypedArray(),
            rawOwn("erledigt/2026-12-23/1", "{\"v\":1,\"am\":\"-999999999-01-01T00:00:00Z\",\"wie\":\"fertig\"}"),
            rawOwn("erledigt/$termin", "{\"v\":1,\"am\":\"$at\",\"wie\":\"fertig\"}"),
            rawOwn("haken/gestern/p2", "{\"v\":1,\"am\":\"$at\"}"),
            rawOwn("haken/$termin/p1", "{\"v\":1,\"am\":\"gleich\"}"),
            rawOwn("haken/$termin/p2", "{\"v\":1,\"am\":\"$at\"}"),
            rawItem("punkte", "x".repeat(65), "{\"v\":1,\"text\":\"zu lange ID\",\"pos\":0}"),
            rawItem("punkte", "p1", "{\"v\":1,\"text\":\"\",\"pos\":0}"),
            rawItem("punkte", "p2", "{\"v\":1,\"text\":\"Spiegel\",\"pos\":1}"),
        )
        assertNull(remote.title)
        assertNull(remote.why)
        assertEquals(mapOf(termin to SharedDone(at)), remote.done)
        assertEquals(mapOf(termin to mapOf("p2" to at)), remote.itemsDone)
        assertEquals(listOf(SharedItem("p2", "Spiegel")), remote.items)
    }

    @Test
    fun longTextsAndLongListsAreCut() {
        val items = (0 until 30).map { rawItem("punkte", "p%02d".format(it), "{\"v\":1,\"text\":\"Punkt $it\",\"pos\":$it}") }
        val remote = read(raw("titel", "{\"v\":1,\"text\":\"${"a".repeat(5000)}\"}"), *items.toTypedArray())
        assertEquals(200, remote.title!!.length)
        assertEquals((0 until 20).map { "Punkt $it" }, remote.items.map { it.title })
    }

    // KRITISCH: the own long text goes out cut; coming back it must not cut the own one here.
    @Test
    fun theOwnLongTextIsNotCutByItsShortCopy() {
        val title = "a".repeat(199) + "🎉" + "b".repeat(50)
        val local = SharedReminder(title, "w".repeat(3000), schedules.first(), listOf(SharedItem("p1", title)))
        val sent = send("kevin", SharedChange.Title(title), SharedChange.Why(local.why), SharedChange.Item(local.items.first(), 0))
        val here = read(*sent.toTypedArray(), local = local)
        assertNull(here.title)
        assertNull(here.why)
        assertEquals(local.items, here.items)
        // The other phone gets the cut one, without half an emoji.
        assertEquals("a".repeat(199), read(*sent.toTypedArray()).title)
    }

    // A point of a newer app version stays as it is here instead of disappearing.
    @Test
    fun anUnreadablePointThatIsKnownHereStays() {
        val local = SharedReminder("Bad", null, schedules.first(), listOf(SharedItem("p1", "Spiegel")))
        assertEquals(local.items, read(rawItem("punkte", "p1", "{\"v\":2}"), local = local).items)
        assertTrue(read(rawItem("punkte", "p1", "{\"v\":2}")).items.isEmpty())
    }

    @Test
    fun noWhyIsAnEmptyFieldAndTakesTheWhyAway() {
        assertEquals("", read(*send("anna", SharedChange.Why("sauber")).toTypedArray(), *send("anna", SharedChange.Why(null)).toTypedArray()).why)
        assertNull("never sent", read().why)
    }

    // The server takes 16 KiB per operation: much at once goes out in several.
    @Test
    fun muchAtOnceIsSplitAndArrivesComplete() {
        val why = "ä".repeat(2000)
        val items = (0 until 20).map { SharedChange.Item(SharedItem("p%02d".format(it), "ß".repeat(200)), it) }
        val changes = listOf(SharedChange.Why(why)) + items
        val operations = ShareCodec.operations(changes, null) { _, _ -> error("nothing to remove") }
        assertTrue(operations.size > 1)
        for (o in operations) assertTrue(o.sumOf { it.serializedSize } <= 12 shl 10)
        val remote = read(*operations.map { operation("anna", it) }.toTypedArray())
        assertEquals(why, remote.why)
        assertEquals(20, remote.items.size)
    }
}
