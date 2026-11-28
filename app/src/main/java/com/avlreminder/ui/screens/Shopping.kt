package com.avlreminder.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.avlreminder.core.rules.ShoppingAdd
import com.avlreminder.core.rules.ShoppingItem
import com.avlreminder.core.rules.ShoppingList
import com.avlreminder.core.rules.ShoppingView
import com.avlreminder.ui.AvlIcons
import com.avlreminder.ui.SectionTitle
import com.avlreminder.ui.TextKeyboard
import com.avlreminder.ui.theme.Avl

/** What the line under the field says after adding (E0c); null: nothing to say. */
fun ShoppingAdd.hint(): String? = when (this) {
    is ShoppingAdd.AlreadyOpen -> "„${item.text}“ steht schon auf der Liste."
    is ShoppingAdd.Reopened -> "„${item.text}“ ist wieder auf der Liste."
    ShoppingAdd.Blank, is ShoppingAdd.New -> null
}

/**
 * The simple shopping list (Anf. 7.23 E0): one field to add (E0a), tap to tick off and back (E0b),
 * delete only what is ticked off (E0d).
 */
@Composable
fun ShoppingScreen(
    list: ShoppingView,
    onAdd: (String, (ShoppingAdd) -> Unit) -> Unit,
    onSetDone: (Long, Boolean) -> Unit,
    onDelete: (Long) -> Unit,
    onDeleteDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Avl.colors
    var text by rememberSaveable { mutableStateOf("") }
    var hint by rememberSaveable { mutableStateOf<String?>(null) }
    var showDone by rememberSaveable { mutableStateOf(true) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    // The field is emptied at once, so a second tap on "+" finds nothing to add.
    fun add() {
        val typed = ShoppingList.clean(text)
        if (typed.isEmpty()) return
        text = ""
        hint = null
        onAdd(typed) { hint = it.hint() }
    }

    LazyColumn(modifier.padding(horizontal = 16.dp).testTag("shoppingList")) {
        item { ScreenTitle("Einkauf") }
        item {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    text, { text = it; hint = null }, Modifier.weight(1f).testTag("shoppingText"),
                    placeholder = { Text("Was fehlt?") }, singleLine = true,
                    keyboardOptions = TextKeyboard.copy(imeAction = ImeAction.Done),
                    // Done adds and keeps the keyboard open for the next item (E0a).
                    keyboardActions = KeyboardActions(onDone = { add() }),
                )
                IconButton(onClick = { add() }, Modifier.testTag("shoppingAdd"), enabled = text.isNotBlank()) {
                    Icon(AvlIcons.Add, "Hinzufügen", tint = if (text.isNotBlank()) c.accent else c.muted)
                }
            }
            hint?.let { Text(it, Modifier.padding(top = 4.dp), color = c.muted, fontSize = 13.sp) }
        }
        item { SectionTitle("Auf der Liste (${list.open.size})") }
        if (list.open.isEmpty()) {
            item { Text("Nichts auf der Liste.", color = c.muted, fontSize = 15.sp) }
        }
        items(list.open, key = { it.id }) { item -> ShoppingRow(item) { onSetDone(item.id, true) } }
        if (list.done.isNotEmpty()) {
            item {
                TextButton(onClick = { showDone = !showDone }, Modifier.padding(top = 12.dp)) {
                    Text((if (showDone) "▾ " else "▸ ") + "Erledigt (${list.done.size})", color = c.accent)
                }
            }
            if (showDone) {
                items(list.done, key = { it.id }) { item ->
                    ShoppingRow(item, onDelete = { onDelete(item.id) }) { onSetDone(item.id, false) }
                }
                item {
                    TextButton(onClick = { confirmClear = true }) { Text("Erledigte entfernen", color = c.strict) }
                }
            }
        }
        item { Spacer(Modifier.height(48.dp)) }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Erledigte entfernen?") },
            text = { Text("${list.done.size} erledigte Artikel werden gelöscht. Das lässt sich nicht rückgängig machen.") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; onDeleteDone() }) { Text("Entfernen", color = c.strict) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Abbrechen") } },
        )
    }
}

/** One item: the whole row ticks off (or puts back); ticked-off ones also have "×". */
@Composable
private fun ShoppingRow(item: ShoppingItem, onDelete: (() -> Unit)? = null, onTap: () -> Unit) {
    val c = Avl.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(c.surface)
            .clickable(onClick = onTap).padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The row handles the tap; the box only shows the state.
        Checkbox(item.done, onCheckedChange = null, Modifier.padding(12.dp))
        Text(
            item.text, Modifier.weight(1f).padding(vertical = 12.dp),
            color = if (item.done) c.muted else c.text, fontSize = 17.sp,
            textDecoration = if (item.done) TextDecoration.LineThrough else null,
        )
        if (onDelete != null) {
            IconButton(onClick = onDelete) { Icon(AvlIcons.Close, "„${item.text}“ entfernen", tint = c.muted) }
        }
    }
}
