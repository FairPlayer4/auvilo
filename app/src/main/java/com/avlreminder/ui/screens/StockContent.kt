package com.avlreminder.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avlreminder.core.rules.Stock
import com.avlreminder.core.rules.StockItem
import com.avlreminder.core.rules.StockView
import com.avlreminder.core.usecases.AlarmView
import com.avlreminder.ui.Format
import com.avlreminder.ui.GrowingField
import com.avlreminder.ui.StockTexts
import com.avlreminder.ui.TextKeyboard
import com.avlreminder.ui.TimeDialog
import com.avlreminder.ui.rememberBusy
import com.avlreminder.ui.theme.Avl
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

/**
 * The open points of a stock in the alarm (7.13 C10b): tapping chooses one or more in the order
 * tapped, begun ones stand on top. [onTick]: done without a session (F3).
 */
@Composable
fun StockPicker(stock: StockView, picked: List<Long>, onToggle: (Long) -> Unit, onTick: (StockItem) -> Unit) {
    val c = Avl.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(c.surface).padding(14.dp)) {
        Text("Woran? · ${StockTexts.progress(stock)}", color = c.muted, fontSize = 13.sp)
        // A point ticked leaves the list and the next one moves up under the finger.
        val settled = settled(stock.open.map { it.id })
        stock.open.forEach { item ->
            val place = picked.indexOf(item.id)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(8.dp))
                    .border(1.dp, if (place >= 0) c.accent else c.line, RoundedCornerShape(8.dp))
                    .toggleable(place >= 0, role = Role.Checkbox) { onToggle(item.id) }
                    .padding(start = 12.dp).testTag("pick${item.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // With several chosen the number says which comes first.
                val mark = if (place < 0) "○" else if (picked.size > 1) "${place + 1}" else "●"
                Text(mark, Modifier.padding(end = 10.dp), color = c.accent, fontSize = 17.sp)
                Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                    Text(item.title, color = c.text, fontSize = 17.sp)
                    StockTexts.begun(item)?.let { Text(it, color = c.muted, fontSize = 13.sp) }
                }
                TextButton(onClick = { onTick(item) }, Modifier.testTag("tick${item.id}"), enabled = settled) { Text("✓ fertig", color = c.muted, fontSize = 13.sp) }
            }
        }
    }
}

/** "In 30 min", "In 60 min", "Um …" (C10c): the alarm is quiet until the promised start. */
@Composable
fun StartLater(ui: AlarmView, now: Instant, zone: ZoneId, onStartLater: (Instant) -> Unit) {
    val c = Avl.colors
    var picking by remember { mutableStateOf(false) }
    if (ui.startLater.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ui.startLater.forEach { minutes ->
            OutlinedButton(
                onClick = { onStartLater(Stock.startAt(now, minutes)) },
                modifier = Modifier.weight(1f).testTag("startLater$minutes"),
            ) { Text("In $minutes min", maxLines = 1) }
        }
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.weight(1f).testTag("startAt")) { Text("Um …", maxLines = 1) }
    }
    val text = if (!ui.occurrence.startPromised) "Ich starte später: bis dahin ist Ruhe."
    else "Zum zweiten Mal später zählt als Verschieben" + (ui.postponesLeft?.let { ", noch $it×." } ?: ".")
    Text(text, Modifier.padding(top = 4.dp, bottom = 8.dp), color = c.muted, fontSize = 13.sp)
    if (picking) {
        TimeDialog(
            Stock.startAt(now, ui.startLater.last()).atZone(zone).toLocalTime(), onDismiss = { picking = false },
            error = { if (ui.startAt(it, now, zone) == null) "Nur bis zum Ende des Tages" else null },
        ) { time -> ui.startAt(time, now, zone)?.let(onStartLater) }
    }
}

/**
 * The points in a running session (C10b, C10i): the one worked on with the note from last time,
 * below those to switch to – first the chosen ones, then the others, which are added by it.
 */
@Composable
fun SessionStock(
    ui: AlarmView,
    stock: StockView,
    current: Long?,
    now: Instant,
    onFocus: (Long) -> Unit,
    onCheck: (StockItem) -> Unit,
    onAddItem: (String, done: (Boolean) -> Unit) -> Unit,
    play: (String) -> Unit,
) {
    val c = Avl.colors
    val item = current?.let { stock.item(it) }?.takeIf { !it.done }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(c.surface).padding(14.dp).testTag("current"),
    ) {
        if (item == null) {
            Text("Punkt fertig – womit weiter?", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        } else {
            Text("Jetzt dran", color = c.muted, fontSize = 13.sp)
            Text(item.title, color = c.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("bisher ${Format.duration(stock.workedUntil(item, now))}", color = c.muted, fontSize = 13.sp)
            item.note?.let { Text("Letztes Mal: „$it“", Modifier.padding(top = 6.dp).testTag("lastNote"), color = c.text, fontSize = 16.sp) }
            item.noteAudio?.let { path ->
                TextButton(onClick = { play(path) }, Modifier.testTag("playNote")) { Text("▶ Notiz vom letzten Mal", color = c.accent) }
            }
            // After "Punkt fertig" the next point takes this place at once: the second tap of a double tap must not hit it.
            OutlinedButton(
                onClick = { onCheck(item) }, Modifier.fillMaxWidth().padding(top = 8.dp).testTag("itemDone"), enabled = settled(item.id),
            ) { Text("Punkt fertig") }
        }
        val others = stock.open.filter { it.id != item?.id }
        val chosen = ui.occurrence.picked.mapNotNull { id -> others.firstOrNull { it.id == id } }
        FocusRows("Wechseln zu", chosen, onFocus)
        FocusRows("Dazunehmen", others - chosen.toSet(), onFocus)
        AddItem(onAddItem)
    }
}

/** So long a button that ticks a point waits when another point has taken its place. */
private const val SETTLE_MS = 700L

/** False for a moment whenever [shown] changes: the finger may still mean what stood there before. */
@Composable
private fun settled(shown: Any): Boolean {
    var ready by remember(shown) { mutableStateOf(false) }
    LaunchedEffect(shown) {
        delay(SETTLE_MS)
        ready = true
    }
    return ready
}

@Composable
private fun FocusRows(title: String, items: List<StockItem>, onFocus: (Long) -> Unit) {
    val c = Avl.colors
    if (items.isEmpty()) return
    Text(title, Modifier.padding(top = 12.dp), color = c.muted, fontSize = 13.sp)
    items.forEach { item ->
        Column(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, c.line, RoundedCornerShape(8.dp))
                .clickable { onFocus(item.id) }.padding(horizontal = 12.dp, vertical = 10.dp).testTag("focus${item.id}"),
        ) {
            Text(item.title, color = c.text, fontSize = 16.sp)
            StockTexts.begun(item)?.let { Text(it, color = c.muted, fontSize = 13.sp) }
        }
    }
}

