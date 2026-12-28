package com.example.camerax86.video

import com.example.camerax86.camera.clockLabel
import com.example.camerax86.camera.shutterLabel
import com.example.camerax86.settings.VideoSettings
import kotlin.math.abs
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
        sizes: List<Pair<Int, Int>> = this.sizes
    ) = buildVideoOptions(sizes, ranges, cameraFps, encoderFps, highRoute = { _, _, _ -> null })

    private fun List<VideoOption>.titled(title: String) = single { it.title == title }

    @Test
    fun exactlyTheListedSizes() {
        val options = build()
        assertEquals(
            listOf("2K30" to "2560x1440@30", "1080p30" to "1920x1080@30", "720p30" to "1280x720@30"),
            options.map { it.title to it.key }
        )
        assertTrue(options.all { it.group == VideoGroup.SAFE })
        assertEquals("1080p30", options.safest()?.title)
        assertTrue(options.filter { it.fps == 30 }.all { it.doubt == null && it.minFps == 30 })
    }

    @Test
    fun unsupportedSizesStayWithAReason() {
        val options = build(encoderFps = { _, _ -> 0.0 }, sizes = emptyList())
        assertEquals(build().map { it.title }, options.map { it.title })
        assertTrue(options.all { it.doubt != null })
        assertEquals("2560x1440@30", options.titled("2K30").key)
        val slow = build(cameraFps = { w, _ -> if (w > 2000) 24.0 else 30.0 }).titled("2K30")
        assertEquals("the camera lists it only up to 24 fps", slow.doubt)
        assertEquals(30, slow.fps)
    }

    @Test
    fun aSizeThatIsGoneGivesWayToTheLastOneUsed() {
        val options = build()
        assertEquals("720p30", options.lastUsed(listOf("1280x720@30", "2560x1440@30"))?.title)
        assertEquals("2K30", options.lastUsed(listOf("1280x720@120", "2560x1920@30", "2560x1440@30"))?.title)
        assertEquals("nothing left, so the default", "1080p30", options.lastUsed(listOf("1280x720@120"))?.title)
        assertEquals("1080p30", options.lastUsed(emptyList())?.title)
        assertNull(emptyList<VideoOption>().lastUsed(listOf("1280x720@30")))
    }

    @Test
    fun usedSizesAreRememberedPerLens() {
        val settings = VideoSettings().withSize(1, "a").withSize(1, "b").withSize(0, "c").withSize(1, "a")
        assertEquals(mapOf(1 to listOf("a", "b"), 0 to listOf("c")), settings.sizes)
    }

    /** For the disabled slow motion sizes, whose code is still there. */
    private fun slowMo(route: FpsRoute) =
        VideoOption(1280, 720, 120, 120, "720p120", route = route, group = VideoGroup.SLOW_MO)

    @Test
    fun theCamerasOwnSizeComesFirstIfItIsListed() {
        val option = build().titled("1080p30")
        val same = listOf(RecordPath.SAME_SIZE)
        assertEquals(same + RecordPath.LARGER, pathsFor(option, listed = true, hasLarger = true))
        assertEquals(listOf(RecordPath.LARGER) + same, pathsFor(option, listed = false, hasLarger = true))
        assertEquals("nothing else to try", same, pathsFor(option, listed = false, hasLarger = false))
        assertEquals(same, pathsFor(slowMo(FpsRoute.UNLISTED), listed = true, hasLarger = true))
    }

    @Test
    fun scalingDownKeepsTheShape() {
        val options = build()
        assertEquals(2560 to 1440, largerSize(sizes, options.titled("1080p30")))
        assertEquals(1920 to 1080, largerSize(sizes, options.titled("720p30")))
        assertNull(largerSize(sizes, options.titled("2K30")))
    }

    @Test
    fun theWayThatWorksNamesTheCause() {
        val option = build().titled("1080p30")
        assertTrue("multiple of 16" in explainPaths(option, RecordPath.LARGER))
        assertFalse("multiple of 16" in explainPaths(build().titled("2K30"), RecordPath.LARGER))
        assertTrue("Every way failed" in explainPaths(option, null))
    }

    @Test
    fun shutterFitsInOneFrame() {
        val sensor = 100_000L..500_000_000L
        assertEquals(100_000L..33_333_333L, shutterRangeAt(sensor, 30))
        assertEquals(100_000L..4_166_666L, shutterRangeAt(sensor, 240))
        assertEquals("1/125", shutterLabel(8_000_000))
        assertEquals("0.5s", shutterLabel(500_000_000))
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
    fun rememberedBitrateIsKeptWithinTheEncodersRange() {
        val option = build().titled("1080p30")
        fun from(saved: Int?, range: IntRange) =
            rememberedBitrate(saved, option, VideoCodec.H264, bitrateSteps(range)) / 1_000_000
        assertEquals(40, from(40_000_000, 1..100_000_000))
        assertEquals("too high", 20, from(40_000_000, 1..22_000_000))
        assertEquals("too low", 10, from(5_000_000, 8_000_000..100_000_000))
        assertEquals("only one choice", 4, from(40_000_000, 1..4_000_000))
        assertEquals("nothing saved", 15, from(null, 1..100_000_000))
    }

    @Test
    fun savedFilesAreCheckedAgainstThePlan() {
        val plan = RecordPlan(build().titled("1080p30"), VideoCodec.H264, 15_000_000, true, RecordPath.SAME_SIZE)
        val good = VideoInfo(1920, 1080, 90, "video/avc", 5000, 30.0, 15_000_000, true, 9_375_000)
        fun check(info: VideoInfo, gpuError: Throwable? = null, cameraBroke: Boolean = false, missed: Int = 0) =
            checkVideo(plan, info, 30.0, FrameCount(150, missed), gpuError, cameraBroke)
        assertNull(check(good).problem)
        assertFalse(check(good).suspicious)
        assertFalse("one can happen", check(good, missed = 1).suspicious)
        assertTrue(check(good, missed = 5).suspicious)
        assertEquals("saved 1280x720", check(good.copy(width = 1280, height = 720)).problem)
        assertEquals("saved video/hevc", check(good.copy(mimeType = "video/hevc")).problem)
        assertEquals("only 20.0 fps", check(good.copy(fps = 20.0)).problem)
        val heavy = checkVideo(plan, good.copy(fps = 20.0), 30.0, FrameCount(100), null, false, heavyLook = true)
        assertNull("the effects were too much, not the size", heavy.problem)
        assertTrue(heavy.suspicious)
        assertFalse(heavy.conclusive)
        // Four seconds of video and one of standing still while the lens changed.
        val changed = FrameCount(120, frozen = 1_000_000_000)
        assertNull(checkVideo(plan, good.copy(fps = 24.0), 30.0, changed, null, false).problem)
        assertEquals("only 25.0 fps", checkVideo(plan, good.copy(fps = 20.0), 30.0, changed, null, false).problem)
        val short = check(good.copy(durationMs = 1000, fps = 20.0))
        assertNull("too short to judge", short.problem)
        assertFalse(short.conclusive)
        assertTrue("GPU" in check(good, gpuError = Exception("x")).problem!!)
        assertTrue("camera" in check(good, cameraBroke = true).problem!!)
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

    /** Where the camera's picture is read for a point of the recorded frame, both counted from the top left. */
    private fun source(matrix: FloatArray, at: Pair<Float, Float>): Pair<Float, Float> {
        val (x, y) = at.first to 1 - at.second // OpenGL counts from the bottom left
        return matrix[0] * x + matrix[4] * y + matrix[12] to matrix[1] * x + matrix[5] * y + matrix[13]
    }

    @Test
    fun anotherLensKeepsTheSameSideUp() {
        for (held in listOf(0, 90, 180, 270)) for (mirrored in listOf(false, true)) {
            val back = orientationHint(90, held, front = false)
            val front = orientationHint(270, held, front = true)
            val inFile = viewToSensor(0.25f, 0.125f, back, mirrored = false)
            assertEquals(
                "held at $held, mirrored $mirrored", viewToSensor(0.25f, 0.125f, front, mirrored),
                source(recordingMatrix(back, front, mirrored), inFile)
            )
        }
    }

    @Test
    fun anotherShapeIsCroppedAndNotStretched() {
        val plain = recordingMatrix(90, 90, mirrored = false)
        assertEquals(plain.toList(), cropped(plain, 16f / 9, 16f / 9).toList())
        // 4:3 into 16:9: the full width, but only the middle three quarters of the height.
        val wide = cropped(plain, 4f / 3, 16f / 9)
        assertEquals(0f to 0.125f, source(wide, 0f to 0f))
        assertEquals(1f to 0.875f, source(wide, 1f to 1f))
        // Lying on its side, as in the viewfinder: the output's width is the texture's height.
        val side = cropped(recordingMatrix(0, 90, mirrored = false), 4f / 3, 9f / 16)
        val (x, y) = source(side, 0.5f to 0.5f)
        assertEquals("still centred", 0.5f to 0.5f, x to y)
        assertEquals("full length", 1f, abs(source(side, 0.5f to 1f).first - source(side, 0.5f to 0f).first), 0.001f)
        assertEquals(0.75f, abs(source(side, 1f to 0.5f).second - source(side, 0f to 0.5f).second), 0.001f)
    }

    @Test
    fun anotherLensDeliversTheSameSizeOrCoversIt() {
        assertEquals(2560 to 1440, sizeToContinue(sizes, 2560, 1440))
        assertEquals("cropped to shape", 3200 to 1440, sizeToContinue(sizes - (2560 to 1440), 2560, 1440))
        assertEquals("nothing covers it", 1280 to 720, sizeToContinue(listOf(640 to 480, 1280 to 720), 1920, 1080))
    }

    @Test
    fun mirroredVideosAreMirroredForTheViewer() {
        for (rotation in listOf(0, 90, 180, 270)) {
            // Also where a point the viewer sees lies in the recorded frame.
            fun inFrame(x: Float, y: Float) = viewToSensor(x, y, rotation, mirrored = false)
            val seen = inFrame(0.25f, 0.125f)
            assertEquals("plain, $rotation", seen, source(recordingMatrix(rotation, rotation, false), seen))
            assertEquals("mirrored, $rotation", inFrame(0.75f, 0.125f), source(recordingMatrix(rotation, rotation, true), seen))
        }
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
