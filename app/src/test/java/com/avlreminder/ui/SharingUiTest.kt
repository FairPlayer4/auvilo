package com.avlreminder.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.cloud.CloudIdentity
import com.avlreminder.cloud.CloudPhase
import com.avlreminder.cloud.CloudStatus
import com.avlreminder.cloud.Contact
import com.avlreminder.protokoll.Schluesselbund
import com.avlreminder.ui.screens.CloudActions
import com.avlreminder.ui.screens.CloudBackupSetting
import com.avlreminder.ui.screens.SharingScreen
import com.avlreminder.ui.theme.AvlTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** "Einstellungen → Cloud → Teilen" (B3d-1, E-B3d-4): own code, adding and removing contacts. */
@RunWith(AndroidJUnit4::class)
class SharingUiTest {
    @get:Rule
    val compose = createComposeRule()

    private class Recorder : CloudActions {
        val calls = mutableListOf<String>()
        override fun setEnabled(on: Boolean) { calls += "enabled $on" }
        override fun signIn() { calls += "signIn" }
        override fun continueSetup() { calls += "continue" }
        override fun confirmKey(writtenDown: Boolean) { calls += "confirm $writtenDown" }
        override fun submitKey(text: String?) { calls += "key $text" }
        override fun saveKey() { calls += "saveKey" }
        override fun fetchKey() { calls += "fetchKey" }
        override fun backUp() { calls += "backUp" }
        override fun sendDiagnosis() { calls += "diagnosis" }
        override fun answerOverwrite(yes: Boolean) { calls += "overwrite $yes" }
        override fun check() { calls += "check" }
        override fun backUpAndCheck() { calls += "backUpAndCheck" }
        override fun restore() { calls += "restore" }
        override fun answerRestore(yes: Boolean) { calls += "restore $yes" }
        override fun answerBrake(yes: Boolean) { calls += "brake $yes" }
        override fun deleteBackup() { calls += "deleteBackup" }
        override fun signOut() { calls += "signOut" }
        override fun deleteAccount() { calls += "deleteAccount" }
        override fun cancelDeletion() { calls += "cancelDeletion" }
        override fun resetPhone() { calls += "resetPhone" }
        override fun askInvitation(identifier: String?) { calls += "invite $identifier" }
        override fun openSharing() { calls += "openSharing" }
        override fun addContact(code: String, name: String) { calls += "add $code $name" }
        override fun deleteContact(account: String) { calls += "delete $account" }
    }

    private val fingerprint = Schluesselbund.erzeugen().person.oeffentlich.identitaet.text
    private val ready = CloudPhase.Ready("a1".repeat(16), "d1".repeat(16), fingerprint, unlocked = true)
    private val anna = Contact("b2".repeat(16), "Anna", "AB12", xwing = true)

    private fun show(
        status: CloudStatus = CloudStatus(ready),
        contacts: List<Contact> = emptyList(),
        pasteCode: Boolean = false,
    ): Recorder {
        val actions = Recorder()
        compose.setContent { AvlTheme(dark = false) { SharingScreen(status, contacts, actions, pasteCode, onBack = {}) } }
        return actions
    }

    // KRITISCH: opening "Teilen" brings the identity up to date once, not at every redraw.
    @Test
    fun openingSharingBringsTheIdentityUpToDateOnce() {
        var status by mutableStateOf(CloudStatus(ready))
        val actions = Recorder()
        compose.setContent { AvlTheme(dark = false) { SharingScreen(status, emptyList(), actions, false, onBack = {}) } }
        compose.waitForIdle()
        status = CloudStatus(CloudPhase.Busy("Für Teilen einrichten …"))
        compose.waitForIdle()
        status = CloudStatus(ready, notes = listOf("fertig"))
        compose.waitForIdle()
        assertEquals(listOf("openSharing"), actions.calls)
    }

    // The own code and fingerprint stay on screen while a step runs.
    @Test
    fun theOwnCodeShowsWithItsFingerprintAlsoWhileBusy() {
        var status by mutableStateOf(CloudStatus(ready))
        compose.setContent { AvlTheme(dark = false) { SharingScreen(status, emptyList(), Recorder(), false, onBack = {}) } }
        compose.onNodeWithTag("sharingQr").assertExists()
        compose.onNodeWithTag("sharingFingerprint").assertTextEquals(fingerprint)
        status = CloudStatus(CloudPhase.Busy("Für Teilen einrichten …"))
        compose.waitForIdle()
        compose.onNodeWithTag("sharingQr").assertExists()
        compose.onNodeWithText("Für Teilen einrichten …").assertExists()
    }

