package com.avlreminder.voice

import android.Manifest
import android.app.Application
import android.os.Bundle
import android.speech.SpeechRecognizer
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSpeechRecognizer

/** Die Schnellerinnerung als Activity: was beim Drehen und beim zweiten Tipp aufs Widget geschieht. */
@RunWith(AndroidJUnit4::class)
class VoiceActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
    }

    private fun open(): ActivityScenario<VoiceActivity> = ActivityScenario.launch<VoiceActivity>(VoiceActivity.intent(context)).also { ShadowLooper.idleMainLooper() }

    /** Die Erkennung liefert ein Stück; bis "Fertig" ist es ein Zwischenstand. */
    private fun say(text: String) {
        val results = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }
        shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnPartialResults(results)
        ShadowLooper.idleMainLooper()
    }

    private fun finishListening(text: String) {
        compose.onNodeWithText("Fertig").performClick()
        ShadowLooper.idleMainLooper()
        val results = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }
        shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnResults(results)
        ShadowLooper.idleMainLooper()
    }

    // KRITISCH: Drehen oder ein Wechsel des Farbschemas verliert das Gesagte nicht und nimmt nicht ungefragt auf.
    @Test
    fun `nach dem Neuaufbau steht die Zusammenfassung noch da`() {
        open().use { scenario ->
            finishListening("Zeit in 20 Minuten Name Tee")
            compose.onNodeWithText("in 20 min").assertExists()
            repeat(2) { scenario.recreate() }
            ShadowLooper.idleMainLooper()
            compose.onNodeWithText("Tee").assertExists()
            compose.onNodeWithText("Höre zu …").assertDoesNotExist()
        }
    }

    @Test
    fun `beim Zuhoeren gedreht wird aus dem bisher Gesagten die Zusammenfassung`() {
        open().use { scenario ->
            say("Zeit in 20 Minuten Name Tee")
            scenario.recreate()
            compose.onNodeWithText("in 20 min").assertExists()
        }
    }

    @Test
    fun `noch nichts gesagt hoert sie nach dem Neuaufbau weiter zu`() {
        open().use { scenario ->
            scenario.recreate()
            compose.onNodeWithText("Höre zu …").assertExists()
        }
    }

    // Anf. 7.35: Ein Tipp aufs Widget hört sofort zu, auch wenn das letzte Ergebnis noch offen ist.
    @Test
    fun `ein neuer Tipp aufs Widget hoert neu zu`() {
        open().use { scenario ->
            finishListening("Zeit in 20 Minuten Name Tee")
            scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, VoiceActivity.intent(context)) }
            ShadowLooper.idleMainLooper()
            compose.onNodeWithText("Höre zu …").assertExists()
            compose.onNodeWithText("in 20 min").assertDoesNotExist()
        }
    }
}
