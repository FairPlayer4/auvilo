package com.avlreminder.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.ChecksumException
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.FormatException
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * QR codes for the contact codes (B3d, E-B3d-4) with ZXing core: drawing the own code and
 * reading one from a camera frame. Everything stays on the phone.
 */
object QrCodes {
    /** The modules of [text], one per cell, without a quiet zone (the screen draws it). */
    fun matrix(text: String): BitMatrix = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
    )

    /**
     * The text of a QR code in a grey image (the Y plane of a camera frame): [width] × [height]
     * pixels, rows [rowStride] bytes apart. Null = none found or unreadable; the next frame tries
     * again.
     *
     * About one contact code in a hundred has modules that look like a fourth corner mark. The plain
     * reader then picks the wrong three and finds nothing, however large the picture is; the second
     * try goes through the other combinations.
     */
    fun read(luminance: ByteArray, rowStride: Int, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(luminance, rowStride, height, 0, 0, width, height, false)
        val image = BinaryBitmap(HybridBinarizer(source))
        val hints = mapOf(DecodeHintType.TRY_HARDER to true)
        return found { QRCodeReader().decode(image, hints).text }
            ?: found { QRCodeMultiReader().decodeMultiple(image, hints).firstOrNull()?.text }
    }

    private inline fun found(read: () -> String?): String? = try {
        read()
    } catch (_: NotFoundException) {
        null
    } catch (_: ChecksumException) {
        null
    } catch (_: FormatException) {
        null
    }

    /** Only contact codes count; any other QR code in view is passed over. */
    fun isContactCode(text: String): Boolean = text.trim().startsWith(CONTACT_PREFIX)

    const val CONTACT_PREFIX = "avlr-kontakt:"
}
