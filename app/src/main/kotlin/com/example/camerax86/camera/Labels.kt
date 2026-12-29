package com.example.camerax86.camera

import kotlin.math.abs
import kotlin.math.roundToInt

// How numbers are written on screen and in the log.

/** "12.4 MP", or two decimals below 1 MP so the small sizes don't all read "0.1 MP". */
fun megapixelLabel(width: Int, height: Int): String {
    val mp = width.toLong() * height / 1_000_000.0
    return (if (mp >= 1) "%.1f MP" else "%.2f MP").format(mp)
}

private val NamedRatios =
    listOf(1 to 1, 5 to 4, 4 to 3, 3 to 2, 16 to 10, 5 to 3, 16 to 9, 2 to 1, 20 to 9, 21 to 9)

/** "4:3" when exact, "~16:9" when within 1% (1920x1088), otherwise "1.90:1". */
fun ratioLabel(width: Int, height: Int): String {
    val long = maxOf(width, height)
    val short = minOf(width, height)
    val ratio = long.toFloat() / short
    NamedRatios.find { (w, h) -> long * h == short * w }?.let { (w, h) -> return "$w:$h" }

    val divisor = gcd(long, short)
    if (long / divisor <= 21) return "${long / divisor}:${short / divisor}"
    return NamedRatios.find { (w, h) -> abs(ratio * h / w - 1) < 0.01f }
        ?.let { (w, h) -> "~$w:$h" }
        ?: "%.2f:1".format(ratio)
}

private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

/** "0:07", "12:30" or "1:02:03". */
fun clockLabel(seconds: Long): String {
    val hours = seconds / 3600
    val rest = "%02d".format(seconds % 60)
    return if (hours > 0) "$hours:%02d:$rest".format(seconds / 60 % 60) else "${seconds / 60}:$rest"
}

fun mbpsLabel(bitsPerSecond: Int) = "${(bitsPerSecond / 1_000_000.0).roundToInt()} Mbps"

/** "+0.7", "-2.0" or "0", in EV: each one is twice as bright as the one before. */
fun brightnessLabel(steps: Int, step: Float): String = if (steps == 0) "0" else "%+.1f".format(steps * step)

/** "1/125", or "0.5s" for long exposures. */
fun shutterLabel(nanos: Long): String =
    if (nanos >= 300_000_000) "%.1fs".format(nanos / 1e9) else "1/${(1e9 / nanos).roundToInt()}"
