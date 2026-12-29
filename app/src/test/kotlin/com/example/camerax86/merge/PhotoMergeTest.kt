package com.example.camerax86.merge

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val WIDTH = 1024
private const val HEIGHT = 768

private class FakePicture(override val width: Int = WIDTH, override val height: Int = HEIGHT) : Picture {
    val pixels = IntArray(width * height)
    override fun read(y: Int, rows: Int, into: IntArray) { pixels.copyInto(into, 0, y * width, (y + rows) * width) }
    override fun write(y: Int, rows: Int, from: IntArray) { from.copyInto(pixels, y * width, 0, rows * width) }
    fun green(x: Int, y: Int) = pixels[y * width + x] shr 8 and 0xFF
}

/** How much light comes from a spot: bumps of all sizes and a few hard edges. */
private fun light(x: Double, y: Double): Double {
    val waves = sin(x / 11) * cos(y / 17) + sin(x / 47 + y / 31) + cos(x / 83 - y / 59)
    val edge = if ((x / 90).toInt() % 3 == 1 && (y / 70).toInt() % 3 == 1) 0.5 else 1.0
    return (0.3 + 0.08 * waves) * edge
}

/**
 * A photo of it from a hand that moved by [dx] and [dy] and turned by [degrees].
 *
 * @param exposure 1 is right, more is brighter
 */
private fun photo(
    dx: Double = 0.0, dy: Double = 0.0, degrees: Double = 0.0, exposure: Double = 1.0, noise: Double = 0.0, seed: Long = 1,
    scene: (Double, Double) -> Double = ::light
) = FakePicture().apply {
    val random = Random(seed)
    val angle = degrees * PI / 180
    for (y in 0 until height) for (x in 0 until width) {
        val fromCentreX = x - width / 2.0 - dx
        val fromCentreY = y - height / 2.0 - dy
        val seen = scene(
            fromCentreX * cos(angle) + fromCentreY * sin(angle) + width / 2.0,
            -fromCentreX * sin(angle) + fromCentreY * cos(angle) + height / 2.0
        )
        val value = (seen * exposure).coerceIn(0.0, 1.0).pow(1 / 2.2) * 255 + random.nextGaussian() * noise
        val byte = (value + 0.5).toInt().coerceIn(0, 255)
        pixels[y * width + x] = (0xFF shl 24) or (byte shl 16) or (byte shl 8) or byte
    }
}

/** How far apart they are on average, leaving out the borders. */
private fun differenceBetween(a: FakePicture, b: FakePicture, xs: IntRange = 40 until WIDTH - 40, ys: IntRange = 40 until HEIGHT - 40): Double {
    var sum = 0.0
    for (y in ys) for (x in xs) sum += (a.green(x, y) - b.green(x, y)).toDouble().pow(2)
    return sqrt(sum / (xs.count() * ys.count()))
}

class PhotoMergeTest {
    private val result = FakePicture()

    private fun movementOf(other: FakePicture): Movement {
        val first = shrink(photo()).luma
        val moved = shrink(other).luma
        return findMovement(ToneMatch(first, moved).apply(first), moved)
    }

    /** In pixels of the photo, at the corners too. */
    private fun assertMoved(dx: Double, dy: Double, degrees: Double, movement: Movement) {
        val angle = degrees * PI / 180
        for (x in listOf(10, 128, 246)) for (y in listOf(10, 96, 182)) {
            val fromCentreX = x - 127.5
            val fromCentreY = y - 95.5
            assertEquals("x at $x,$y", dx + SHRINK * (fromCentreX * (cos(angle) - 1) - fromCentreY * sin(angle)),
                SHRINK * movement.dx(x.toFloat(), y.toFloat()).toDouble(), 0.5)
            assertEquals("y at $x,$y", dy + SHRINK * (fromCentreX * sin(angle) + fromCentreY * (cos(angle) - 1)),
                SHRINK * movement.dy(x.toFloat(), y.toFloat()).toDouble(), 0.5)
        }
    }

    @Test fun findsNoMovement() = assertMoved(0.0, 0.0, 0.0, movementOf(photo(noise = 4.0, seed = 2)))

