package com.avlreminder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The contact code as QR code (B3d-1, E-B3d-4): drawn on one phone, read by the other's camera. */
class QrCodesTest {
    // Fixed, not from a new key each time: with a random one this was red about once in a hundred runs.
    private val codes = listOf(
        "7Z3KQ9M2XW4T8RBN5VJH6CDPGE",
        // The plain reader does not find these two in a straight picture of any size.
        "ZJCQ1WM7BAXDSKG34B7A27A5JF", "GADH0ZX9T9F5TGDQNC3JXXSDYN",
    ).map { "avlr-kontakt:1:${"a1".repeat(16)}:$it" }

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
        for (code in codes) for (scale in listOf(3, 4, 6)) {
            val (pixels, stride, size) = photo(code, scale)
            val read = QrCodes.read(pixels, stride, size, size)
            assertEquals("$scale pixels per module", code, read)
            assertTrue(QrCodes.isContactCode(requireNotNull(read)))
        }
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
