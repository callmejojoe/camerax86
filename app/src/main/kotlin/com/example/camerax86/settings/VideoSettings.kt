package com.example.camerax86.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.camera.core.CameraSelector
import androidx.core.content.edit
import com.example.camerax86.camera.NoiseReduction
import com.example.camerax86.video.Stabilisation
import com.example.camerax86.video.VideoCodec

/**
 * What the user picked for video. As with [CameraSettings], a lens may not support all of it, so
 * read the effective values from [VideoCamera].
 */
data class VideoSettings(
    /** [VideoOption.key]s per lens facing, last used first. An older one steps in if a size is gone. */
    val sizes: Map<Int, List<String>> = emptyMap(),
    val codec: VideoCodec = VideoCodec.H264,
    /** The last one picked for each lens facing and codec. No entry means the default for the size. */
    val bitrates: Map<Pair<Int, VideoCodec>, Int> = emptyMap(),
    val stockProcessing: Boolean = true,
    /** What the phone does by itself. High quality may be too slow for the frame rate. */
    val noiseReduction: NoiseReduction = NoiseReduction.FAST,
    val stabilisation: Stabilisation = Stabilisation.OFF,
    /** Saves videos from the front lens the way the viewfinder shows them. */
    val mirror: Boolean = false
) {
    fun withSize(facing: Int, key: String) =
        copy(sizes = sizes + (facing to (listOf(key) + sizes[facing].orEmpty()).distinct()))
}

class VideoSettingsStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("video", Context.MODE_PRIVATE))

    private val facings = listOf(CameraSelector.LENS_FACING_BACK, CameraSelector.LENS_FACING_FRONT)

    fun load(): VideoSettings {
        val codec = VideoCodec.entries.find { it.name == prefs.getString("codec", null) } ?: VideoCodec.H264
        return VideoSettings(
            // Older versions only stored one size, but also the last one that worked.
            sizes = facings.associateWith { facing ->
                val used = prefs.getString("option_$facing", null)?.split(",").orEmpty()
                (used + listOfNotNull(prefs.getString("working_$facing", null))).distinct()
            },
            codec = codec,
            bitrates = eachBitrate { facing, itsCodec, key ->
                // Older versions had a single bitrate, for the codec in use.
                val old = if (itsCodec == codec) prefs.getInt("bitrate", 0) else 0
                prefs.getInt(key, old).takeIf { it > 0 }?.let { (facing to itsCodec) to it }
            }.filterNotNull().toMap(),
            stockProcessing = prefs.getBoolean("stock", true),
            noiseReduction = prefs.readNoiseReduction(VideoSettings().noiseReduction),
            stabilisation = Stabilisation.entries.find { it.name == prefs.getString("stabilisation", null) }
                // Older versions had a switch, which preferred the electronic kind.
                ?: if (prefs.getBoolean("stabilise", false)) Stabilisation.ELECTRONIC else Stabilisation.OFF,
            mirror = prefs.getBoolean("mirror", false)
        )
    }

    fun save(s: VideoSettings) = prefs.edit {
        facings.forEach { putString("option_$it", s.sizes[it]?.joinToString(",")?.ifEmpty { null }) }
        putString("codec", s.codec.name)
        eachBitrate { facing, codec, key -> putInt(key, s.bitrates[facing to codec] ?: 0) }
        remove("bitrate")
        putBoolean("stock", s.stockProcessing)
        putString("noise_reduction", s.noiseReduction.name)
        putString("stabilisation", s.stabilisation.name)
        remove("stabilise")
        putBoolean("mirror", s.mirror)
    }

    private fun <T> eachBitrate(block: (facing: Int, codec: VideoCodec, key: String) -> T): List<T> =
        facings.flatMap { facing -> VideoCodec.entries.map { block(facing, it, "bitrate_${facing}_${it.name}") } }

    /** Ways to record a size that failed on this phone, so the next one is tried instead. */
    var failedPaths: Set<String>
        get() = prefs.getStringSet("failed_paths", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("failed_paths", value) }

    /** Ways to record a size that produced a correct file. */
    var goodPaths: Set<String>
        get() = prefs.getStringSet("good_paths", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("good_paths", value) }

    /** [VideoOption.key] and codec of the last correct file, per lens facing. */
    fun lastWorking(facing: Int): Pair<String, VideoCodec>? {
        val codec = VideoCodec.entries.find { it.name == prefs.getString("working_codec_$facing", null) }
        return prefs.getString("working_$facing", null)?.let { it to (codec ?: return null) }
    }

    fun saveWorking(facing: Int, key: String, codec: VideoCodec) = prefs.edit {
        putString("working_$facing", key)
        putString("working_codec_$facing", codec.name)
    }
}
