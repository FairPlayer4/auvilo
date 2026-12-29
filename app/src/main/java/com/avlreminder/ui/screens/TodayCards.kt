package com.avlreminder.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avlreminder.core.rules.Action
import com.avlreminder.core.rules.CardPoint
import com.avlreminder.core.rules.Checklists
import com.avlreminder.core.rules.PointTap
import com.avlreminder.core.usecases.CardAnswers
import com.avlreminder.ui.rememberBusy
import com.avlreminder.ui.theme.Avl
import java.time.Duration

/**
 * The points of a checklist on a card (Anf. 7.13 C11): the first open ones, the rest unfolded by
 * "+2 weitere". [onTick] ticks one off or takes it back, [onScreen] opens the alarm screen for it.
 * [id] tells the cards apart.
 */
@Composable
internal fun PointList(
    id: Long,
    points: List<CardPoint>,
    onTick: (itemId: Long, on: Boolean, done: () -> Unit) -> Unit = { _, _, done -> done() },
    onScreen: () -> Unit = {},
) {
    if (points.isEmpty()) return
    val c = Avl.colors
    val busy = rememberBusy()
    var all by rememberSaveable(id) { mutableStateOf(false) }
    // Tapped just now: they stay in place, so the next one does not slide under the finger.
    var kept by remember(id) { mutableStateOf(emptySet<Long>()) }
    val folded = Checklists.card(points, kept)
    val card = if (all) Checklists.card(points, kept, all = true) else folded
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        card.shown.forEach { p ->
            PointRow(p, Modifier.testTag("point${p.item.id}"), onScreen) { on ->
                busy.run { done ->
                    kept = kept + p.item.id
                    onTick(p.item.id, on, done)
                }
            }
        }
        if (folded.hidden > 0) {
            val text = if (all) "Weniger" else if (card.openHidden > 0) "+${card.hidden} weitere" else "+${card.hidden} erledigte"
            Row(
                Modifier.fillMaxWidth().clickable { all = !all }.heightIn(min = 40.dp).testTag("morePoints$id"),
                verticalAlignment = Alignment.CenterVertically,
            ) { Text(text, color = c.accent, fontSize = 14.sp) }
        }
    }
}

@Composable
private fun PointRow(p: CardPoint, modifier: Modifier, onScreen: () -> Unit, onTick: (on: Boolean) -> Unit) {
    val c = Avl.colors
    val m = when (p.tap) {
        PointTap.TICK, PointTap.UNTICK -> modifier.toggleable(value = p.done, role = Role.Checkbox, onValueChange = onTick).heightIn(min = 40.dp)
        PointTap.SCREEN -> modifier.clickable(onClick = onScreen).heightIn(min = 40.dp)
        // Only to look at: a tap is one on the card.
        PointTap.NONE -> modifier.heightIn(min = 28.dp)
    }
    Row(m.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val sign = if (p.done) "✓" else if (p.tap == PointTap.NONE) "·" else "○"
        // One width for all signs, so the title stays put when ticked.
        Text(sign, Modifier.width(26.dp), color = if (p.done) c.muted else c.accent, fontSize = 16.sp)
        Text(
            p.item.title, color = if (p.done) c.muted else c.text, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textDecoration = if (p.done) TextDecoration.LineThrough else null,
        )
    }
}

/** The buttons of a due card (7.38 UX8), the same as in its notification. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CardButtons(id: Long, answers: CardAnswers, onAct: (Action, done: () -> Unit) -> Unit, onProof: () -> Unit) {
    if (answers == CardAnswers()) return
    val busy = rememberBusy()
    // Narrower than usual: the three of a session fit into one line on the S24.
    val pad = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    fun act(action: Action) = busy.run { done -> onAct(action, done) }
    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (answers.start) {
            Button(onClick = { act(Action.Start()) }, Modifier.testTag("cardStart$id"), enabled = !busy.busy, contentPadding = pad) { Text("Ich starte jetzt") }
        }
        if (answers.done) {
            val done = { if (answers.proof) onProof() else act(Action.Complete(minimumOnly = false)) }
            val m = Modifier.testTag("cardDone$id")
            if (answers.start) OutlinedButton(onClick = done, m, enabled = !busy.busy, contentPadding = pad) { Text("Erledigt") }
            else Button(onClick = done, m, enabled = !busy.busy, contentPadding = pad) { Text("Erledigt") }
        }
        answers.snooze.forEach { minutes ->
            OutlinedButton(
                onClick = { act(Action.Snooze(Duration.ofMinutes(minutes.toLong()))) }, Modifier.testTag("cardSnooze$id/$minutes"),
                enabled = !busy.busy, contentPadding = pad,
            ) { Text("+$minutes min") }
        }
    }
}
