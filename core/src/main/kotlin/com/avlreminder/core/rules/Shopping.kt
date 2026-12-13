package com.avlreminder.core.rules

import java.time.Instant
import java.util.Locale

/** One entry of the shopping list (Anf. 7.23 E0); [doneAt] set = ticked off, under "Erledigt". */
data class ShoppingItem(
    val id: Long = 0,
    val text: String,
    val addedAt: Instant,
    val doneAt: Instant? = null,
) {
    val done: Boolean get() = doneAt != null
}

/** What adding a text does to the list (E0c). */
sealed interface ShoppingAdd {
    /** Nothing to add. */
    data object Blank : ShoppingAdd

    /** The same text is on the list already; nothing changes. */
    data class AlreadyOpen(val item: ShoppingItem) : ShoppingAdd

    /** The same text was ticked off; it comes back to the list, with the text as typed now. */
    data class Reopened(val item: ShoppingItem) : ShoppingAdd

    data class New(val item: ShoppingItem) : ShoppingAdd
}

/** The open items and the ticked-off ones, in the order the screen shows them. */
data class ShoppingView(val open: List<ShoppingItem>, val done: List<ShoppingItem>)

/** Rules of the simple shopping list (Anf. 7.23 E0). */
object ShoppingList {
    /** Longer texts are cut; a shopping item is a few words. */
    const val MAX_TEXT = 80

    /** The text as stored: trimmed, inner spaces and line breaks as one space, at most [MAX_TEXT]. */
    fun clean(text: String): String = text.trim().replace(Regex("\\s+"), " ").take(MAX_TEXT).trimEnd()

    /** Two texts with the same key are the same item: case and spaces do not count (E0c). */
    fun key(text: String): String = clean(text).lowercase(Locale.GERMAN)

    /**
     * Adding [text] to [items] at [now]: an open item with the same key stays as it is, a done
     * one comes back (newest on the list), otherwise a new item.
     */
    fun add(items: List<ShoppingItem>, text: String, now: Instant): ShoppingAdd {
        val clean = clean(text)
        if (clean.isEmpty()) return ShoppingAdd.Blank
        val key = key(clean)
        val same = items.filter { key(it.text) == key }
        same.firstOrNull { !it.done }?.let { return ShoppingAdd.AlreadyOpen(it) }
        // Of several done ones (only from before this rule, or a restore) the latest comes back.
        same.maxWithOrNull(compareBy<ShoppingItem> { it.doneAt }.thenBy { it.id })?.let {
            return ShoppingAdd.Reopened(it.copy(text = clean, addedAt = now, doneAt = null))
        }
        return ShoppingAdd.New(ShoppingItem(text = clean, addedAt = now))
    }

    /**
     * Ticks [item] off or puts it back (E0b). Setting, not toggling: a second tap on the same
     * row before the list is redrawn changes nothing. Back on the list it counts as added now,
     * so it shows at the top.
     */
    fun setDone(item: ShoppingItem, done: Boolean, now: Instant): ShoppingItem = when {
        done == item.done -> item
        done -> item.copy(doneAt = now)
        else -> item.copy(addedAt = now, doneAt = null)
    }

    /** Open ones newest first, so what was just added shows under the field; done ones last ticked first. */
    fun view(items: List<ShoppingItem>): ShoppingView {
        val (done, open) = items.partition { it.done }
        return ShoppingView(
            open = open.sortedWith(compareByDescending<ShoppingItem> { it.addedAt }.thenByDescending { it.id }),
            done = done.sortedWith(compareByDescending<ShoppingItem> { it.doneAt }.thenByDescending { it.id }),
        )
    }
}
