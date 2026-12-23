package com.avlreminder.ui

import com.avlreminder.protokoll.Kontaktcode
import com.avlreminder.protokoll.Schluesselbund
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The contact code as QR code (B3d-1, E-B3d-4): drawn on one phone, read by the other's camera. */
class QrCodesTest {
    private val code = Kontaktcode("a1".repeat(16), Schluesselbund.erzeugen().person.oeffentlich.identitaet).text

    /**
     * [text] as a camera would see it in grey: [scale] pixels per module, a white quiet zone of
     * four modules, rows [pad] bytes longer than the image (like a camera's row stride).
     */
    private fun photo(text: String, scale: Int = 4, pad: Int = 16): Triple<ByteArray, Int, Int> {
        val m = QrCodes.matrix(text)
        val size = (m.width + 8) * scale
        val stride = size + pad
        val pixels = ByteArray(stride * size) { 0xFF.toByte() }
        for (y in 0 until m.height) for (x in 0 until m.width) {
            if (!m[x, y]) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                pixels[((y + 4) * scale + dy) * stride + (x + 4) * scale + dx] = 0
            }
        }
        return Triple(pixels, stride, size)
    }

    // KRITISCH: what one phone draws, the other reads back to the last character.
    @Test
    fun aDrawnContactCodeIsReadBackExactly() {
        val (pixels, stride, size) = photo(code)
        val read = QrCodes.read(pixels, stride, size, size)
        assertEquals(code, read)
        assertTrue(QrCodes.isContactCode(requireNotNull(read)))
    }

    @Test
    fun otherQrCodesAreNoContactCodes() {
        val (pixels, stride, size) = photo("https://example.org/avlr-kontakt:")
        assertFalse(QrCodes.isContactCode(requireNotNull(QrCodes.read(pixels, stride, size, size))))
        assertFalse(QrCodes.isContactCode("hallo"))
    }

    @Test
    fun aFrameWithoutCodeReadsNothing() {
        val size = 200
        assertNull(QrCodes.read(Random(7).nextBytes(size * size), size, size, size))
        assertNull(QrCodes.read(ByteArray(size * size) { 0xFF.toByte() }, size, size, size))
    }
}
