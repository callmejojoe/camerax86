package com.example.camerax86

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.CamcorderProfile
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size

class VideoEncoderCaps(val name: String, val bitrates: IntRange, private val video: MediaCodecInfo.VideoCapabilities) {
    /** 0 if the encoder can't take this size at all. */
    fun maxFps(width: Int, height: Int): Double =
        if (!video.isSizeSupported(width, height)) 0.0
        else runCatching { video.getSupportedFrameRatesFor(width, height).upper }.getOrDefault(0.0)
}

/** What one lens and the phone's encoders can do together for video. */
class VideoCaps(
    val lens: LensCaps,
    val options: Map<VideoCodec, List<VideoOption>>,
    val encoders: Map<VideoCodec, VideoEncoderCaps>,
    val previewSizes: List<Size>,
    /** For the preview while not recording. */
    val previewFps: Range<Int>?,
    val sensorOrientation: Int,
    /** Starts at 0,0, like the coordinates in capture requests. */
    val sensorArea: Rect,
    val zoomRange: ClosedFloatingPointRange<Float>,
    /** False on phones that can only zoom by cropping. */
    val hasZoomRatio: Boolean,
    val hasTorch: Boolean,
    val hasContinuousFocus: Boolean,
    val hasVideoStabilisation: Boolean,
    val hasOpticalStabilisation: Boolean,
    val vendorFpsKey: CaptureRequest.Key<IntArray>?,
    /** Separate log entries, because together they'd be hard to read. */
    val reports: List<Pair<String, String>>
) {
    val canStabilise get() = hasVideoStabilisation || hasOpticalStabilisation
}

private val VendorHints = listOf("fps", "smvr", "slow", "highspeed", "high_speed", "video", "record", "eis")

private val Profiles = mapOf(
    "480P" to CamcorderProfile.QUALITY_480P,
    "720P" to CamcorderProfile.QUALITY_720P,
    "1080P" to CamcorderProfile.QUALITY_1080P,
    "QHD" to 11, // named constants from API 30, but asking for them is harmless before that
    "2K" to 12,
    "2160P" to CamcorderProfile.QUALITY_2160P,
    "HIGH_SPEED_480P" to CamcorderProfile.QUALITY_HIGH_SPEED_480P,
    "HIGH_SPEED_720P" to CamcorderProfile.QUALITY_HIGH_SPEED_720P,
    "HIGH_SPEED_1080P" to CamcorderProfile.QUALITY_HIGH_SPEED_1080P,
    "HIGH_SPEED_2160P" to CamcorderProfile.QUALITY_HIGH_SPEED_2160P
)

