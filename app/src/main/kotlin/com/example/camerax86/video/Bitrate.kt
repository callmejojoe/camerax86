package com.example.camerax86.video

import kotlin.math.abs

private const val BITRATE_STEP = 5_000_000

/** Multiples of 5 Mbps the encoder accepts, or just its maximum if it's below that. */
fun bitrateSteps(range: IntRange): List<Int> =
    (BITRATE_STEP..range.last step BITRATE_STEP).filter { it >= range.first }.ifEmpty { listOf(range.last) }

fun defaultBitrate(option: VideoOption, codec: VideoCodec, steps: List<Int>): Int {
    val ideal = option.width.toDouble() * option.height * option.fps * codec.bitsPerPixel
    return steps.minBy { abs(it - ideal) }
}

/** The [saved] one, kept within what the encoder accepts, or the default if there is none. */
fun rememberedBitrate(saved: Int?, option: VideoOption, codec: VideoCodec, steps: List<Int>): Int =
    saved?.coerceIn(steps.first(), steps.last()) ?: defaultBitrate(option, codec, steps)

/** In MB as storage is sold, 1 MB = 1,000,000 bytes. */
fun megabytesPerMinute(bitsPerSecond: Int): Double = bitsPerSecond * 60.0 / 8 / 1_000_000
