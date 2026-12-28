package com.example.camerax86.settings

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
            stockProcessing = false, stabilise = true, mirror = true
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
