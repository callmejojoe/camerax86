package com.example.camerax86.camera

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

// White balance as numbers, free of Android calls so it can be unit tested.

val TemperatureRange = 2000..10_000
val TintRange = -100..100

/** How much a full [TintRange] shifts red and blue against green, as a logarithm. */
private const val FULL_TINT = 0.4f

sealed interface WhiteBalance {
    data object Auto : WhiteBalance

    /** Automatic, but held at what it was. */
    data object Locked : WhiteBalance

    /** @param temperature of the light in kelvin, so more makes the picture warmer. @param tint up is magenta */
    data class Manual(val temperature: Int, val tint: Int) : WhiteBalance {
        override fun toString() = "${temperature}K tint $tint"
    }

    /** One of the camera's own, for a kind of light. */
    data class Preset(val light: Light) : WhiteBalance
}

/** @param mode the camera's number for it, CONTROL_AWB_MODE */
enum class Light(val label: String, val mode: Int) {
    INCANDESCENT("Incandescent", 2),
    WARM_FLUORESCENT("Warm fluorescent", 4),
    FLUORESCENT("Fluorescent", 3),
    DAYLIGHT("Daylight", 5),
    CLOUDY("Cloudy", 6),
    SHADE("Shade", 8),
    TWILIGHT("Twilight", 7)
}

/** How much red and blue are amplified for a grey to look grey, with green as 1. */
data class Gains(val red: Float, val blue: Float)

/**
 * Turns temperature and tint into gains and back, without loss. It goes through what the sensor needs
 * for two known lights: between them, the logarithm of each gain is close to a straight line when the
 * temperature is counted in mireds.
 */
class WhiteBalanceModel(private val coolKelvin: Int, private val cool: Gains, warmKelvin: Int, warm: Gains) {
    private val distance = mired(warmKelvin) - mired(coolKelvin)
    private val redSlope = ln(warm.red / cool.red) / distance
    private val blueSlope = ln(warm.blue / cool.blue) / distance

    /** False if the numbers make no sense: warmer light always has more red and less blue. */
    val isPlausible get() = redSlope < 0 && blueSlope > 0

    fun gainsFor(setting: WhiteBalance.Manual): Gains {
        val warmer = mired(setting.temperature) - mired(coolKelvin)
        val tint = setting.tint / 100f * FULL_TINT
        return Gains(cool.red * exp(redSlope * warmer + tint), cool.blue * exp(blueSlope * warmer + tint))
    }

    /** The nearest setting within the sliders' ranges. */
    fun settingFor(gains: Gains): WhiteBalance.Manual {
        val red = ln(gains.red / cool.red)
        val blue = ln(gains.blue / cool.blue)
        val warmer = (red - blue) / (redSlope - blueSlope)
        val tint = red - redSlope * warmer
        val kelvin = 1e6f / (mired(coolKelvin) + warmer).coerceAtLeast(1f)
        return WhiteBalance.Manual(
            kelvin.roundToInt().coerceIn(TemperatureRange),
            (tint / FULL_TINT * 100).roundToInt().coerceIn(TintRange)
        )
    }

    private fun mired(kelvin: Int) = 1e6f / kelvin

    companion object {
        /** Of a usual phone sensor, for lenses that don't describe theirs. */
        val Typical = WhiteBalanceModel(6504, Gains(2f, 1.55f), 2856, Gains(1.25f, 2.55f))
    }
}

/** The temperature and colour (XYZ) of the standard lights that cameras are measured with, by their Exif number. */
private val StandardLights = mapOf(
    17 to (2856 to listOf(1.0985f, 1f, 0.3558f)),
    20 to (5503 to listOf(0.9568f, 1f, 0.9214f)),
    21 to (6504 to listOf(0.9505f, 1f, 1.0888f)),
    22 to (7504 to listOf(0.9497f, 1f, 1.2264f)),
    23 to (5003 to listOf(0.9642f, 1f, 0.8251f))
)

/** What the sensor needs for one of the [StandardLights]. [fromXyz] has three rows of three. */
fun referenceFor(light: Int?, fromXyz: List<Float>?): Pair<Int, Gains>? {
    val (kelvin, xyz) = StandardLights[light] ?: return null
    if (fromXyz?.size != 9) return null
    val (red, green, blue) = (0..2).map { row -> (0..2).map { fromXyz[row * 3 + it] * xyz[it] }.sum() }
    if (red <= 0 || green <= 0 || blue <= 0) return null
    return kelvin to Gains(green / red, green / blue)
}

/** From two references in any order. Null if they can't be used. */
fun modelFrom(one: Pair<Int, Gains>?, other: Pair<Int, Gains>?): WhiteBalanceModel? {
    if (one == null || other == null || one.first == other.first) return null
    val (warm, cool) = listOf(one, other).sortedBy { it.first }
    return WhiteBalanceModel(cool.first, cool.second, warm.first, warm.second).takeIf { it.isPlausible }
}
