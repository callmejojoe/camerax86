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

    @Test
    fun fpsBetweenTwoMoments() {
        val before = FrameCount(100, 0, 1_000_000_000)
        assertEquals(30.0, FrameCount(1900, 0, 61_000_000_000).fpsSince(before), 0.001)
        assertEquals("nothing new", 0.0, before.fpsSince(before), 0.0)
    }
}
