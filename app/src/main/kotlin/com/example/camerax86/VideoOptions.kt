package com.example.camerax86

import android.media.MediaFormat
import android.media.MediaRecorder.VideoEncoder
import android.os.Build
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

// The decisions behind video mode, free of Android calls so they can be unit tested.

/**
 * Codecs that MediaRecorder can put in an MP4. VP8 and VP9 are left out: they need a WebM file, and
 * WebM can't store the rotation, so those videos would play sideways.
 */
enum class VideoCodec(
    val label: String,
    val mimeType: String,
    val recorderId: Int,
    /** For the default bitrate. Newer codecs need fewer bits for the same quality. */
    val bitsPerPixel: Double,
    val minSdk: Int = Build.VERSION_CODES.Q
) {
    H264("H.264", MediaFormat.MIMETYPE_VIDEO_AVC, VideoEncoder.H264, 0.25),
    HEVC("HEVC", MediaFormat.MIMETYPE_VIDEO_HEVC, VideoEncoder.HEVC, 0.16),
    AV1("AV1", MediaFormat.MIMETYPE_VIDEO_AV1, 8, 0.14, Build.VERSION_CODES.UPSIDE_DOWN_CAKE),
    MPEG4("MPEG-4", MediaFormat.MIMETYPE_VIDEO_MPEG4, VideoEncoder.MPEG_4_SP, 0.3)
}

/** How the camera is asked for a frame rate. */
enum class FpsRoute {
    /** A range the camera lists. */
    LISTED,
    /** A constrained high speed session, which the camera lists separately. */
    HIGH_SPEED,
    /** MediaTek's own 60 FPS switch. Undocumented, so it's only a try. */
    VENDOR,
    /** The phone's recording profiles mention it but the camera doesn't. Only a try. */
    UNLISTED
}

data class VideoOption(
    val width: Int,
    val height: Int,
    val minFps: Int,
    val fps: Int,
    val title: String,
    /** One of the ordinary sizes, which are expected to work. */
    val standard: Boolean = false,
    val route: FpsRoute = FpsRoute.LISTED
) {
    val key get() = "${width}x$height@$fps"
    /** For messages, where sizes with the same height have to be told apart. */
    val fullTitle get() = if (standard) title else "$title ${ratioLabel(width, height)}"
    val ratio get() = width.toFloat() / height
    val experimental get() = route == FpsRoute.VENDOR || route == FpsRoute.UNLISTED
}

private const val NORMAL_FPS = 30
private val StandardHeights = listOf(1080, 720, 480)

/** The size of this height that is closest to 16:9, so 1080 finds 1920x1080 and not 2400x1080. */
fun closestTo16by9(sizes: List<Pair<Int, Int>>, height: Int): Pair<Int, Int>? =
    sizes.filter { it.second == height }.minByOrNull { abs(it.first.toFloat() / height - 16f / 9) }

/** The fastest range within [maxFps], and the steadiest of those. */
fun bestFpsRange(ranges: List<Pair<Int, Int>>, maxFps: Double): Pair<Int, Int>? =
    ranges.filter { it.second <= maxFps + 0.5 }
        .maxWithOrNull(compareBy({ it.second }, { it.first }))

/**
 * Everything worth offering for one lens and one codec, the ordinary sizes first.
 *
 * @param cameraFps the fastest the camera delivers a size
 * @param encoderFps the fastest the encoder takes a size, or 0 if it can't
 * @param highRoute how to get this size at a high frame rate, or null if nothing suggests it works
 */