    @Test fun findsMovementsSmallerThanAPixel() = assertMoved(2.5, -1.3, 0.0, movementOf(photo(2.5, -1.3)))

    @Test fun findsLargeMovementsAndTurns() = assertMoved(-37.0, 22.6, 0.4, movementOf(photo(-37.0, 22.6, 0.4, noise = 4.0)))

    @Test fun findsMovementInADarkerOrBrighterPhoto() {
        assertMoved(9.4, 5.2, 0.2, movementOf(photo(9.4, 5.2, 0.2, exposure = 0.25)))
        assertMoved(9.4, 5.2, 0.2, movementOf(photo(9.4, 5.2, 0.2, exposure = 4.0)))
    }

    @Test fun averagingRemovesNoise() {
        val clean = photo()
        val photos = List(6) { photo(it * 3.3, it * -2.1, it * 0.05, noise = 8.0, seed = it + 1L) }
        merge(photos, MergeKind.AVERAGE, result)
        val before = differenceBetween(photos[0], clean)
        val after = differenceBetween(result, clean)
        assertTrue("$before became $after", after < before / 2)
    }

    @Test fun averagingLeavesOutWhatMoved() {
        fun withBall(at: Double) = photo(noise = 3.0, seed = at.toLong()) { x, y ->
            if ((x - at).pow(2) + (y - 300).pow(2) < 40 * 40) 0.9 else light(x, y)
        }
        val photos = List(4) { withBall(300.0 + it * 120) }
        merge(photos, MergeKind.AVERAGE, result)
        // The ball where it was at first, and none of the others.
        val expected = photo { x, y -> if ((x - 300).pow(2) + (y - 300).pow(2) < 40 * 40) 0.9 else light(x, y) }
        for (i in 0..3) {
            val around = 300 + i * 120 - 60..300 + i * 120 + 60
            val difference = differenceBetween(result, expected, around, 240..360)
            assertTrue("$difference at ball $i", difference < 4)
        }
    }

    @Test fun samePhotosStayTheSame() {
        val photo = photo()
        merge(List(3) { photo }, MergeKind.AVERAGE, result)
        assertTrue(differenceBetween(result, photo) < 0.6)
        merge(List(3) { photo }, MergeKind.EXPOSURES, result)
        assertTrue(differenceBetween(result, photo) < 0.8)
    }

    @Test fun exposuresBringBackHighlightsAndShadows() {
        // A bright window on the right, far beyond what one photo can hold.
        val scene = { x: Double, y: Double -> light(x, y) * if (x > 600) 6.0 else 0.15 }
        val photos = listOf(1.0, 0.25, 4.0).mapIndexed { i, exposure ->
            photo(i * 4.2, i * -3.1, exposure = exposure, noise = 1.0, seed = i + 1L, scene = scene)
        }
        merge(photos, MergeKind.EXPOSURES, result)
        fun contrast(picture: FakePicture, xs: IntRange): Double {
            val values = (100 until 600).flatMap { y -> xs.map { picture.green(it, y).toDouble() } }
            val mean = values.average()
            return sqrt(values.sumOf { (it - mean).pow(2) } / values.size)
        }
        val window = 700..900
        val room = 100..500
        assertTrue(contrast(result, window) > 1.3 * contrast(photos[0], window))
        assertTrue(contrast(result, room) > 1.2 * contrast(photos[0], room))
        val brightness = { xs: IntRange -> xs.map { result.green(it, 400) }.average() }
        assertTrue("the window has to stay the brighter one", brightness(window) > brightness(room))
    }

    @Test fun toneMatchCoversEverythingThatCouldBeRight() {
        val normal = shrink(photo(exposure = 4.0)).luma // partly white
        val dark = shrink(photo(exposure = 1.0)).luma
        val tones = ToneMatch(normal, dark)
        assertEquals(1f, tones.highest[255] + (1 - dark.values.max()), 0.01f)
        assertTrue(tones.highest[255] - tones.lowest[255] > 0.1f)
        assertTrue(abs(tones.highest[150] - tones.lowest[150]) < 0.03f)
    }
}
