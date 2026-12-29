package com.example.camerax86.video

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.camerax86.capabilities.LensCaps
import com.example.camerax86.logging.CameraLog
import com.example.camerax86.logging.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Tap to focus, and holding focus and exposure on a spot. */
class VideoFocus(
    private val scope: CoroutineScope,
    private val session: VideoSession,
    /** By something else, so there is no need to wait for it. */
    private val exposureHeld: () -> Boolean,
    private val log: CameraLog
) {
    /** "AE/AF LOCK" or similar while locked, otherwise null. */
    var lock by mutableStateOf<String?>(null)
        private set
    /** Where focus and exposure are measured, 0..1 in the upright viewfinder. Null for automatic. */
    var point: Pair<Float, Float>? = null
        private set
    var exposureLocked = false
        private set
    private var job: Job? = null

    /** Focuses once, or holds the result if there is a [lockLabel]. */
    fun start(lens: LensCaps, point: Pair<Float, Float>, lockLabel: String?) {
        lock = lockLabel
        measure(lens, point, lock = lockLabel != null)
    }

    /** A new session starts with fresh focus and exposure, so a lock has to be made again. */
    fun renewLock(lens: LensCaps) {
        point?.takeIf { lock != null }?.let { measure(lens, it, lock = true) }
    }

    private fun measure(lens: LensCaps, at: Pair<Float, Float>, lock: Boolean) {
        job?.cancel()
        point = at
        exposureLocked = false
        session.applyControls()
        if (lens.canFocus) session.applyControls(CameraMetadata.CONTROL_AF_TRIGGER_START)
        job = scope.launch {
            if (lock) {
                // Give it a moment to react, then hold whatever it settles on.
                delay(300)
                withTimeoutOrNull(2500) { while (!hasSettled(lens)) delay(50) }
                exposureLocked = lens.canLockExposure
                session.applyControls()
            } else {
                delay(5000)
                release(lens)
            }
        }
    }

    private fun hasSettled(lens: LensCaps): Boolean {
        val result = session.lastResult ?: return false
        val focused = !lens.canFocus || result.get(CaptureResult.CONTROL_AF_STATE) in setOf(
            CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED, CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
        )
        val exposed = exposureHeld() || result.get(CaptureResult.CONTROL_AE_STATE) in setOf(
            null, CameraMetadata.CONTROL_AE_STATE_CONVERGED, CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED
        )
        return focused && exposed
    }

    /** Back to automatic. */
    fun release(lens: LensCaps?) {
        if (lock != null) log(LogLevel.INFO, "Focus", "$lock released")
        val hadPoint = point != null
        clear()
        if (!hadPoint) return
        if (lens?.canFocus == true) session.applyControls(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        session.applyControls()
    }

    /** Like [release], but leaves the camera alone because it's about to be set up again. */
    fun clear() {
        job?.cancel()
        point = null
        exposureLocked = false
        lock = null
    }
}
