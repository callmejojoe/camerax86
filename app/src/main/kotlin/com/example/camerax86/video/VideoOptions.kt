package com.example.camerax86.video

import android.media.MediaFormat
import android.media.MediaRecorder.VideoEncoder
import android.os.Build
import com.example.camerax86.camera.ratioLabel
import kotlin.math.abs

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

/** How the sizes are grouped in the picker. */
enum class VideoGroup(val label: String) { SAFE("Safe"), SLOW_MO("Slow mo"), EXPERIMENTAL("Experimental") }

data class VideoOption(
    val width: Int,
    val height: Int,
    val minFps: Int,
    val fps: Int,
    val title: String,
    /** One of the ordinary sizes, which the recorder needs no help with. */
    val standard: Boolean = false,
    val route: FpsRoute = FpsRoute.LISTED,
    val group: VideoGroup = VideoGroup.SAFE,
    /** Why it may not work on this lens, or null if everything it needs is reported. */
    val doubt: String? = null
) {
    val key get() = "${width}x$height@$fps"
    /** For messages, where sizes with the same height have to be told apart. */
    val fullTitle get() = if (standard) title else "$title ${ratioLabel(width, height)}"
    val ratio get() = width.toFloat() / height
}

/** The size of this height that is closest to 16:9, so 1080 finds 1920x1080 and not 2400x1080. */
fun closestTo16by9(sizes: List<Pair<Int, Int>>, height: Int): Pair<Int, Int>? =
    sizes.filter { it.second == height }.minByOrNull { abs(it.first.toFloat() / height - 16f / 9) }

/** The fastest range within [maxFps], and the steadiest of those. */
fun bestFpsRange(ranges: List<Pair<Int, Int>>, maxFps: Double): Pair<Int, Int>? =
    ranges.filter { it.second <= maxFps + 0.5 }
        .maxWithOrNull(compareBy({ it.second }, { it.first }))

/**
 * The sizes on offer for one lens and one codec. All of them are always there, even if the phone
 * doesn't report support: [VideoOption.doubt] says what is missing.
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
    highRoute: (Int, Int, Int) -> FpsRoute?,
    // For 480p240: the size of the phone's own recording profile for a height and frame rate.
    // profileSize: (Int, Int) -> Pair<Int, Int>? = { _, _ -> null }
): List<VideoOption> {
    fun option(
        group: VideoGroup, title: String, size: Pair<Int, Int>, fps: Int, standard: Boolean = false
    ): VideoOption {
        val (w, h) = size
        val high = group == VideoGroup.SLOW_MO
        val listed = fpsRanges.filter { it.second == fps }
        val found = if (high) highRoute(w, h, fps) else FpsRoute.LISTED.takeIf { listed.isNotEmpty() }
        val route = found ?: FpsRoute.UNLISTED
        val doubt = listOfNotNull(
            "the camera doesn't list ${w}x$h".takeIf { size !in sizes },
            "the camera lists it only up to %.0f fps".format(cameraFps(w, h))
                .takeIf { !high && size in sizes && cameraFps(w, h) < fps - 0.5 },
            "nothing advertises $fps fps".takeIf { found == null },
            "only a recording profile mentions $fps fps".takeIf { found == FpsRoute.UNLISTED },
            "the encoder reports %.0f fps at most".format(encoderFps(w, h))
                .takeIf { encoderFps(w, h) < fps - 0.5 }
        ).joinToString().ifEmpty { null }
        val minFps = if (route == FpsRoute.LISTED) listed.maxOfOrNull { it.first } ?: fps else fps
        return VideoOption(w, h, minFps, fps, title, standard, route, group, doubt)
    }

    fun wide(height: Int, otherwise: Pair<Int, Int>) = closestTo16by9(sizes, height) ?: otherwise

    // For 480p240: slow motion is often tied to one exact size, so the phone's own profile knows best.
    // val slow480 = profileSize(480, 240)?.takeIf { it in sizes } ?: wide(480, 720 to 480)

    return listOf(
        option(VideoGroup.SAFE, "2K30", wide(1440, 2560 to 1440), 30),
        option(VideoGroup.SAFE, "1080p30", wide(1080, 1920 to 1080), 30, standard = true),
        option(VideoGroup.SAFE, "720p30", wide(720, 1280 to 720), 30, standard = true),

        // Disabled sizes. Everything they need is still here, so uncommenting is enough, except for
        // 480p240, which also needs the lines marked "For 480p240".
        //
        // Slow motion: the test phone's camera lists no more than 30 FPS and no high speed mode, so
        // these depend on it accepting a frame rate it doesn't advertise. 720p120 has worked there.
        // option(VideoGroup.SLOW_MO, "720p120", wide(720, 1280 to 720), 120),
        // option(VideoGroup.SLOW_MO, "480p240", slow480, 240),
        //
        // Open gate, the sensor's full 4:3 shape: was only ever an experiment.
        // option(VideoGroup.EXPERIMENTAL, "Open gate 30", 2560 to 1920, 30),
        //
        // Not among the chosen few. The test phone's camera doesn't list 60 FPS either.
        // option(VideoGroup.SAFE, "480p30", wide(480, 720 to 480), 30, standard = true),
        // option(VideoGroup.EXPERIMENTAL, "1080p60", wide(1080, 1920 to 1080), 60),
    )

    // Every other size the lens and encoder share, disabled since the picker only has a few chosen ones:
    // val usable = sizes.filter { (w, h) -> h >= 480 && encoderFps(w, h) > 0 }
    // return listed + usable.filter { size -> listed.none { it.width to it.height == size } }
    //     .sortedByDescending { it.first.toLong() * it.second }
    //     .map { option(VideoGroup.EXPERIMENTAL, "${it.second}p30", it, 30) }
}

/** 1080p30 in practice. The default. */
fun List<VideoOption>.safest() = firstOrNull { it.standard } ?: firstOrNull()

/** The first of these [VideoOption.key]s that is still on offer, or else the default. */
fun List<VideoOption>.lastUsed(recent: List<String>): VideoOption? =
    recent.firstNotNullOfOrNull { key -> find { it.key == key } } ?: safest()
