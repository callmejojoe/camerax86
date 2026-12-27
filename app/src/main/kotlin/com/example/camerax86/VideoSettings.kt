package com.example.camerax86

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.core.content.edit

/**
 * What the user picked for video. As with [CameraSettings], a lens may not support all of it, so
 * read the effective values from [VideoCamera].
 */
data class VideoSettings(
    /** [VideoOption.key] per lens facing. No entry means the default, 1080p30. */
    val options: Map<Int, String> = emptyMap(),
    val codec: VideoCodec = VideoCodec.H264,
    /** Null means the default for the size, so changing size or codec resets it. */
    val bitrate: Int? = null,
    val stockProcessing: Boolean = true,
    /** Off by default: it crops the picture and not every size supports it. */
    val stabilise: Boolean = false
)

class VideoSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("video", Context.MODE_PRIVATE)
    private val facings = listOf(CameraSelector.LENS_FACING_BACK, CameraSelector.LENS_FACING_FRONT)

    fun load() = VideoSettings(
        options = facings.mapNotNull { f -> prefs.getString("option_$f", null)?.let { f to it } }.toMap(),
        codec = VideoCodec.entries.find { it.name == prefs.getString("codec", null) } ?: VideoCodec.H264,
        bitrate = prefs.getInt("bitrate", 0).takeIf { it > 0 },
        stockProcessing = prefs.getBoolean("stock", true),
        stabilise = prefs.getBoolean("stabilise", false)
    )

    fun save(s: VideoSettings) = prefs.edit {
        facings.forEach { putString("option_$it", s.options[it]) }
        putString("codec", s.codec.name)
        putInt("bitrate", s.bitrate ?: 0)
        putBoolean("stock", s.stockProcessing)
        putBoolean("stabilise", s.stabilise)
    }

    /** Combinations that failed on this phone. They stay hidden until the user asks for a retry. */
    var failed: Set<String>
        get() = prefs.getStringSet("failed", null).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("failed", value) }
}
