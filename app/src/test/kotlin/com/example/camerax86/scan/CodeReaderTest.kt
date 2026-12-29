package com.example.camerax86.scan

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Random
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val WIDTH = 1280
private const val HEIGHT = 960
private const val TEXT = "https://example.com/some/path?x=123456"

class CodeReaderTest {
    /** A noisy, slightly blurred camera picture with a code of [size] pixels in the middle. */
    private fun picture(size: Int, degrees: Double, inverted: Boolean = false, stride: Int = WIDTH): ByteArray {
        val code = QRCodeWriter().encode(TEXT, BarcodeFormat.QR_CODE, 0, 0)
        val angle = Math.toRadians(degrees)
        val sharp = FloatArray(WIDTH * HEIGHT) {
            val fromCentreX = it % WIDTH - WIDTH / 2
            val fromCentreY = it / WIDTH - HEIGHT / 2
            val x = floor(((fromCentreX * cos(angle) + fromCentreY * sin(angle)) / size + 0.5) * code.width).toInt()
            val y = floor(((-fromCentreX * sin(angle) + fromCentreY * cos(angle)) / size + 0.5) * code.height).toInt()
            val dark = x in 0 until code.width && y in 0 until code.height && code[x, y]
            if (dark != inverted) 40f else 200f
        }
        val random = Random(1)
        // The camera leaves out the unused end of the last row.
        return ByteArray(stride * (HEIGHT - 1) + WIDTH).also { pixels ->
            for (y in 1 until HEIGHT - 1) for (x in 1 until WIDTH - 1) {
                val at = y * WIDTH + x
                val soft = (sharp[at] * 2 + sharp[at - 1] + sharp[at + 1] + sharp[at - WIDTH] + sharp[at + WIDTH]) / 6
                pixels[y * stride + x] = (soft + random.nextGaussian() * 6).toInt().coerceIn(0, 255).toByte()
            }
        }
    }

    private fun read(pixels: ByteArray, stride: Int = WIDTH) = CodeReader().read(pixels, stride, WIDTH, HEIGHT)

    @Test fun nearAndFarAtAnyAngle() {
        for (size in listOf(160, 250, 400, 600, 800, 900)) for (degrees in listOf(0.0, 12.0, 90.0)) {
            assertEquals("$size pixels at $degrees degrees", TEXT, read(picture(size, degrees)))
        }
    }

    @Test fun lightOnDark() {
        for (size in listOf(250, 800)) assertEquals("$size pixels", TEXT, read(picture(size, 5.0, inverted = true)))
    }

    @Test fun rowsWithUnusedEnds() = assertEquals(TEXT, read(picture(400, 90.0, stride = 1344), stride = 1344))

    @Test fun nothingThere() = assertNull(read(ByteArray(WIDTH * HEIGHT) { (it * 31 % 200).toByte() }))
}
