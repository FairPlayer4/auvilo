package com.avlreminder.ui

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.rules.ShoppingAdd
import com.avlreminder.core.rules.ShoppingItem
import com.avlreminder.core.rules.ShoppingList
import com.avlreminder.core.rules.ShoppingView
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.core.usecases.Today
import com.avlreminder.data.AvlDatabase
import com.avlreminder.data.ShoppingStore
import com.avlreminder.data.ThemeMode
import com.avlreminder.ui.screens.ShoppingScreen
import com.avlreminder.ui.theme.AvlTheme
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.time.ZoneId

/** Einkaufsliste (Anf. 7.23 E0): Tab, schnell eintragen, abhaken, löschen nur nach Rückfrage. */
@RunWith(AndroidJUnit4::class)
class ShoppingUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-11-28T17:00:00Z")

    private class FakeActions(val answer: (String) -> ShoppingAdd = { ShoppingAdd.New(ShoppingItem(text = it, addedAt = Instant.EPOCH)) }) : AppActions {
        val added = mutableListOf<String>()
        val setDone = mutableListOf<Pair<Long, Boolean>>()
        val deleted = mutableListOf<Long>()
        var deletedDone = 0
        override fun save(reminder: Reminder, prep: List<PrepAnswer>, onResult: (SaveResult) -> Unit) = onResult(SaveResult.Saved(1))
        override fun delete(reminderId: Long) {}
        override fun setActive(reminderId: Long, active: Boolean) {}
        override fun setTheme(mode: ThemeMode) {}
        override fun setAlert(settings: AlertSettings) {}
        override fun openAlarm(occurrenceId: Long) {}
        override fun completeEarly(occurrenceId: Long) {}
        override fun play(path: String) {}
        override fun addShopping(text: String, onResult: (ShoppingAdd) -> Unit) {
            added += text
            onResult(answer(text))
        }
        override fun setShoppingDone(id: Long, done: Boolean) { setDone += id to done }
        override fun deleteShopping(id: Long) { deleted += id }
        override fun deleteShoppingDone() { deletedDone++ }
    }

    private val milch = ShoppingItem(id = 1, text = "Milch", addedAt = now)
    private val brot = ShoppingItem(id = 2, text = "Brot", addedAt = now, doneAt = now)
    private val salz = ShoppingItem(id = 3, text = "Salz", addedAt = now, doneAt = now.minusSeconds(60))

    private fun state(items: List<ShoppingItem>) = AppState(
        today = Today(emptyList(), emptyList(), emptyList(), emptyList()),
        reminders = emptyList(), openByReminder = emptyMap(), history = emptyList(), proofs = emptyMap(),
        theme = ThemeMode.SYSTEM, permissions = emptyList(), shopping = ShoppingList.view(items),
    )

    private fun show(actions: AppActions, items: List<ShoppingItem>, route: String = Routes.SHOPPING) =
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(state(items), actions, now, zone, startRoute = route) } }

    @Test
    fun theTabOpensTheList() {
        show(FakeActions(), listOf(milch), route = Routes.TODAY)

        compose.onNodeWithText("Einkauf").performClick()

        compose.onNodeWithText("Milch").assertExists()
        compose.onNodeWithText("Auf der Liste (1)", ignoreCase = true).assertExists()
        // Light bulb and settings like on the other tabs (VV1).
        compose.onNodeWithContentDescription("Verbesserung vorschlagen").assertExists()
    }

    // KRITISCH: eintragen per Knopf und per Enter, das Feld ist danach leer für den nächsten (E0a).
    @Test
    fun addWithTheButtonAndWithEnter() {
        val actions = FakeActions()
        show(actions, emptyList())
        compose.onNodeWithText("Nichts auf der Liste.").assertExists()
        compose.onNodeWithTag("shoppingAdd").assertIsNotEnabled()

        compose.onNodeWithTag("shoppingText").performTextInput("  2×  Milch ")
        compose.onNodeWithTag("shoppingAdd").performClick()
        // Emptied at once: a second tap finds nothing to add.
        compose.onNodeWithTag("shoppingAdd").assertIsNotEnabled().performClick()
        compose.onNodeWithTag("shoppingText").performTextInput("Brot")
        compose.onNodeWithTag("shoppingText").performImeAction()

        assertEquals(listOf("2× Milch", "Brot"), actions.added)
        compose.onNodeWithTag("shoppingAdd").assertIsNotEnabled()
    }

    @Test
    fun saysWhenAnItemIsThereOrComesBack() {
        val actions = FakeActions { text ->
            if (text == "Milch") ShoppingAdd.AlreadyOpen(milch) else ShoppingAdd.Reopened(brot.copy(doneAt = null))
        }
        show(actions, listOf(milch, brot))

        compose.onNodeWithTag("shoppingText").performTextInput("Milch")
        compose.onNodeWithTag("shoppingText").performImeAction()
        compose.onNodeWithText("„Milch“ steht schon auf der Liste.").assertExists()
        compose.onNodeWithTag("shoppingText").performTextInput("brot")
        compose.onNodeWithText("„Milch“ steht schon auf der Liste.").assertDoesNotExist()
        compose.onNodeWithTag("shoppingText").performImeAction()
        compose.onNodeWithText("„Brot“ ist wieder auf der Liste.").assertExists()
    }

    // KRITISCH: zweimal tippen hakt nicht ab und wieder auf; ein Tipp unter Erledigt holt zurück (E0b).
    @Test
    fun tappingTwiceTicksOffOnceAndDoneItemsComeBack() {
        val actions = FakeActions()
        show(actions, listOf(milch, brot))

        compose.onNodeWithText("Milch").performClick()
        compose.onNodeWithText("Milch").performClick()
        compose.onNodeWithText("Brot").performClick()

        assertEquals(listOf(1L to true, 1L to true, 2L to false), actions.setDone)
    }

    // KRITISCH: löschen nur, was erledigt ist, und alle erst nach Rückfrage (E0d).
    @Test
    fun deleteOneDoneItemOrAllAfterAsking() {
        val actions = FakeActions()
        show(actions, listOf(milch, brot, salz))
        compose.onNodeWithContentDescription("„Milch“ entfernen").assertDoesNotExist()

        compose.onNodeWithContentDescription("„Salz“ entfernen").performScrollTo().performClick()
        assertEquals(listOf(3L), actions.deleted)

        compose.onNodeWithTag("shoppingList").performScrollToNode(hasText("Erledigte entfernen"))
        compose.onNodeWithText("Erledigte entfernen").performClick()
        compose.onNodeWithText("2 erledigte Artikel werden gelöscht", substring = true).assertExists()
        compose.onNodeWithText("Abbrechen").performClick()
        assertEquals(0, actions.deletedDone)
        compose.onNodeWithTag("shoppingList").performScrollToNode(hasText("Erledigte entfernen"))
        compose.onNodeWithText("Erledigte entfernen").performClick()
        compose.onNodeWithText("Entfernen").performClick()
        assertEquals(1, actions.deletedDone)
    }

    @Test
    fun theDoneSectionFolds() {
        show(FakeActions(), listOf(milch, brot))
        compose.onNodeWithText("Brot").assertExists()
        compose.onNodeWithText("Erledigt (1)", substring = true).performClick()
        compose.onNodeWithText("Brot").assertDoesNotExist()
        compose.onNodeWithText("Milch").assertExists()
    }

    // KRITISCH: der ganze Weg mit echtem Room: eintragen, abhaken, mit anderem Text zurückholen (E0).
    @Test
    fun withRoomAddTickOffAndBringBack() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AvlDatabase::class.java).build()
        val store = ShoppingStore(db) { now }
        val view = store.observe().map(ShoppingList::view)
        try {
            compose.setContent {
                val list by view.collectAsState(ShoppingView(emptyList(), emptyList()))
                AvlTheme(dark = false) {
                    ShoppingScreen(
                        list,
                        onAdd = { text, onResult -> runBlocking { onResult(store.add(text)) } },
                        onSetDone = { id, done -> runBlocking { store.setDone(id, done) } },
                        onDelete = { runBlocking { store.delete(it) } },
                        onDeleteDone = { runBlocking { store.deleteDone() } },
                    )
                }
            }
            compose.onNodeWithTag("shoppingText").performTextInput("Milch")
            compose.onNodeWithTag("shoppingText").performImeAction()
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); runBlocking { db.shopping().all().size == 1 } }
            compose.onNodeWithText("Milch").performClick()
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); runBlocking { db.shopping().all().single().doneAt != null } }
            compose.onNodeWithText("Erledigt (1)", substring = true).assertExists()

            compose.onNodeWithTag("shoppingText").performTextInput("MILCH")
            compose.onNodeWithTag("shoppingText").performImeAction()
            compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); runBlocking { db.shopping().all().single().doneAt == null } }
            compose.onNodeWithText("„MILCH“ ist wieder auf der Liste.").assertExists()
            assertEquals(listOf("MILCH"), runBlocking { db.shopping().all().map { it.text } })
        } finally {
            db.close()
        }
    }
}
