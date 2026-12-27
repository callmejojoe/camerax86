package com.example.camerax86

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses what docs/camera-probe.txt lists for the back camera. */
class VideoOptionsTest {
    private val sizes = ("4064x3048, 3968x2976, 3840x1728, 3264x2448, 3200x1440, 2944x2944, 2560x1920, " +
        "2560x1440, 2560x1152, 2400x1080, 1920x1088, 1920x1080, 1600x1200, 1600x720, 1532x864, 1440x1080, " +
        "1280x960, 1280x720, 1280x576, 1080x1080, 1024x1024, 960x720, 960x540, 800x600, 800x480, 720x720, " +
        "720x480, 704x704, 640x480, 352x288, 320x240, 176x144")
        .split(", ").map { it.split("x").let { (w, h) -> w.toInt() to h.toInt() } }
    private val ranges = listOf(10 to 10, 15 to 15, 5 to 20, 15 to 20, 20 to 20, 5 to 30, 30 to 30)

    private fun build(
        cameraFps: (Int, Int) -> Double = { _, _ -> 30.0 },
        encoderFps: (Int, Int) -> Double = { w, h -> if (w <= 3840 && h <= 2176) 240.0 else 0.0 },
        highRoute: (Int, Int, Int) -> FpsRoute? = { _, _, _ -> null }
    ) = buildVideoOptions(sizes, ranges, cameraFps, encoderFps, highRoute)

    @Test
    fun ordinarySizesComeFirst() {
        val options = build()
        assertEquals(listOf("1080p30", "720p30", "480p30"), options.take(3).map { it.title })
        assertEquals(listOf("1920x1080@30", "1280x720@30", "800x480@30"), options.take(3).map { it.key })
        assertTrue(options.take(3).all { it.standard && it.minFps == 30 })
        assertFalse(options.drop(3).any { it.standard })
        assertEquals("1080p30", options.safest()?.title)
        assertEquals("no size twice", options.size, options.map { it.key }.toSet().size)
        assertTrue("nothing tiny", options.all { it.height >= 480 })
    }

    @Test
    fun extrasRespectTheEncoder() {
        val options = build()
        assertEquals("2560x1440@30", options.single { it.title == "2K30" }.key)
        assertEquals("2560x1920@30", options.single { it.title == "Open gate 30" }.key)
        assertTrue(options.none { it.width == 4064 })
    }

    @Test
    fun slowSizesGetTheRateTheyCanReach() {
        val options = build(cameraFps = { w, _ -> if (w > 2000) 24.0 else 30.0 })
        assertEquals(20, options.single { it.width == 2560 && it.height == 1440 }.fps)
        assertEquals(20, options.single { it.width == 2560 && it.height == 1440 }.minFps)
    }

    @Test
    fun highFrameRatesNeedARouteAndAnEncoder() {
        assertTrue(build().none { it.fps > 30 })
        val both = build(highRoute = { _, _, _ -> FpsRoute.HIGH_SPEED }).filter { it.fps > 30 }
        assertEquals(listOf("1080p60", "720p120"), both.map { it.title })
        val weak = build(encoderFps = { _, _ -> 60.0 }, highRoute = { _, _, _ -> FpsRoute.VENDOR })
        assertEquals(listOf("1080p60"), weak.filter { it.fps > 30 }.map { it.title })
        assertFalse(weak.first { it.fps == 60 }.standard)
    }

    @Test
    fun noRangeMeansNoOption() = assertNull(bestFpsRange(listOf(30 to 30), 24.0))

    @Test
    fun bitrates() {
        assertEquals(listOf(5, 10, 15, 20), bitrateSteps(1..22_000_000).map { it / 1_000_000 })
        assertEquals("below one step", listOf(4_000_000), bitrateSteps(1..4_000_000))
        val steps = bitrateSteps(1..100_000_000)
        fun mbps(w: Int, h: Int, fps: Int, codec: VideoCodec) =
            defaultBitrate(VideoOption(w, h, fps, fps, ""), codec, steps) / 1_000_000
        assertEquals(15, mbps(1920, 1080, 30, VideoCodec.H264))
        assertEquals(10, mbps(1920, 1080, 30, VideoCodec.HEVC))
        assertEquals(5, mbps(1280, 720, 30, VideoCodec.H264))
        assertEquals(5, mbps(800, 480, 30, VideoCodec.H264))
        assertEquals(30, mbps(1920, 1080, 60, VideoCodec.H264))
        assertEquals(112.5, megabytesPerMinute(15_000_000), 0.01)
    }

    @Test
    fun orientation() {
        assertEquals("upright, back", 90, orientationHint(90, 0, front = false))
        assertEquals("upright, front", 270, orientationHint(270, 0, front = true))
        assertEquals("turned right, back", 180, orientationHint(90, 90, front = false))
        assertEquals("turned right, front", 180, orientationHint(270, 90, front = true))
        assertEquals("turned left, back", 0, orientationHint(90, 270, front = false))
        assertEquals("turned left, front", 0, orientationHint(270, 270, front = true))
        assertEquals(listOf(0, 90, 90, 180, 270, 0), listOf(44, 45, 134, 180, 300, 350).map(::quarterTurn))
    }

    @Test
    fun tapsLandOnTheRightPartOfTheSensor() {
        assertEquals(0.5f to 0.5f, viewToSensor(0.5f, 0.5f, 90, mirrored = false))
        // The sensor's top left corner is shown top right on the back camera.
        assertEquals(0f to 0f, viewToSensor(1f, 0f, 90, mirrored = false))
        // On the front it is bottom left, then mirrored to bottom right.
        assertEquals(0f to 0f, viewToSensor(0f, 1f, 270, mirrored = false))
        assertEquals(0f to 0f, viewToSensor(1f, 1f, 270, mirrored = true))
    }

    @Test
    fun labels() {
        assertEquals("0:07", clockLabel(7))
        assertEquals("12:30", clockLabel(750))
        assertEquals("1:02:03", clockLabel(3723))
        assertEquals(0f, audioLevel(0))
        assertEquals(1f, audioLevel(32767))
        assertTrue(audioLevel(1000) in 0.3f..0.5f)
    }
}
