package com.avlreminder.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.core.rules.ShoppingAdd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/** The shopping list on Room (Anf. 7.23 E0): what the rules decide really ends up in the table. */
@RunWith(AndroidJUnit4::class)
class ShoppingStoreTest {
    private lateinit var db: AvlDatabase
    private lateinit var store: ShoppingStore
    private var now = Instant.parse("2026-11-28T09:00:00Z")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AvlDatabase::class.java).build()
        store = ShoppingStore(db) { now }
    }

    @After
    fun tearDown() = db.close()

    private suspend fun rows() = db.shopping().all().sortedBy { it.id }

    // KRITISCH: kein Artikel doppelt, auch wenn zwei Eingaben gleichzeitig kommen (E0c).
    @Test
    fun sameTextTwiceIsOneItemAlsoAtTheSameTime() = runBlocking {
        val first = store.add(" Milch ")
        assertTrue(first is ShoppingAdd.New)
        assertEquals(ShoppingAdd.AlreadyOpen(rows().single().toModel()), store.add("milch"))

        (1..8).map { async(Dispatchers.Default) { store.add("Eier") } }.awaitAll()
        assertEquals(listOf("Milch", "Eier"), rows().map { it.text })
    }

    // KRITISCH: ein erledigter Artikel kommt zurück auf die Liste statt doppelt (E0c).
    @Test
    fun aDoneItemComesBackWhenTypedAgain() = runBlocking {
        val id = (store.add("Brot") as ShoppingAdd.New).item.id
        store.setDone(id, true)
        now = now.plusSeconds(3600)

        val back = store.add("BROT")

        assertTrue(back is ShoppingAdd.Reopened)
        val row = rows().single()
        assertEquals(id, row.id)
        assertEquals("BROT", row.text)
        assertNull(row.doneAt)
        assertEquals(now, row.addedAt)
    }

    // KRITISCH: setzen statt umschalten, auch in der Tabelle (E0b).
    @Test
    fun setDoneTwiceStaysDone() = runBlocking {
        val id = (store.add("Salz") as ShoppingAdd.New).item.id
        store.setDone(id, true)
        val doneAt = rows().single().doneAt
        now = now.plusSeconds(5)
        store.setDone(id, true)
        assertEquals(doneAt, rows().single().doneAt)

        store.setDone(id, false)
        store.setDone(id, false)
        assertNull(rows().single().doneAt)
        // Unknown ids (deleted meanwhile) are left alone.
        store.setDone(99, true)
        assertEquals(1, rows().size)
    }

    @Test
    fun deleteDoneRemovesOnlyTickedOffItems() = runBlocking {
        val milch = (store.add("Milch") as ShoppingAdd.New).item.id
        val brot = (store.add("Brot") as ShoppingAdd.New).item.id
        val eier = (store.add("Eier") as ShoppingAdd.New).item.id
        store.setDone(milch, true)
        store.setDone(brot, true)

        assertEquals(2, store.deleteDone())
        assertEquals(listOf(eier), rows().map { it.id })

        store.delete(eier)
        assertEquals(emptyList<ShoppingItemEntity>(), rows())
        assertEquals(emptyList<Any>(), store.observe().first())
    }
}
