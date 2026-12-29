package com.example.camerax86.scan

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Finds a QR code in the brightness of a picture, at any angle. ZXing misses codes that fill the
 * picture, because it compares each spot only with its close surroundings. So it also gets to see
 * smaller versions. Not for several threads at once.
 */
class CodeReader {
    private val reader = QRCodeReader()
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)

    /** @param stride how far apart the rows start, which can be more than [width] */
    fun read(pixels: ByteArray, stride: Int, width: Int, height: Int): String? {
        // The middle one first, because it finds most of them and is quicker than the full size.
        val half = halved(pixels, stride, width, height)
        return readOne(half, width / 2, width / 2, height / 2)
            ?: readOne(halved(half, width / 2, width / 2, height / 2), width / 4, width / 4, height / 4)
            ?: readOne(pixels, stride, width, height)
    }

    private fun readOne(pixels: ByteArray, stride: Int, width: Int, height: Int): String? {
        val picture = BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(pixels, stride, height, 0, 0, width, height, false)))
        return decode(picture) ?: run {
            // Light on dark, like on screens with a dark theme.
            runCatching { picture.blackMatrix.flip() }.getOrElse { return null }
            decode(picture)
        }
    }

    /** Damaged codes can cause all kinds of exceptions, not just ZXing's own. */
    private fun decode(picture: BinaryBitmap): String? = try {
        reader.decode(picture, hints).text?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    private fun halved(pixels: ByteArray, stride: Int, width: Int, height: Int): ByteArray {
        val half = ByteArray((width / 2) * (height / 2))
        var to = 0
        for (y in 0 until height / 2) {
            var at = 2 * y * stride
            for (x in 0 until width / 2) {
                val sum = (pixels[at].toInt() and 0xFF) + (pixels[at + 1].toInt() and 0xFF) +
                    (pixels[at + stride].toInt() and 0xFF) + (pixels[at + stride + 1].toInt() and 0xFF)
                half[to++] = (sum shr 2).toByte()
                at += 2
            }
        }
        return half
    }
}
