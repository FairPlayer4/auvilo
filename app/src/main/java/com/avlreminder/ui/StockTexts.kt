package com.avlreminder.ui

import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.ItemWork
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.rules.Stock
import com.avlreminder.core.rules.StockItem
import com.avlreminder.core.rules.StockView
import com.avlreminder.core.usecases.AlarmView
import java.time.Duration
import java.time.ZoneId

/** The words for a checklist as a stock (Anf. 7.13 C10), the same in the app and in notifications. */
object StockTexts {
    /** A list without open points rests and asks for new ones (C10a). */
    const val EMPTY = "Liste leer – neue Punkte?"

    private const val NOTE_START = 60

    /** "4 von 9 erledigt · 6 h 20 min" (C10f). */
    fun progress(stock: StockView): String =
        listOfNotNull("${stock.doneCount} von ${stock.total} erledigt", time(stock.worked)).joinToString(" · ")

    /** "bisher 35 min · „Kapitel 2 …“": what is known of a point begun, with the start of its note; null if nothing. */
    fun begun(item: StockItem): String? = listOfNotNull(
        time(item.worked)?.let { "bisher $it" },
        item.note?.let { "„${if (it.length > NOTE_START) it.take(NOTE_START).trimEnd() + " …" else it}“" },
        "▶ Notiz".takeIf { item.note == null && item.noteAudio != null },
    ).joinToString(" · ").ifEmpty { null }

    /** "1 h 10 min in 4 Sitzungen" (C10f); null if it was never worked on. */
    fun effort(item: StockItem): String? = time(item.worked)?.let {
        "$it in ${item.sessions} ${if (item.sessions == 1) "Sitzung" else "Sitzungen"}"
    }

    /** What a start now takes: "Jetzt: A, B" as promised, "Weiter mit A, bisher 35 min" or "Vorschlag: A". */
    fun start(view: AlarmView): String? {
        val chosen = view.chosen
        val first = chosen.firstOrNull() ?: return null
        val names = chosen.joinToString(", ") { it.title }
        return when {
            view.occurrence.startPromised -> "Jetzt: $names"
            chosen.size > 1 -> "Gewählt: $names"
            first.begun -> "Weiter mit ${first.title}" + (time(first.worked)?.let { ", bisher $it" } ?: "")
            else -> "Vorschlag: ${first.title}"
        }
    }

    /** What a session did, for the history: "A 26 min, B 20 min ✓ 18:25", in the order of the list. */
    fun session(reminder: Reminder, work: List<ItemWork>, done: List<ItemDone>, zone: ZoneId): String? {
        val worked = Stock.workedPerItem(work)
        val ticks = done.associateBy { it.itemId }
        return reminder.checklist.filter { it.id in worked || it.id in ticks }.joinToString(", ") { item ->
            listOfNotNull(item.title, worked[item.id]?.let(::time), ticks[item.id]?.let { "✓ ${Format.time(it.doneAt, zone)}" }).joinToString(" ")
        }.ifEmpty { null }
    }

    /** Less than half a minute is no time worth a word. */
    private fun time(d: Duration): String? = d.takeIf { it.seconds >= 30 }?.let(Format::duration)
}