/** A new point at the end of the list, at any time (C10a). [onAdd] says whether it was taken. */
@Composable
fun AddItem(onAdd: (String, done: (Boolean) -> Unit) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val busy = rememberBusy()
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        GrowingField(text, { text = it }, Modifier.weight(1f).testTag("newItem"), "Neuer Punkt")
        TextButton(
            onClick = {
                busy.run { done ->
                    onAdd(text.trim()) { added ->
                        if (added) text = ""
                        done()
                    }
                }
            },
            modifier = Modifier.testTag("addItem"), enabled = text.isNotBlank() && !busy.busy,
        ) { Text("Dazu", color = Avl.colors.accent) }
    }
}

/** The answer to "Wo stehst du?" for one point; [audio] is the path of a recording. */
data class ItemNote(val itemId: Long, val text: String?, val audio: String?)

/**
 * After the session (C10g): for each point worked on and not done one sentence for next time, as
 * text or audio. Skippable; what is empty is not saved.
 */
@Composable
fun NoteStep(
    title: String,
    items: List<StockItem>,
    onSave: (List<ItemNote>, done: () -> Unit) -> Unit,
    onSkip: (recorded: List<String>) -> Unit,
    recorder: @Composable (itemId: Long, onRecorded: (String, Int) -> Unit) -> Unit,
    play: (String) -> Unit,
) {
    val c = Avl.colors
    // The draft survives the screen being built anew (dark mode, font size).
    var texts by rememberSaveable { mutableStateOf(emptyMap<Long, String>()) }
    var audios by rememberSaveable { mutableStateOf(emptyMap<Long, String>()) }
    val busy = rememberBusy()
    Column(Modifier.fillMaxWidth().testTag("noteStep")) {
        Text("Wo stehst du, was kommt als Nächstes?", color = c.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("$title · ein Satz genügt, er steht beim nächsten Mal oben.", Modifier.padding(top = 4.dp, bottom = 8.dp), color = c.muted, fontSize = 14.sp)
        items.forEach { item ->
            Text(item.title, Modifier.padding(top = 16.dp), color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                texts[item.id].orEmpty(), { texts = texts + (item.id to it) }, Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("note${item.id}"),
                minLines = 2, keyboardOptions = TextKeyboard,
            )
            audios[item.id]?.let { path -> TextButton(onClick = { play(path) }) { Text("▶ Aufnahme anhören", color = c.accent) } }
            recorder(item.id) { path, _ -> audios = audios + (item.id to path) }
        }
        val notes = items.mapNotNull { item ->
            val text = texts[item.id]?.trim()?.ifEmpty { null }
            val audio = audios[item.id]
            if (text == null && audio == null) null else ItemNote(item.id, text, audio)
        }
        Button(
            onClick = { busy.run { done -> onSave(notes, done) } }, enabled = notes.isNotEmpty() && !busy.busy,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).height(56.dp).testTag("noteSave"),
        ) { Text("Speichern", fontSize = 18.sp) }
        TextButton(onClick = { onSkip(audios.values.toList()) }, Modifier.padding(top = 8.dp).testTag("noteSkip")) { Text("Überspringen", color = c.muted) }
    }
}

/** On "Heute": the list has no open point, so the reminder rests until new ones come (C10a). */
@Composable
fun EmptyStockCard(title: String, onAdd: (String, done: (Boolean) -> Unit) -> Unit, modifier: Modifier = Modifier) {
    val c = Avl.colors
    Column(
        modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface)
            .border(1.dp, c.accent, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(title, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(StockTexts.EMPTY, color = c.muted, fontSize = 13.sp)
        AddItem(onAdd)
    }
}

/** On "Heute": "Punkt teilen?" for a point worked on in many sessions (C10h). */
@Composable
fun SplitCard(reminder: String, item: StockItem, onSplit: () -> Unit, onKeep: () -> Unit, modifier: Modifier = Modifier) {
    val c = Avl.colors
    Column(
        modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.accentSoft).padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text("„${item.title}“ ($reminder) läuft schon über ${item.sessions} Sitzungen – Punkt teilen?", color = c.onAccentSoft, fontSize = 15.sp)
        Row {
            TextButton(onClick = onSplit, Modifier.testTag("split${item.id}")) { Text("Teilen") }
            TextButton(onClick = onKeep, Modifier.testTag("keep${item.id}")) { Text("Nein danke", color = c.muted) }
        }
    }
}
