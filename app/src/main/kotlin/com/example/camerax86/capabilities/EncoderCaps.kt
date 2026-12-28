package com.example.camerax86.capabilities

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import com.example.camerax86.video.VideoCodec

/** What one of the phone's video encoders can do. */
class VideoEncoderCaps(val name: String, val bitrates: IntRange, private val video: MediaCodecInfo.VideoCapabilities) {
    /** 0 if the encoder can't take this size at all. */
    fun maxFps(width: Int, height: Int): Double =
        if (!video.isSizeSupported(width, height)) 0.0
        else runCatching { video.getSupportedFrameRatesFor(width, height).upper }.getOrDefault(0.0)

    val alignment get() = "${video.widthAlignment}x${video.heightAlignment}"
}

/** The best encoder for each codec, and a report on all of them. */
fun readEncoders(): Pair<Map<VideoCodec, VideoEncoderCaps>, String> {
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
