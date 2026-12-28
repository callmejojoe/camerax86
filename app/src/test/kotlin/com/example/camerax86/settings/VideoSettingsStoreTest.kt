package com.example.camerax86.settings

import android.content.SharedPreferences
import com.example.camerax86.video.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

private const val FRONT = 0
private const val BACK = 1

class VideoSettingsStoreTest {
    private val prefs = FakePreferences()
    private fun store() = VideoSettingsStore(prefs)

    @Test
    fun everythingSurvivesARestart() {
        val settings = VideoSettings(
            codec = VideoCodec.HEVC,
            bitrates = mapOf(
                (BACK to VideoCodec.H264) to 40_000_000,
                (BACK to VideoCodec.HEVC) to 20_000_000,
                (FRONT to VideoCodec.H264) to 5_000_000
            ),
            stockProcessing = false, stabilise = true
        ).withSize(BACK, "2560x1440@30").withSize(BACK, "1280x720@30").withSize(FRONT, "1920x1080@30")
        store().save(settings)
        assertEquals(settings, store().load())
    }

    @Test
    fun aForgottenBitrateStaysForgotten() {
        val key = BACK to VideoCodec.H264
        store().save(VideoSettings(bitrates = mapOf(key to 40_000_000)))
        store().save(store().load().copy(bitrates = emptyMap()))
        assertEquals(emptyMap<Any, Int>(), store().load().bitrates)
    }

    @Test
    fun settingsOfOlderVersionsAreTakenOver() {
        prefs.values += mapOf(
            "option_1" to "1280x720@120", "working_1" to "2560x1440@30", "codec" to "HEVC", "bitrate" to 30_000_000
        )
        val loaded = store().load()
        assertEquals(listOf("1280x720@120", "2560x1440@30"), loaded.sizes[BACK])
        assertEquals(emptyList<String>(), loaded.sizes[FRONT])
        val both = mapOf((BACK to VideoCodec.HEVC) to 30_000_000, (FRONT to VideoCodec.HEVC) to 30_000_000)
        assertEquals(both, loaded.bitrates)
        store().save(loaded)
        assertFalse("bitrate" in prefs.values)
        assertEquals(loaded, store().load())
    }

    @Test
    fun nothingSavedMeansDefaults() {
        val loaded = store().load()
        assertEquals(VideoSettings(), loaded.copy(sizes = loaded.sizes.filterValues { it.isNotEmpty() }))
    }
}

/** Only what the store uses. Changes apply at once, which is enough here. */
private class FakePreferences : SharedPreferences, SharedPreferences.Editor {
    val values = mutableMapOf<String, Any>()

    private fun set(key: String, value: Any?) = apply { if (value == null) values -= key else values[key] = value }

    override fun getString(key: String, default: String?) = values[key] as String? ?: default
    override fun getInt(key: String, default: Int) = values[key] as Int? ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as Boolean? ?: default
    override fun getStringSet(key: String, default: Set<String>?) = default
    override fun getLong(key: String, default: Long) = default
    override fun getFloat(key: String, default: Float) = default
    override fun getAll() = values
    override fun contains(key: String) = key in values
    override fun edit() = this
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

    override fun putString(key: String, value: String?) = set(key, value)
    override fun putInt(key: String, value: Int) = set(key, value)
    override fun putBoolean(key: String, value: Boolean) = set(key, value)
    override fun putStringSet(key: String, value: Set<String>?) = set(key, value)
    override fun putLong(key: String, value: Long) = set(key, value)
    override fun putFloat(key: String, value: Float) = set(key, value)
    override fun remove(key: String) = set(key, null)
    override fun clear() = apply { values.clear() }
    override fun commit() = true
    override fun apply() = Unit
}
