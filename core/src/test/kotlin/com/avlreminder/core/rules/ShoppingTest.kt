package com.avlreminder.core.rules

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** Einfache Einkaufsliste (Anf. 7.23 E0): eintragen, abhaken, nichts doppelt. */
class ShoppingTest {
    private val t0 = Instant.parse("2026-11-28T09:00:00Z")
    private val now = Instant.parse("2026-11-28T18:00:00Z")
    private val milch = ShoppingItem(id = 1, text = "Milch", addedAt = t0)
    private val brotErledigt = ShoppingItem(id = 2, text = "Brot", addedAt = t0, doneAt = t0.plusSeconds(60))

    @Test
    fun `Text wird bereinigt und gekürzt`() {
        assertEquals("2× Milch", ShoppingList.clean("  2×   Milch \n"))
        assertEquals("a".repeat(ShoppingList.MAX_TEXT), ShoppingList.clean("a".repeat(ShoppingList.MAX_TEXT + 5)))
        assertEquals("a".repeat(ShoppingList.MAX_TEXT - 1), ShoppingList.clean("a".repeat(ShoppingList.MAX_TEXT - 1) + "   b"))
    }

    @Test
    fun `leerer Text trägt nichts ein`() {
        assertEquals(ShoppingAdd.Blank, ShoppingList.add(listOf(milch), "  \n ", now))
    }

    @Test
    fun `neuer Artikel kommt bereinigt dazu`() {
        assertEquals(ShoppingAdd.New(ShoppingItem(text = "Eier", addedAt = now)), ShoppingList.add(listOf(milch, brotErledigt), " Eier ", now))
    }

    // KRITISCH: gleicher Artikel nicht doppelt, auch mit anderer Schreibweise (E0c).
    @Test
    fun `offener Artikel kommt nicht doppelt`() {
        for (typed in listOf("Milch", "milch", " MILCH ")) {
            assertEquals(ShoppingAdd.AlreadyOpen(milch), ShoppingList.add(listOf(milch, brotErledigt), typed, now), typed)
        }
        val zweiWorte = milch.copy(text = "H-Milch fettarm")
        assertEquals(ShoppingAdd.AlreadyOpen(zweiWorte), ShoppingList.add(listOf(zweiWorte), "h-milch   Fettarm", now))
    }

    // KRITISCH: ein erledigter Artikel kommt zurück statt doppelt (E0c), mit dem neuen Text oben auf die Liste.
    @Test
    fun `erledigter Artikel kommt zurück`() {
        assertEquals(
            ShoppingAdd.Reopened(brotErledigt.copy(text = "BROT", addedAt = now, doneAt = null)),
            ShoppingList.add(listOf(milch, brotErledigt), "BROT", now),
        )
    }

    @Test
    fun `von mehreren erledigten kommt der zuletzt abgehakte zurück, ein offener geht vor`() {
        val alt = brotErledigt.copy(id = 7, doneAt = t0)
        assertEquals(2L, (ShoppingList.add(listOf(alt, brotErledigt), "brot", now) as ShoppingAdd.Reopened).item.id)
        val gleichZeitig = brotErledigt.copy(id = 9)
        assertEquals(9L, (ShoppingList.add(listOf(brotErledigt, gleichZeitig), "brot", now) as ShoppingAdd.Reopened).item.id)
        val offen = ShoppingItem(id = 3, text = "Brot", addedAt = t0)
        assertEquals(ShoppingAdd.AlreadyOpen(offen), ShoppingList.add(listOf(brotErledigt, offen), "brot", now))
    }

    // KRITISCH: setzen statt umschalten – ein zweiter Tipp vor dem Neuzeichnen ändert nichts (E0b).
    @Test
    fun `abhaken setzt und schaltet nicht um`() {
        val done = ShoppingList.setDone(milch, true, now)
        assertEquals(milch.copy(doneAt = now), done)
        assertSame(done, ShoppingList.setDone(done, true, now.plusSeconds(1)))
        assertSame(milch, ShoppingList.setDone(milch, false, now))
        assertEquals(brotErledigt.copy(addedAt = now, doneAt = null), ShoppingList.setDone(brotErledigt, false, now))
    }

    @Test
    fun `Ansicht zeigt offene neueste zuerst und erledigte zuletzt abgehakt zuerst`() {
        val eier = ShoppingItem(id = 3, text = "Eier", addedAt = t0.plusSeconds(10))
        val butter = ShoppingItem(id = 4, text = "Butter", addedAt = t0.plusSeconds(10))
        val salz = ShoppingItem(id = 5, text = "Salz", addedAt = t0, doneAt = t0.plusSeconds(120))
        val pfeffer = ShoppingItem(id = 6, text = "Pfeffer", addedAt = t0, doneAt = t0.plusSeconds(120))
        val view = ShoppingList.view(listOf(milch, brotErledigt, eier, salz, butter, pfeffer))
        assertEquals(listOf(4L, 3L, 1L), view.open.map { it.id })
        assertEquals(listOf(6L, 5L, 2L), view.done.map { it.id })
    }
}
