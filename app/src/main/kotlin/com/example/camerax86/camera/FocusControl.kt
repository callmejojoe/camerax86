package com.example.camerax86.camera

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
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

/**
 * Holds the focus for photo and video, on its own or by hand. Works like [WhiteBalanceControl].
 * While it is held, taps on the picture only measure exposure.
 */
class FocusControl(
    private val scope: CoroutineScope,
    private val lens: () -> LensCaps?,
    private val lastFrame: () -> CaptureResult?,
    private val apply: () -> Unit,
    private val show: (String) -> Unit,
    private val log: CameraLog
) {
    var current by mutableStateOf<Focus>(Focus.Auto)
        private set
    /** Lenses that take a distance but keep focusing by themselves. */
    private var ignoring by mutableStateOf(emptySet<String>())
    private var job: Job? = null

    /** The largest distance value, or null if this lens can't be set by hand. */
    val nearest get() = lens()?.takeIf { it.cameraId !in ignoring }?.nearestFocus
    val inMetres get() = lens()?.focusInMetres == true

    /** Where the lens is right now, or null if the camera doesn't say. */
    fun metered(): Float? {
        val nearest = nearest ?: return null
        return lastFrame()?.get(CaptureResult.LENS_FOCUS_DISTANCE)?.coerceIn(0f, nearest)
    }

    fun automatic() {
        job?.cancel() // a lock could still be waiting
        change(Focus.Auto)
    }

    /** Holds what automatic focus found, once it is done searching. */
    fun lock() {
        if (current is Focus.Held) return // doesn't move anyway
        job?.cancel()
        job = scope.launch {
            withTimeoutOrNull(1500) { while (isSearching()) delay(50) }
            val distance = metered()
            if (distance == null) show("This lens doesn't say where it focuses, hold the picture instead")
            else change(Focus.Locked(distance))
        }
    }

    private fun isSearching(): Boolean {
        val frame = lastFrame() ?: return true
        return frame.get(CaptureResult.LENS_STATE) == CameraMetadata.LENS_STATE_MOVING ||
            frame.get(CaptureResult.CONTROL_AF_STATE).let {
                it == CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN || it == CameraMetadata.CONTROL_AF_STATE_ACTIVE_SCAN
            }
    }

    fun change(new: Focus) {
        if (new == current) return
        // Sliding would fill the log.
        if (new !is Focus.Manual || current !is Focus.Manual) log(LogLevel.INFO, "Focus", "$new")
        val waiting = job
        current = new
        apply()
        job = if (new is Focus.Held) scope.launch { check(new) } else null
        waiting?.cancel() // last, because a lock calls this from there
    }

    private suspend fun check(asked: Focus.Held) {
        delay(1000) // starts again with every move of the slider
        val frame = lastFrame() ?: return
        val mode = frame.get(CaptureResult.CONTROL_AF_MODE)
        log(LogLevel.INFO, "Focus", "Asked for $asked, the camera reports mode $mode at ${metered()}")
        if (mode == null || mode == CameraMetadata.CONTROL_AF_MODE_OFF) return
        current = Focus.Auto
        apply()
        val id = lens()?.cameraId ?: return
        ignoring = ignoring + id
        log(LogLevel.WARN, "Focus", "Lens $id can't be set by hand: it stays in mode $mode")
        show("This lens has no manual focus")
    }

    /** Back to automatic without telling the camera, because it is about to be set up for another lens. */
    fun reset() {
        job?.cancel()
        current = Focus.Auto
    }

    /** What a tap on the picture can do: not focus while that is held. */
    fun forTaps(lens: LensCaps) = if (current == Focus.Auto) lens else lens.copy(canFocus = false)

    /** Nothing while automatic, which photo and video each do in their own way. */
    fun addTo(request: RequestOptions) {
        val held = current as? Focus.Held ?: return
        request.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        request.set(CaptureRequest.LENS_FOCUS_DISTANCE, held.distance)
    }
}