    // KRITISCH: a code becomes a contact only with a name, and the name goes with it.
    @Test
    fun aPastedCodeIsAddedWithItsName() {
        val actions = show(pasteCode = true)
        compose.onNodeWithTag("sharingPasteTake").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("sharingPaste").performScrollTo().performTextInput("  avlr-kontakt:x ")
        compose.onNodeWithTag("sharingPasteTake").performScrollTo().performClick()
        compose.onNodeWithTag("contactNameSave").assertIsNotEnabled()
        compose.onNodeWithTag("contactName").performTextInput(" Anna ")
        compose.onNodeWithTag("contactNameSave").performClick()
        assertEquals(listOf("openSharing", "add avlr-kontakt:x Anna"), actions.calls)
        compose.onNodeWithTag("contactName").assertDoesNotExist()
    }

    @Test
    fun theNameIsCutAtItsLimit() {
        val actions = show(pasteCode = true)
        compose.onNodeWithTag("sharingPaste").performScrollTo().performTextInput("avlr-kontakt:x")
        compose.onNodeWithTag("sharingPasteTake").performScrollTo().performClick()
        compose.onNodeWithTag("contactName").performTextInput("x".repeat(CloudIdentity.MAX_NAME + 5))
        compose.onNodeWithTag("contactNameSave").performClick()
        assertEquals("add avlr-kontakt:x ${"x".repeat(CloudIdentity.MAX_NAME)}", actions.calls.last())
    }

    // KRITISCH (E-B3d-4): typing in a code is only for the debug build; the release build scans.
    @Test
    fun withoutTheDebugBuildThereIsNoFieldForACode() {
        show(pasteCode = false)
        compose.onNodeWithTag("sharingPaste").assertDoesNotExist()
        compose.onNodeWithTag("sharingScan").performScrollTo().assertExists()
    }

    // Without the camera permission, scanning first asks for it.
    @Test
    fun scanningAsksForTheCameraFirst() {
        show()
        compose.onNodeWithTag("sharingScan").performScrollTo().performClick()
        compose.onNodeWithTag("sharingCameraAllow").performScrollTo().assertExists()
        compose.onNodeWithTag("sharingScanCancel").performScrollTo().performClick()
        compose.onNodeWithTag("sharingScan").performScrollTo().assertExists()
    }

    // KRITISCH: what kind of key a contact offers shows, and a broken one asks for a new scan.
    @Test
    fun contactsShowTheirKindOfKey() {
        show(
            contacts = listOf(
                anna,
                Contact("c3".repeat(16), "Bernd", "CD34", xwing = false),
                Contact("d4".repeat(16), "", "EF56", xwing = null),
            ),
        )
        compose.onAllNodesWithTag("contact").assertCountEquals(3)
        compose.onNodeWithText("Mit Post-Quanten-Schutz").assertExists()
        compose.onNodeWithText("Klassisch: ein Gerät der Person ist älter als Android 17").assertExists()
        compose.onNodeWithText("Schlüssel ungültig: bitte erneut scannen").performScrollTo()
        compose.onNodeWithText("Ohne Namen").assertExists()
    }

    // Removing asks first; cancelling keeps the contact.
    @Test
    fun removingAContactAsksFirst() {
        val actions = show(contacts = listOf(anna))
        compose.onNodeWithTag("contactRemove").performScrollTo().performClick()
        compose.onNodeWithText("Abbrechen").performClick()
        compose.onNodeWithTag("contactRemove").performScrollTo().performClick()
        compose.onNodeWithTag("contactRemoveConfirm").performClick()
        assertEquals(listOf("openSharing", "delete ${anna.account}"), actions.calls)
    }

    @Test
    fun notesAndErrorsShow() {
        show(CloudStatus(ready, notes = listOf("„Anna“ ist als Kontakt gespeichert."), error = "Kein gültiger Kontaktcode (x)."))
        compose.onNodeWithTag("sharingNote").assertTextEquals("„Anna“ ist als Kontakt gespeichert.")
        compose.onNodeWithTag("sharingError").assertExists()
    }

    // ---- Under Cloud ----

    private fun showSetting(phase: CloudPhase, onSharing: () -> Unit = {}) {
        compose.setContent {
            AvlTheme(dark = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) { CloudBackupSetting(CloudStatus(phase), Recorder(), onSharing) }
            }
        }
    }

    @Test
    fun cloudLeadsToSharing() {
        var opened = 0
        showSetting(ready) { opened++ }
        compose.onNodeWithTag("cloudSharing").performScrollTo().performClick()
        assertEquals(1, opened)
    }

    // KRITISCH (E-B3-2): a difference between the server's device list and the signed log shows
    // under Cloud, and only then.
    @Test
    fun aDeviceLogDifferenceShowsUnderCloud() {
        showSetting(ready.copy(logMismatch = 2))
        compose.onNodeWithTag("cloudLogMismatch").performScrollTo().assertExists()
    }

    @Test
    fun withoutDifferenceNoHint() {
        showSetting(ready)
        compose.onNodeWithTag("cloudLogMismatch").assertDoesNotExist()
    }
}
