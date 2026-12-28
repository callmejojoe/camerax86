package com.example.camerax86.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTimesTest {
    private val frame = 33_333_333L

    @Test
    fun framesKeepTheCamerasTimes() {
        val times = FrameTimes(30) { 0 }
        // Real cameras are never this exact, and that has to stay in the file.
        listOf(1000L, frame + 900, 2 * frame + 1200).forEach { assertEquals(it, times.next(it)) }
        assertEquals(FrameCount(3, 0, 2 * frame + 1200), times.count)
    }

    @Test
    fun theClockIsComparedOnce() {
        var asked = 0
        val times = FrameTimes(30) { asked++; 500 }
        assertEquals(500L, times.next(1000))
        assertEquals(frame + 500, times.next(frame + 1000))
        assertEquals("or the times would jitter", 1, asked)
    }

    @Test
    fun timeNeverStandsStillOrGoesBack() {
        val times = FrameTimes(30) { 0 }
        times.next(2 * frame)
        assertNull(times.next(2 * frame))
        assertNull(times.next(frame))
        assertEquals(3 * frame, times.next(3 * frame))
        assertEquals(2, times.count.frames)
    }

    @Test
    fun anotherCameraWithAnotherClockGoesOnWhereTheLastOneStopped() {
        var ahead = 0L
        val times = FrameTimes(30) { ahead }
        times.next(10 * frame)
        ahead = 1000 * frame
        times.cameraChanged()
        assertEquals(11 * frame, times.next(1011 * frame))
        assertEquals(0, times.count.missed)
    }

    @Test
    fun waitingForAnotherLensIsFrozenAndNotMissed() {
        val times = FrameTimes(30) { 0 }
        times.next(frame)
        times.cameraChanged()
        times.next(11 * frame)
        times.next(12 * frame)
        times.next(14 * frame)
        val count = times.count
        assertEquals("only the one after that", 1, count.missed)
        assertEquals(9.0 * frame, count.frozen.toDouble(), 1.0)
        val steady = FrameCount(4, 1, 14 * frame, 9 * frame)
        assertEquals(3 / (4 * frame / 1e9), steady.fpsSince(FrameCount(1, 0, frame)), 0.001)
    }

    @Test
    fun gapsCountAsMissedFrames() {
        val times = FrameTimes(30) { 0 }
        times.next(frame)
        times.next(2 * frame + frame / 3) // late, but not missing
        times.next(5 * frame)
        assertEquals(FrameCount(3, 2, 5 * frame), times.count)
        val slower = FrameTimes(24) { 0 }
        slower.next(41_666_667)
        slower.next(83_333_334)
        assertEquals(0, slower.count.missed)
    }

    /** Asks every two seconds, as in the app, and returns what it says each time. */
    private fun guarded(vararg fps: Int, camera: Int = 30): List<Boolean> {
        val guard = FpsGuard(30)
        var count = FrameCount(1, 0, 1)
        var delivered = 1
        guard.isTooSlow(count, delivered)
        return fps.map {
            count = FrameCount(count.frames + it * 2, 0, count.time + 2_000_000_000)
            delivered += camera * 2
            guard.isTooSlow(count, delivered)
        }
    }

    @Test
    fun onlyLastingSlownessCounts() {
        assertEquals(listOf(false, false, false), guarded(30, 29, 30))
        assertEquals("a hiccup", listOf(false, false, false, false), guarded(30, 20, 30, 20))
        assertEquals(listOf(false, true), guarded(25, 25))
        assertEquals("time to recover", listOf(false, true, false, false, true), guarded(20, 20, 20, 20, 20))
    }

    @Test
    fun aSlowCameraIsNotBlamedOnTheEffects() =
        assertEquals(listOf(false, false, false), guarded(24, 24, 24, camera = 24))

    @Test
    fun aCameraThatIsBeingChangedIsNotSlow() {
        val guard = FpsGuard(30)
        guard.isTooSlow(FrameCount(100, 0, 9_000_000_000), 100)
        assertEquals(false, guard.isTooSlow(FrameCount(), 160))
        assertEquals(false, guard.isTooSlow(FrameCount(10, 0, 5_000_000_000), 220))
        assertEquals(false, guard.isTooSlow(FrameCount(10, 0, 5_000_000_000), 280))
    }

    @Test
    fun fpsBetweenTwoMoments() {
        val before = FrameCount(100, 0, 1_000_000_000)
        assertEquals(30.0, FrameCount(1900, 0, 61_000_000_000).fpsSince(before), 0.001)
        assertEquals("nothing new", 0.0, before.fpsSince(before), 0.0)
    }
}
