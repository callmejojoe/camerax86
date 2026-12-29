package com.example.camerax86.processing

import java.io.BufferedReader
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** How many steps of red, green and blue the graphics chip gets. 33 and up lose nothing you could see. */
const val LUT_STEPS = 32

private const val MAX_CUBE = 129
private const val MAX_CURVE = 65536

/** What kind of picture a LUT was made for. */
enum class LutInput {
    /** Finished pictures, like those of a phone. */
    PICTURE,
    /** Scanned film. Resolve's film looks want this, so the picture is converted to it. */
    CINEON,
    /** The flat footage of some other camera. That can't be made from a finished picture. */
    OTHER_LOG
}

/**
 * A LUT in the .cube format of Adobe and Resolve: a curve for each colour, a cube of colours, or a
 * curve and then a cube.
 *
 * @param about what it says about itself in its title and comments
 */
class CubeFile private constructor(private val curve: Table?, private val cube: Table?, private val about: String) {
    /** @param values red, green and blue of every entry, and in a cube red changes the fastest */
    private class Table(val size: Int, val values: FloatArray, val from: FloatArray, val to: FloatArray) {
        /** Where this lies among the entries. */
        fun place(value: Float, channel: Int) =
            ((value - from[channel]) / (to[channel] - from[channel])).coerceIn(0f, 1f) * (size - 1)
    }

    /** @param name of the file, which sometimes says more than what is in it */
    fun input(name: String = ""): LutInput {
        val input = about.lines().filter { "input" in it }.ifEmpty { listOf(about) }.joinToString(" ")
        val words = "$input ${name.lowercase()}".replace('_', ' ')
        return when {
            "cineon" in words -> LutInput.CINEON
            OtherLog.containsMatchIn(words) -> LutInput.OTHER_LOG
            else -> LutInput.PICTURE
        }
    }

    private val isForCinema get() = "p3" in about && "gamma 2.6" in about

    /** What the file itself makes of a colour. */
    fun at(red: Float, green: Float, blue: Float): FloatArray {
        val color = floatArrayOf(red, green, blue)
        if (curve != null) for (c in 0..2) {
            val place = curve.place(color[c], c)
            val low = place.toInt().coerceAtMost(curve.size - 2)
            val before = curve.values[low * 3 + c]
            color[c] = before + (curve.values[(low + 1) * 3 + c] - before) * (place - low)
        }
        if (cube == null) return color
        val places = FloatArray(3) { cube.place(color[it], it) }
        val lows = IntArray(3) { places[it].toInt().coerceAtMost(cube.size - 2) }
        val result = FloatArray(3)
        for (corner in 0..7) {
            var weight = 1f
            var entry = 0
            var stride = 1
            for (c in 0..2) {
                val high = corner shr c and 1
                val part = places[c] - lows[c]
                weight *= if (high == 1) part else 1 - part
                entry += (lows[c] + high) * stride
                stride *= cube.size
            }
            if (weight > 0) for (c in 0..2) result[c] += weight * cube.values[entry * 3 + c]
        }
        return result
    }

    /**
     * From one finished picture to another, whatever the file expects and gives. Red, green, blue and
     * opaque for each step, with the steps of blue side by side as [LookShader] wants them.
     */
    fun toTable(input: LutInput = input()): ByteArray {
        val film = input == LutInput.CINEON
        fun convert(red: Float, green: Float, blue: Float): FloatArray {
            val color = if (film) at(cineon(toLight(red)), cineon(toLight(green)), cineon(toLight(blue)))
            else at(red, green, blue)
            if (!film && !isForCinema) return color
            val light = FloatArray(3) { if (isForCinema) color[it].coerceAtLeast(0f).pow(2.6f) else toLight(color[it]) }
            return if (isForCinema) cinemaToScreen(light) else light
        }
        // White on film is darker than the screen's, where it would look grey.
        val white = if (film) 1 / convert(1f, 1f, 1f).max().coerceAtLeast(0.1f) else 1f
        val table = ByteArray(LUT_STEPS * LUT_STEPS * LUT_STEPS * 4)
        val last = LUT_STEPS - 1f
        for (blue in 0 until LUT_STEPS) for (green in 0 until LUT_STEPS) for (red in 0 until LUT_STEPS) {
            val color = convert(red / last, green / last, blue / last)
            val at = (green * LUT_STEPS * LUT_STEPS + blue * LUT_STEPS + red) * 4
            for (c in 0..2) {
                val value = if (film || isForCinema) fromLight(color[c] * white) else color[c]
                table[at + c] = (value.coerceIn(0f, 1f) * 255).roundToInt().toByte()
            }
            table[at + 3] = -1
        }
        return table
    }

