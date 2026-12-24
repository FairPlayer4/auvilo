package com.avlreminder.alarm

import android.Manifest
import android.app.Application
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Size
import android.view.KeyEvent
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraXConfig
import androidx.camera.lifecycle.ExperimentalCameraProviderConfiguration
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.avlreminder.TestClock
import com.avlreminder.core.model.Occurrence
import com.avlreminder.core.model.OccurrenceState
import com.avlreminder.core.model.ProofKind
import com.avlreminder.core.model.ProofSpec
import com.avlreminder.core.model.Reminder
import com.avlreminder.core.model.Schedule
import com.avlreminder.graph
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.StreamConfigurationMapBuilder
import java.time.LocalTime
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The real proof camera in the real alarm screen while CameraX starts: pressing a volume key then
 * ended the app in the middle of an alarm (found in the emulator, 2026-12-24).
 */
@OptIn(ExperimentalCameraProviderConfiguration::class)
@RunWith(AndroidJUnit4::class)
class ProofCameraStartTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo = context.graph.repository

    /** CameraX starts on this executor: held back, the camera stays "starting" until [HeldExecutor.release]. */
    private val cameraThread = HeldExecutor()

    @Before
    fun setUp() {
        TestClock.at()
        ShadowLooper.idleMainLooper()
        shadowOf(context as Application).grantPermissions(Manifest.permission.CAMERA)
        endCameraX() // left over from another test in this JVM
        ProcessCameraProvider.configureInstance(
            CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig()).setCameraExecutor(cameraThread).build(),
        )
    }

    @After
    fun tearDown() {
        cameraThread.release()
        endCameraX()
        cameraThread.end()
        TestClock.reset()
    }

    /** With an open camera CameraX always takes 2 s to end (its own timeout), hence the wide limit. */
    private fun endCameraX() {
        val ended = ProcessCameraProvider.shutdown()
        repeat(1_000) {
            if (ended.isDone) return
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        error("CameraX does not end")
    }

    private fun addCamera() {
        val sizes = arrayOf(Size(320, 240), Size(640, 480), Size(1280, 720))
        val map = StreamConfigurationMapBuilder.newBuilder()
        sizes.forEach { size ->
            map.addOutputSize(size)
            map.addOutputSize(HAL_BLOB, size)
            map.addOutputSize(ImageFormat.YUV_420_888, size)
            map.addOutputSize(ImageFormat.PRIVATE, size)
        }
        val camera = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(camera).apply {
            set(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK)
            set(CameraCharacteristics.SENSOR_ORIENTATION, 90)
            set(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL, CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY)
            set(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES, intArrayOf(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE))
            set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP, map.build())
        }
        shadowOf(context.getSystemService(CameraManager::class.java)).addCamera("0", camera)
    }

    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun AlarmActivity.pressVolumeDown() {
        assertNotNull("the preview is on screen", shutterKeys.shutter)
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN)))
    }

    /** Opens the alarm of a reminder with photo proof and goes on to the camera. */
    private fun atTheCamera(test: (ActivityScenario<AlarmActivity>) -> Unit) {
        val o = runBlocking {
            val id = repo.saveReminder(
                Reminder(
                    title = "Katzenbrunnen", schedule = Schedule.Daily(LocalTime.of(18, 0)), createdAt = TestClock.now(),
                    proof = ProofSpec(ProofKind.EVIDENCE, photo = true),
                ),
            )
            repo.saveOccurrence(Occurrence(reminderId = id, dueAt = TestClock.now().minusSeconds(60), state = OccurrenceState.DUE))
        }
        ActivityScenario.launch<AlarmActivity>(AlarmActivity.intent(context, o)).use { scenario ->
            compose.waitUntil(5_000) { shown("Erledigt") }
            compose.onNodeWithText("Erledigt").performClick()
            compose.waitUntil(5_000) { shown("Foto") }
            compose.waitForIdle()
            test(scenario)
        }
    }

    @Test
    fun whileTheCameraStartsTheVolumeKeyIsTakenWithoutAPhoto() {
        addCamera()
        atTheCamera { scenario ->
            scenario.onActivity { it.pressVolumeDown() }
            compose.onNodeWithText("Kamera startet …").assertIsNotEnabled()

            cameraThread.release()
            compose.waitUntil(10_000) { shown("Foto aufnehmen") }
            compose.onNodeWithText("Foto aufnehmen").assertIsEnabled()
        }
    }

    @Test
    fun withoutACameraTheScreenSaysSoAndTheKeyIsStillTaken() = atTheCamera { scenario ->
        cameraThread.release()
        compose.waitUntil(10_000) { shown("Kamera nicht verfügbar") }
        compose.onNodeWithText("Kamera nicht verfügbar").assertIsNotEnabled()
        scenario.onActivity { it.pressVolumeDown() }
        compose.onNodeWithText("Kamera nicht verfügbar").assertExists()
    }
}

/** JPEG as the camera driver reports it; the map translates it to [ImageFormat.JPEG]. */
private const val HAL_BLOB = 0x21

private class HeldExecutor : Executor {
    private val thread = Executors.newSingleThreadExecutor()
    private var held: MutableList<Runnable>? = mutableListOf()

    @Synchronized
    override fun execute(task: Runnable) {
        held?.add(task) ?: thread.execute(task)
    }

    @Synchronized
    fun release() {
        held?.forEach(thread::execute)
        held = null
    }

    fun end() {
        thread.shutdown()
        thread.awaitTermination(5, TimeUnit.SECONDS)
    }
}