/** Blocks for a moment, so call it off the main thread. */
fun readVideoCaps(context: Context, lens: LensCaps): VideoCaps {
    val info = context.getSystemService(CameraManager::class.java).getCameraCharacteristics(lens.cameraId)
    fun modes(key: CameraCharacteristics.Key<IntArray>) = info.get(key)?.toList().orEmpty()

    val streams = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        ?: error("No stream configurations")
    val sizes = streams.getOutputSizes(MediaRecorder::class.java).orEmpty().toList()
    val fpsRanges = info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        .map { it.lower to it.upper }
    val highSpeed = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO in
        modes(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
    val profiles = readProfiles(lens.cameraId)
    val (encoders, encoderReport) = readEncoders()

    @Suppress("UNCHECKED_CAST")
    val vendorFpsKey = info.availableCaptureRequestKeys
        .find { it.name.endsWith(".hfpsMode", ignoreCase = true) } as CaptureRequest.Key<IntArray>?

    fun cameraFps(w: Int, h: Int): Double {
        val nanos = streams.getOutputMinFrameDuration(MediaRecorder::class.java, Size(w, h))
        return if (nanos > 0) 1e9 / nanos else Double.MAX_VALUE // 0 means it isn't reported
    }

    fun highRoute(w: Int, h: Int, fps: Int): FpsRoute? = when {
        fpsRanges.any { it.second == fps } -> FpsRoute.LISTED
        highSpeed && Range(fps, fps) in streams.highSpeedRanges(Size(w, h)) -> FpsRoute.HIGH_SPEED
        fps == 60 && vendorFpsKey != null -> FpsRoute.VENDOR
        profiles.values.any { it.videoFrameHeight in h..h + 8 && it.videoFrameRate >= fps } -> FpsRoute.UNLISTED
        else -> null
    }

    val options = encoders.mapValues { (_, encoder) ->
        buildVideoOptions(
            sizes.map { it.width to it.height }, fpsRanges, ::cameraFps, encoder::maxFps, ::highRoute
        )
    }.filterValues { it.isNotEmpty() }

    val array = info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: error("No sensor size")
    val zoomRatios = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
    } else null
    val cropZoom = info.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
    val stabilisation = modes(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
    val optical = modes(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
    val torch = info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

    return VideoCaps(
        lens = lens,
        options = options,
        encoders = encoders,
        previewSizes = streams.getOutputSizes(SurfaceTexture::class.java).orEmpty().toList(),
        previewFps = bestFpsRange(fpsRanges, 30.0)?.let { Range(it.first, it.second) },
        sensorOrientation = info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
        sensorArea = Rect(0, 0, array.width(), array.height()),
        zoomRange = zoomRatios?.let { it.lower..it.upper } ?: 1f..maxOf(1f, cropZoom),
        hasZoomRatio = zoomRatios != null,
        hasTorch = torch,
        hasContinuousFocus = CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO in
            modes(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),
        hasVideoStabilisation = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in stabilisation,
        hasOpticalStabilisation = CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in optical,
        vendorFpsKey = vendorFpsKey,
        reports = listOf(
            "Video" to """
                sizes=${sizes.joinToString { "$it≤${"%.0f".format(cameraFps(it.width, it.height).coerceAtMost(999.0))}" }}
                FPS ranges=$fpsRanges
                stabilisation modes=$stabilisation, optical=$optical, torch=$torch
                zoom=$zoomRatios, crop zoom=$cropZoom
            """.trimIndent(),
            "High FPS" to """
                high speed capability=$highSpeed
                high speed config=${streams.highSpeedVideoSizes.orEmpty().joinToString { "$it ${streams.highSpeedRanges(it)}" }.ifEmpty { "none" }}
                vendor 60 FPS key=${vendorFpsKey?.name ?: "none"}
                1080p60=${describeHigh(options, 1080, 60)}
                720p120=${describeHigh(options, 720, 120)}
            """.trimIndent(),
            "Profiles" to profiles.entries.joinToString("\n") { (name, p) ->
                "$name: ${p.videoFrameWidth}x${p.videoFrameHeight}@${p.videoFrameRate}, " +
                    "codec ${p.videoCodec}, ${p.videoBitRate / 1000} kbps"
            }.ifEmpty { "none" },
            "Encoders" to encoderReport,
            "Offered" to options.entries.joinToString("\n") { (codec, list) ->
                "${codec.label}: " + list.joinToString { "${it.key} ${it.route}" }
            },
            "Vendor keys" to vendorReport(info)
        )
    )
}

private fun describeHigh(options: Map<VideoCodec, List<VideoOption>>, height: Int, fps: Int) =
    options.mapNotNull { (codec, list) ->
        list.find { it.height == height && it.fps == fps }?.let { "${codec.label} via ${it.route}" }
    }.joinToString().ifEmpty { "not offered: nothing advertises it, or no encoder takes it" }

private fun StreamConfigurationMap.highSpeedRanges(size: Size): List<Range<Int>> =
    runCatching { getHighSpeedVideoFpsRangesFor(size).toList() }.getOrDefault(emptyList())

@Suppress("DEPRECATION") // the replacement needs API 31
private fun readProfiles(cameraId: String): Map<String, CamcorderProfile> {
    val id = cameraId.toIntOrNull() ?: return emptyMap()
    return Profiles.mapNotNull { (name, quality) ->
        runCatching { if (CamcorderProfile.hasProfile(id, quality)) CamcorderProfile.get(id, quality) else null }
            .getOrNull()?.let { name to it }
    }.toMap()
}

private fun readEncoders(): Pair<Map<VideoCodec, VideoEncoderCaps>, String> {
    val found = mutableMapOf<VideoCodec, VideoEncoderCaps>()
    val report = StringBuilder()
    // Hardware first, which is also what MediaRecorder prefers.
    val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && !it.isAlias }
        .sortedByDescending { it.isHardwareAccelerated }
    for (encoder in all) for (type in encoder.supportedTypes.filter { it.startsWith("video/") }) {
        val caps = runCatching { encoder.getCapabilitiesForType(type) }.getOrNull() ?: continue
        val video = caps.videoCapabilities ?: continue
        val codec = VideoCodec.entries.find {
            it.mimeType.equals(type, ignoreCase = true) && Build.VERSION.SDK_INT >= it.minSdk
        }
        val takesSurface = MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats
        report.append(
            "$type ${encoder.name}: hardware=${encoder.isHardwareAccelerated}, " +
                "${video.supportedWidths}x${video.supportedHeights}, bitrate=${video.bitrateRange}, " +
                "1080p60=${video.areSizeAndRateSupported(1920, 1080, 60.0)}, " +
                "720p120=${video.areSizeAndRateSupported(1280, 720, 120.0)}"
        )
        when {
            codec == null -> report.append(", left out: MediaRecorder can't put it in an MP4 here")
            !takesSurface -> report.append(", left out: takes no camera surface")
            codec !in found -> found[codec] = VideoEncoderCaps(
                encoder.name, video.bitrateRange.lower..video.bitrateRange.upper, video
            )
        }
        report.append('\n')
    }
    return found.toSortedMap() to report.trim().toString()
}

/** Values for the keys that look related to video, names for the rest. */
private fun vendorReport(info: CameraCharacteristics): String {
    fun isVendor(name: String) = !name.startsWith("android.")
    fun isHint(name: String) = VendorHints.any { it in name.lowercase() }
    fun section(title: String, names: List<String>) =
        "$title: " + names.filter(::isVendor).joinToString().ifEmpty { "none" }

    val values = info.keys.filter { isVendor(it.name) && isHint(it.name) }.joinToString("\n") {
        "${it.name} = " + runCatching { readable(info.get(it)) }.getOrElse { e -> "unreadable ($e)" }
    }
    return listOf(
        "Possibly video related:\n" + values.ifEmpty { "none" },
        section("Characteristics", info.keys.map { it.name }),
        section("Request keys", info.availableCaptureRequestKeys.map { it.name }),
        section("Session keys", info.availableSessionKeys.orEmpty().map { it.name }),
        section("Result keys", info.availableCaptureResultKeys.map { it.name })
    ).joinToString("\n\n")
}

private fun readable(value: Any?): String = when (value) {
    is IntArray -> value.contentToString()
    is LongArray -> value.contentToString()
    is FloatArray -> value.contentToString()
    is ByteArray -> value.contentToString()
    is DoubleArray -> value.contentToString()
    is Array<*> -> value.contentToString()
    else -> value.toString()
}.take(600)