fun buildVideoOptions(
    sizes: List<Pair<Int, Int>>,
    fpsRanges: List<Pair<Int, Int>>,
    cameraFps: (Int, Int) -> Double,
    encoderFps: (Int, Int) -> Double,
    highRoute: (Int, Int, Int) -> FpsRoute?
): List<VideoOption> {
    fun option(size: Pair<Int, Int>, name: String?, standard: Boolean): VideoOption? {
        val (w, h) = size
        val limit = minOf(NORMAL_FPS.toDouble(), cameraFps(w, h), encoderFps(w, h))
        val range = bestFpsRange(fpsRanges, limit) ?: return null
        return VideoOption(w, h, range.first, range.second, "${name ?: "${h}p"}${range.second}", standard)
    }

    fun highSpeed(height: Int, fps: Int): VideoOption? {
        val (w, h) = closestTo16by9(sizes, height) ?: return null
        if (encoderFps(w, h) < fps - 0.5) return null
        val route = highRoute(w, h, fps) ?: return null
        val listed = fpsRanges.filter { route == FpsRoute.LISTED && it.second == fps }
        return VideoOption(w, h, listed.maxOfOrNull { it.first } ?: fps, fps, "${height}p$fps", route = route)
    }

    val usable = sizes.filter { (w, h) -> h >= StandardHeights.last() && encoderFps(w, h) > 0 }
    val ordinary = StandardHeights.mapNotNull { height ->
        closestTo16by9(usable, height)?.let { option(it, "${height}p", standard = true) }
    }
    val fast = listOfNotNull(highSpeed(1080, 60), highSpeed(720, 120))
    val taken = ordinary.map { it.width to it.height }
    val twoK = closestTo16by9(usable, 1440)?.takeIf { ratioLabel(it.first, it.second) == "16:9" }
    val openGate = usable.filter { ratioLabel(it.first, it.second) == "4:3" }.maxByOrNull { it.first }
    val extra = (usable - taken.toSet()).sortedByDescending { it.first.toLong() * it.second }.mapNotNull {
        val name = when (it) {
            openGate -> "Open gate "
            twoK -> "2K"
            else -> null
        }
        option(it, name, standard = false)
    }
    return ordinary + fast + extra
}

/** 1080p30 in practice. The one to fall back to. */
fun List<VideoOption>.safest() = firstOrNull { it.standard } ?: firstOrNull()

private const val MBPS = 1_000_000
private const val BITRATE_STEP = 5 * MBPS

/** Multiples of 5 Mbps the encoder accepts, or just its maximum if it's below that. */
fun bitrateSteps(range: IntRange): List<Int> =
    (BITRATE_STEP..range.last step BITRATE_STEP).filter { it >= range.first }.ifEmpty { listOf(range.last) }

fun defaultBitrate(option: VideoOption, codec: VideoCodec, steps: List<Int>): Int {
    val ideal = option.width.toDouble() * option.height * option.fps * codec.bitsPerPixel
    return steps.minBy { abs(it - ideal) }
}

/** In MB as storage is sold, 1 MB = 1,000,000 bytes. */
fun megabytesPerMinute(bitsPerSecond: Int): Double = bitsPerSecond * 60.0 / 8 / 1_000_000

/** Clockwise turn a player has to apply. [device] is how far the phone is turned clockwise. */
fun orientationHint(sensor: Int, device: Int, front: Boolean): Int =
    (sensor + (if (front) -device else device) + 360) % 360

/** Nearest quarter turn for a reading from the orientation sensor. */
fun quarterTurn(degrees: Int): Int = (degrees + 45) / 90 * 90 % 360

/** Where a point in the upright viewfinder lies on the sensor. Everything is 0..1. */
fun viewToSensor(x: Float, y: Float, sensorOrientation: Int, mirrored: Boolean): Pair<Float, Float> {
    val u = if (mirrored) 1 - x else x
    return when (sensorOrientation) {
        90 -> y to 1 - u
        180 -> 1 - u to 1 - y
        270 -> 1 - y to u
        else -> u to y
    }
}

/** 0..1 for the level meter, from MediaRecorder's 16 bit peak. Shows the top 50 dB. */
fun audioLevel(amplitude: Int): Float {
    if (amplitude <= 0) return 0f
    val decibels = 20 * kotlin.math.log10(min(amplitude, 32767) / 32767f)
    return ((decibels + 50) / 50).coerceIn(0f, 1f)
}

/** "0:07", "12:30" or "1:02:03". */
fun clockLabel(seconds: Long): String {
    val hours = seconds / 3600
    val rest = "%02d".format(seconds % 60)
    return if (hours > 0) "$hours:%02d:$rest".format(seconds / 60 % 60) else "${seconds / 60}:$rest"
}

fun mbpsLabel(bitsPerSecond: Int) = "${(bitsPerSecond / 1_000_000.0).roundToInt()} Mbps"
