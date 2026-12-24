package com.avlreminder.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the proof camera takes a photo, and that an error on the way ends neither the app nor the shutter. */
class PhotoShutterTest {
    private var photos = 0
    private val errors = mutableListOf<Exception>()
    private val shutter = PhotoShutter()

    private fun press(shoot: () -> Unit = { photos++ }) = shutter.release({ errors += it }, shoot)

    @Test
    fun onlyAReadyCameraTakesAPhoto() {
        press()
        shutter.camera = CameraStart.UNAVAILABLE
        press()
        assertEquals(0, photos)
        assertFalse(shutter.busy)

        shutter.camera = CameraStart.READY
        press()
        assertEquals(1, photos)
    }

    @Test
    fun aSecondPressWaitsUntilTheFirstPhotoIsDone() {
        shutter.camera = CameraStart.READY
        press()
        press()
        assertEquals(1, photos)
        assertTrue(shutter.busy)

        shutter.failed()
        press()
        assertEquals(2, photos)
    }

    @Test
    fun anErrorOnReleaseIsReportedAndTheNextPressWorks() {
        shutter.camera = CameraStart.READY
        press { throw IllegalStateException("Camera not initialized.") }
        assertEquals(listOf("Camera not initialized."), errors.map { it.message })
        assertFalse(shutter.busy)

        press()
        assertEquals(1, photos)
    }
}
