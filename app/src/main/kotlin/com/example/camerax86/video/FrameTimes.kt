package com.example.camerax86.video

import kotlin.math.roundToInt

/**
 * How a recording is going.
 *
 * @param time of the latest frame, in nanoseconds
 * @param frozen how long there were no frames because the lens was being changed, in nanoseconds
 */
data class FrameCount(val frames: Int = 0, val missed: Int = 0, val time: Long = 0, val frozen: Long = 0) {
    /** While there was a camera. */
    fun fpsSince(earlier: FrameCount): Double {
        val running = (time - earlier.time) - (frozen - earlier.frozen)
        return if (running <= 0) 0.0 else (frames - earlier.frames) * 1e9 / running
    }
}

/** Needs to be asked regularly whether the video keeps up with [fps]. */
class FpsGuard(private val fps: Int) {
    private var before: FrameCount? = null
    private var slowInARow = 0

    /**
     * True once it was too slow twice in a row, since a single hiccup is normal when a recording
     * starts. After that it begins afresh, so whatever was done about it gets time to help.
     */
    fun isTooSlow(now: FrameCount): Boolean {
        val earlier = before
        before = now
        // No new frames at all means that the camera is being changed.
        val measurable = earlier != null && earlier.frames > 0 && now.time > earlier.time
        slowInARow = if (measurable && now.fpsSince(earlier) < fps * 0.95) slowInARow + 1 else 0
        if (slowInARow < 2) return false
        before = null
        slowInARow = 0
        return true
    }
}

/**
 * Gives every frame of one recording its time on the recorder's clock, which sound uses too, and
 * notices when the camera left some out. Free of Android calls so it can be unit tested.
 *
 * @param offset how far the camera's clock is ahead of the recorder's, given a time from the camera
 */
class FrameTimes(fps: Int, private val offset: (Long) -> Long) {
    private val interval = 1e9 / fps
    private var ahead: Long? = null
    private var changing = false

    @Volatile var count = FrameCount()
        private set

    /** Null if the frame has to be left out, because time can't stand still or go back in a video. */
    fun next(cameraTime: Long): Long? {
        val time = cameraTime - (ahead ?: offset(cameraTime).also { ahead = it })
        val last = count
        if (last.frames > 0 && time <= last.time) return null
        val gap = if (last.frames == 0) 0 else (time - last.time - interval.toLong()).coerceAtLeast(0)
        count = if (changing) FrameCount(last.frames + 1, last.missed, time, last.frozen + gap)
            else FrameCount(last.frames + 1, last.missed + (gap / interval).roundToInt(), time, last.frozen)
        changing = false
        return time
    }

    /** Another camera can have another clock, and the wait for it isn't a fault. */
    fun cameraChanged() {
        ahead = null
        changing = true
    }
}