    companion object {
        private val OtherLog = Regex("""\b[a-z]-?log\d*\b|\blog-?c\d*\b|\blog\b""")

        /** Throws an [IllegalArgumentException] that says what is wrong in words for the user. */
        fun read(reader: BufferedReader): CubeFile {
            val about = StringBuilder()
            var cubeSize = 0
            var curveSize = 0
            var from = floatArrayOf(0f, 0f, 0f)
            var to = floatArrayOf(1f, 1f, 1f)
            var curveRange: Pair<FloatArray, FloatArray>? = null
            var cubeRange: Pair<FloatArray, FloatArray>? = null
            var values = FloatArray(0)
            var count = 0

            for ((number, line) in reader.lineSequence().withIndex()) {
                val text = line.trim().removePrefix("\uFEFF")
                if (text.isEmpty()) continue
                if (text[0] == '#') {
                    if (about.length < 4000) about.appendLine(text.lowercase())
                    continue
                }
                val parts = text.split(' ', '\t').filter { it.isNotEmpty() }
                fun fail(): Nothing = throw IllegalArgumentException("Line ${number + 1} of the LUT can't be read")
                fun floats(count: Int) = FloatArray(count) { i ->
                    parts.getOrNull(i + 1)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: fail()
                }
                fun range() = floats(2).let { (low, high) ->
                    FloatArray(3) { low } to FloatArray(3) { high }
                }
                fun size(limit: Int) = (parts.getOrNull(1)?.toIntOrNull() ?: fail()).also {
                    require(it in 2..limit) { "A LUT of size $it isn't supported" }
                }
                if (text[0].isLetter()) {
                    when (parts[0].uppercase()) {
                        "TITLE" -> about.appendLine(text.lowercase())
                        "LUT_3D_SIZE" -> cubeSize = size(MAX_CUBE)
                        "LUT_1D_SIZE" -> curveSize = size(MAX_CURVE)
                        "DOMAIN_MIN" -> from = floats(3)
                        "DOMAIN_MAX" -> to = floats(3)
                        "LUT_1D_INPUT_RANGE" -> curveRange = range()
                        "LUT_3D_INPUT_RANGE" -> cubeRange = range()
                        else -> if (cubeSize == 0 && curveSize == 0) {
                            throw IllegalArgumentException("This isn't a .cube LUT")
                        }
                    }
                    continue
                }
                val entries = curveSize + cubeSize * cubeSize * cubeSize
                require(entries > 0) { "This isn't a .cube LUT" }
                if (values.isEmpty()) values = FloatArray(entries * 3)
                require(count < values.size) { "The LUT has too many colours for its size" }
                if (parts.size < 3) fail()
                for (c in 0..2) {
                    values[count++] = parts[c].toFloatOrNull()?.takeIf { it.isFinite() } ?: fail()
                }
            }
            require(values.isNotEmpty()) { "This isn't a .cube LUT" }
            require(count == values.size) { "The LUT is incomplete" }

            fun table(size: Int, values: FloatArray, range: Pair<FloatArray, FloatArray>?): Table {
                val (low, high) = range ?: (from to to)
                require((0..2).all { low[it] < high[it] }) { "The LUT has an empty input range" }
                return Table(size, values, low, high)
            }
            return CubeFile(
                if (curveSize == 0) null else table(curveSize, values.copyOf(curveSize * 3), curveRange),
                if (cubeSize == 0) null else table(cubeSize, values.copyOfRange(curveSize * 3, values.size), cubeRange),
                about.toString()
            )
        }
    }
}

// Colours as the screen gets them (sRGB), and the amount of light they stand for.

private fun toLight(value: Float) =
    if (value <= 0.04045f) value / 12.92f else ((value + 0.055f) / 1.055f).pow(2.4f)

private fun fromLight(light: Float) =
    if (light <= 0.0031308f) light.coerceAtLeast(0f) * 12.92f else 1.055f * light.pow(1 / 2.4f) - 0.055f

/** 10-bit film scans: 95 is black, 685 white, and 300 steps are ten times the light. */
private fun cineon(light: Float): Float {
    val black = 10f.pow((95 - 685) / 300f)
    return (685 + 300 * log10(light * (1 - black) + black)) / 1023
}

/** From a cinema projector's red, green and blue (DCI-P3) with D60 as white to those of a screen. */
private fun cinemaToScreen(light: FloatArray) = floatArrayOf(
    1.10258f * light[0] - 0.257709f * light[1] - 0.004247f * light[2],
    -0.037326f * light[0] + 1.093096f * light[1] - 0.001544f * light[2],
    -0.017426f * light[0] - 0.08125f * light[1] + 1.033014f * light[2]
)
