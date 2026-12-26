package com.avlreminder.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.cloud.CloudPhase
import com.avlreminder.cloud.CloudStatus
import com.avlreminder.cloud.Contact
import com.avlreminder.cloud.ShareInvitation
import com.avlreminder.cloud.ShareResult
import com.avlreminder.cloud.SharedWith
import com.avlreminder.cloud.SharesView
import com.avlreminder.core.model.Arrival
import com.avlreminder.core.model.ChecklistItem
import com.avlreminder.core.model.ItemDone
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.PrepAnswer
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Resolution
import com.avlreminder.core.model.Schedule
import com.avlreminder.core.model.Strictness
import com.avlreminder.core.model.WhenAway
import com.avlreminder.core.rules.AlertSettings
import com.avlreminder.core.usecases.Entry
import com.avlreminder.core.usecases.HistoryDay
import com.avlreminder.core.usecases.SaveResult
import com.avlreminder.core.usecases.Today
import com.avlreminder.data.ShareProblem
import com.avlreminder.data.ThemeMode
import com.avlreminder.ui.theme.AvlTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Shared reminders on the screen (design.md 18): "Teilen" in the form, invitations, "erledigt von Anna". */
@RunWith(AndroidJUnit4::class)
class ShareUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-12-22T13:00:00Z")
    private val anna = Contact("b2".repeat(16), "Anna", "AB12", xwing = true)
    private val bathroom = Reminder(id = 1, title = "Bad", why = "Besuch", schedule = Schedule.Daily(LocalTime.of(19, 0)), createdAt = now)

    private class FakeActions : AppActions {
        val saved = mutableListOf<Reminder>()
        val calls = mutableListOf<String>()

        /** Answers of the engine and the server, still open until the test calls them. */
        var answer: ((String?) -> Unit)? = null
        var shared: ((ShareResult) -> Unit)? = null
        override fun save(reminder: Reminder, prep: List<PrepAnswer>, onResult: (SaveResult) -> Unit) { saved += reminder; onResult(SaveResult.Saved(1)) }
        override fun delete(reminderId: Long) {}
        override fun setActive(reminderId: Long, active: Boolean) {}
        override fun setTheme(mode: ThemeMode) {}
        override fun setAlert(settings: AlertSettings) {}
        override fun openAlarm(occurrenceId: Long) {}
        override fun completeEarly(occurrenceId: Long) {}
        override fun play(path: String) {}
        override fun shareReminder(reminderId: Long, account: String, withoutXwing: Boolean, onResult: (ShareResult) -> Unit) {
            calls += "share $reminderId $account" + if (withoutXwing) " ohne X-Wing" else ""
            shared = onResult
        }
        override fun acceptShare(invitationId: Long, onResult: (String?) -> Unit) { calls += "accept $invitationId"; answer = onResult }
        override fun declineShare(invitationId: Long, onResult: () -> Unit) { calls += "decline $invitationId"; onResult() }
        override fun syncShares() { calls += "sync" }
    }

    private val actions = FakeActions()
    private val ready = CloudStatus(CloudPhase.Ready("a1".repeat(16), "d1".repeat(16), "AB", unlocked = true))

    private fun state(
        reminder: Reminder = bathroom,
        shares: SharesView = SharesView(),
        cloud: CloudStatus? = ready,
        contacts: List<Contact> = listOf(anna),
        today: Today = Today(emptyList(), emptyList(), emptyList(), emptyList()),
        history: List<HistoryDay> = emptyList(),
    ) = AppState(
        today = today, reminders = listOf(reminder), openByReminder = mapOf(1L to Occurrence(id = 5, reminderId = 1, dueAt = now.plusSeconds(18_000))),
        history = history, proofs = emptyMap(), theme = ThemeMode.SYSTEM, permissions = emptyList(), cloud = cloud, contacts = contacts, shares = shares,
    )

    private fun show(state: AppState, route: String = Routes.edit(1)) =
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(state, actions, now, zone, startRoute = route) } }

    private fun shared(problem: ShareProblem? = null, classic: Boolean = false) =
        SharesView(byReminder = mapOf(1L to SharedWith("Anna", active = true, classic = classic, problem = problem)))

    /** Under "Mehr" until the reminder is shared (UX5). */
    private fun openShare() {
        if (compose.onAllNodes(hasTestTag("foldShare")).fetchSemanticsNodes().isEmpty()) compose.openMore()
        compose.onNodeWithTag("foldShare").performScrollTo().performClick()
    }

    // --- The form ---

    // KRITISCH: shared only after the question, once also with a double tap, and the reason shows.
    @Test
    fun sharingAsksFirstAndShowsWhyItDidNotWork() {
        show(state())
        openShare()
        compose.onNodeWithTag("shareWith").performScrollTo().performClick()
        assertTrue(actions.calls.isEmpty())
        compose.onNodeWithText("Mit Anna teilen?").assertExists()
        compose.onNodeWithTag("shareConfirm").performClick()
        compose.onNodeWithTag("shareWith").assertIsNotEnabled()
        assertEquals(listOf("share 1 ${anna.account}"), actions.calls)
        compose.runOnIdle { actions.shared!!(ShareResult.Failed("Kein Netz.")) }
        compose.onNodeWithTag("shareError").assertTextEquals("Kein Netz.")
        compose.onNodeWithTag("shareWith").assertIsEnabled()
    }

    // KRITISCH (backend E-B3e-7): only this answer agrees to classic encryption; once also with a
    // double tap, and "Abbrechen" shares nothing.
    @Test
    fun aContactWithoutXwingIsSharedWithOnlyAfterASecondQuestion() {
        show(state())
        openShare()
        fun ask() {
            compose.onNodeWithTag("shareWith").performScrollTo().performClick()
            compose.onNodeWithTag("shareConfirm").performClick()
            compose.runOnIdle { actions.shared!!(ShareResult.AskWithoutXwing) }
            compose.onNodeWithText("Das Handy von Anna kann den Schutz gegen künftige Quantencomputer nicht.", substring = true).assertExists()
        }
        ask()
        compose.onNodeWithText("Abbrechen").performClick()
        compose.onNodeWithTag("shareWithoutXwing").assertDoesNotExist()
        assertEquals(listOf("share 1 ${anna.account}"), actions.calls)
        ask()
        compose.onNodeWithTag("shareWithoutXwing").performClick()
        compose.onNodeWithTag("shareWith").assertIsNotEnabled()
        assertEquals("share 1 ${anna.account} ohne X-Wing", actions.calls.last())
        assertEquals(3, actions.calls.size)
        compose.runOnIdle { actions.shared!!(ShareResult.Shared) }
        compose.onNodeWithTag("shareError").assertDoesNotExist()
    }

    // The other phone cannot open it any more: the form says so and offers to share it anew.
    @Test
    fun whatAPhoneCannotOpenCanBeSharedAnew() {
        var state by mutableStateOf(state(shares = SharesView(mapOf(1L to SharedWith("Anna", active = true, partnerWithoutXwing = true))), contacts = listOf(anna.copy(xwing = false))))
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(state, actions, now, zone, startRoute = Routes.edit(1)) } }
        compose.onNodeWithTag("shareWarning").performScrollTo().assertTextContains("Das Handy von Anna kann diesen Reminder nicht mehr öffnen", substring = true)
        compose.onNodeWithTag("shareRenew").performScrollTo().assertExists()
        compose.onNodeWithTag("shareWith").performScrollTo().assertIsEnabled()
        state = state(shares = shared(ShareProblem.XWING))
        compose.onNodeWithTag("shareWarning").performScrollTo().assertTextContains("den kann dieses Handy nicht", substring = true)
        compose.onNodeWithTag("shareWith").performScrollTo().assertIsEnabled()
        state = state(shares = shared())
        compose.onNodeWithTag("shareWith").assertDoesNotExist()
    }

    // What is typed but not saved would not be what the other person gets.
    @Test
    fun unsavedChangesAreSavedBeforeSharing() {
        show(state())
        openShare()
        compose.onNode(hasSetTextAction() and hasText("Bad")).performScrollTo().performTextReplacement("Bad putzen")
        compose.onNodeWithTag("shareWith").performScrollTo().assertIsNotEnabled()
    }

    // KRITISCH: a contact whose key no longer fits is not shared with.
    @Test
    fun aContactWithABrokenKeyCannotBeChosen() {
        show(state(contacts = listOf(anna.copy(xwing = null))))
        openShare()
        compose.onNodeWithTag("shareWith").performScrollTo().assertIsNotEnabled()
    }

    // KRITISCH: with a place there is no way to share, and the form says why.
    @Test
    fun aReminderWithAPlaceSaysWhyItIsNotShared() {
        show(state(bathroom.copy(arrival = Arrival(1, WhenAway.DROP))))
        openShare()
        compose.onNodeWithTag("shareProblem").assertTextContains("Ort", substring = true)
        compose.onNodeWithTag("shareWith").assertDoesNotExist()
    }

    @Test
    fun withoutTheCloudThereIsNoSharingAndSignedOutItSaysWhatIsMissing() {
        var state by mutableStateOf(state(cloud = null))
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(state, actions, now, zone, startRoute = Routes.edit(1)) } }
        compose.onNodeWithTag("foldShare").assertDoesNotExist()
        state = state(cloud = CloudStatus(CloudPhase.SignedOut))
        openShare()
        compose.onNodeWithTag("shareProblem").assertTextContains("Cloud-Backup", substring = true)
        state = state(contacts = emptyList())
        compose.onNodeWithTag("shareContacts").performScrollTo().assertExists()
    }

    // A place would tell the other phone when someone comes home: not offered while shared.
    @Test
    fun aSharedReminderOffersNoPlaceAndSaysWithWhom() {
        show(state(shares = shared(classic = true)))
        compose.onNodeWithText("Wenn ich ankomme").assertDoesNotExist()
        compose.onNodeWithText("Bei Ankunft").assertDoesNotExist()
        openShare()
        compose.onNodeWithTag("shareClassic").performScrollTo().assertTextContains("Android 17", substring = true)
        compose.onNodeWithTag("shareWith").assertDoesNotExist()
        assertEquals("opening it asks the server once", listOf("sync"), actions.calls)
    }

    @Test
    fun goneOnTheServerItCanBeSharedAgain() {
        show(state(shares = shared(ShareProblem.GONE)))
        // The fold is open by itself, because something is wrong.
        compose.onNodeWithTag("shareWarning").performScrollTo().assertTextContains("Nicht mehr geteilt", substring = true)
        compose.onNodeWithTag("shareWith").performScrollTo().assertIsEnabled()
    }

    // KRITISCH: Anna renames it while Kevin has the form open and changes something else. Saving
    // must not bring back the old title, on either phone.
    @Test
    fun savingKeepsWhatTheOtherPersonChangedMeanwhile() {
        var state by mutableStateOf(state(shares = shared()))
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(state, actions, now, zone, startRoute = Routes.edit(1)) } }
        // Nothing edited yet: her change shows at once.
        state = state(bathroom.copy(title = "Bad putzen"), shares = shared())
        compose.onNode(hasSetTextAction() and hasText("Bad putzen")).assertExists()
        compose.onNodeWithText("streng").performScrollTo().performClick()
        state = state(bathroom.copy(title = "Bad und Flur", schedule = Schedule.Daily(LocalTime.of(20, 0))), shares = shared())
        compose.waitForIdle()
        compose.onNodeWithText("Speichern").performClick()
        val saved = actions.saved.single()
        assertEquals("Bad und Flur", saved.title)
        assertEquals(Schedule.Daily(LocalTime.of(20, 0)), saved.schedule)
        assertEquals(Strictness.STRICT, saved.strictness)
    }

    @Test
    fun deletingSaysThatItStaysWithTheOtherPerson() {
        show(state(shares = shared()))
        compose.onNodeWithText("Löschen").performScrollTo().performClick()
        compose.onNodeWithText("geteilt mit Anna; dort bleibt er", substring = true).assertExists()
    }

    // --- Invitations ---

    private val invited = SharesView(invitations = listOf(ShareInvitation(7, "Anna", "Küche")))

    // KRITISCH: both buttons are locked until the answer is there: accepted twice there would be two reminders.
    @Test
    fun anInvitationIsAcceptedOnceAndShowsWhyItDidNotWork() {
        show(state(shares = invited), Routes.TODAY)
        compose.onNodeWithText("Anna möchte „Küche“ mit dir teilen.").assertExists()
        compose.onNodeWithTag("invitationAccept").performClick()
        compose.onNodeWithTag("invitationAccept").assertIsNotEnabled()
        compose.onNodeWithTag("invitationDecline").assertIsNotEnabled()
        compose.runOnIdle { actions.answer!!("Kein Netz.") }
        compose.onNodeWithTag("invitationError").assertTextEquals("Kein Netz.")
        compose.onNodeWithTag("invitationDecline").performClick()
        assertEquals(listOf("accept 7", "decline 7"), actions.calls)
    }

    @Test
    fun theInvitationAlsoShowsAboveTheReminderList() {
        show(state(shares = invited), Routes.REMINDERS)
        compose.onNodeWithTag("invitation7").assertExists()
    }

    // --- Lists ---

    @Test
    fun theCardSaysWithWhomAndWhatIsWrong() {
        var state by mutableStateOf(state(shares = shared()))
        compose.setContent { AvlTheme(dark = false) { AvlAppUi(state, actions, now, zone, startRoute = Routes.REMINDERS) } }
        compose.onNodeWithText("geteilt mit Anna").assertExists()
        compose.onNodeWithText("Abgleich", substring = true).assertDoesNotExist()
        state = state(shares = shared(ShareProblem.LOG))
        compose.onNodeWithText("Abgleich angehalten: Die Daten vom Server passen nicht zusammen", substring = true).assertExists()
        state = state(shares = shared(), cloud = CloudStatus(CloudPhase.Off))
        compose.onNodeWithText("Abgleich ruht", substring = true).assertExists()
        fun since(day: String, reason: String?) = SharesView(mapOf(1L to SharedWith("Anna", active = true, syncedAt = Instant.parse(day), reason = reason)))
        // A flight or a night without network is not mentioned (backend E-B3e-8); now is Tuesday.
        state = state(shares = since("2026-12-21T13:00:00Z", "Kein Netz."))
        compose.onNodeWithText("nicht abgeglichen", substring = true).assertDoesNotExist()
        state = state(shares = since("2026-12-21T12:00:00Z", "Dieses Gerät ist beim Server gesperrt."))
        compose.onNodeWithText("Seit Montag nicht abgeglichen: Dieses Gerät ist beim Server gesperrt.").assertExists()
        state = state(shares = since("2026-12-10T12:00:00Z", null))
        compose.onNodeWithText("Seit 10.12. nicht abgeglichen. Der Reminder läuft hier weiter.").assertExists()
        state = state(shares = shared(ShareProblem.GONE))
        compose.onNodeWithText("geteilt mit Anna").assertDoesNotExist()
        compose.onNodeWithText("Nicht mehr geteilt", substring = true).assertExists()
    }

    @Test
    fun whoDidItShowsInHeuteAndInTheHistory() {
        val done = Entry(bathroom, Occurrence(id = 4, reminderId = 1, dueAt = now, state = OccurrenceState.DONE, resolution = Resolution.BY_OTHER, resolvedAt = now))
        var route by mutableStateOf(Routes.TODAY)
        val state = state(
            shares = shared(), today = Today(emptyList(), emptyList(), listOf(done), emptyList()),
            history = listOf(HistoryDay(LocalDate.of(2026, 12, 22), listOf(done))),
        )
        compose.setContent {
            AvlTheme(dark = false) { androidx.compose.runtime.key(route) { AvlAppUi(state, actions, now, zone, startRoute = route) } }
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("erledigt von Anna"))
        // It was not done here, so there is nothing to take back.
        compose.onNode(hasTestTag("reopen4")).assertDoesNotExist()
        route = Routes.HISTORY
        compose.onNodeWithText("erledigt von Anna").assertExists()
    }

    @Test
    fun theHistorySaysWhichPointsTheOtherPersonTicked() {
        val list = bathroom.copy(checklist = listOf(ChecklistItem(1, "Spiegel"), ChecklistItem(2, "Boden")))
        val done = Entry(list, Occurrence(id = 4, reminderId = 1, dueAt = now, state = OccurrenceState.DONE, resolution = Resolution.GOAL, resolvedAt = now))
        val state = state(shares = shared(), history = listOf(HistoryDay(LocalDate.of(2026, 12, 22), listOf(done)))).copy(
            itemsDone = mapOf(4L to listOf(ItemDone(1, 4, 1, now, false), ItemDone(2, 4, 2, now, false, byOther = true))),
        )
        show(state, Routes.HISTORY)
        val time = Format.time(now, zone)
        compose.onNodeWithText("Spiegel $time, Boden $time (von Anna)", substring = true).assertExists()
    }
}
