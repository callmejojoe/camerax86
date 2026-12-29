package com.example.camerax86.merge

private const val LEVELS = 256

/**
 * What the brightness in one photo becomes in another one of the same scene, exposed differently.
 * It compares how many pixels are darker, so it needs to know nothing about the camera. Where one of
 * them is all white or black, many levels of the other can be right, hence a range.
 */
class ToneMatch(from: Plane, to: Plane) {
    val lowest = FloatArray(LEVELS)
    val highest = FloatArray(LEVELS)

    init {
        val a = darkerThan(from)
        val b = darkerThan(to)
        var low = 0
        var high = 0
        for (level in 0 until LEVELS) {
            val before = if (level == 0) 0f else a[level - 1]
            while (low < LEVELS - 1 && b[low] <= before) low++
            while (high < LEVELS - 1 && b[high] < a[level]) high++
            lowest[level] = low / 255f
            highest[level] = maxOf(low, high) / 255f
        }
    }

    /** [from] as it would look with the exposure of the other one. */
    fun apply(from: Plane) = Plane(from.width, from.height).also {
        for (i in it.values.indices) {
            val level = (from.values[i] * 255 + 0.5f).toInt()
            it.values[i] = (lowest[level] + highest[level]) / 2
        }
    }

    /** The share of pixels at or below each level. */
    private fun darkerThan(plane: Plane): FloatArray {
        val counts = IntArray(LEVELS)
        for (value in plane.values) counts[(value * 255 + 0.5f).toInt()]++
        var sum = 0
        return FloatArray(LEVELS) {
            sum += counts[it]
            sum.toFloat() / plane.values.size
        }
    }
}
