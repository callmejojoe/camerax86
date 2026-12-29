package com.example.camerax86.camera

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
 * Makes automatic exposure brighter or darker, or holds it, for photo and video. Works like
 * [WhiteBalanceControl]. ISO and shutter by hand replace it, see [ManualExposure].
 */
class AutoExposureControl(
    private val scope: CoroutineScope,
    private val lens: () -> LensCaps?,
    private val lastFrame: () -> CaptureResult?,
    private val apply: () -> Unit,
    private val show: (String) -> Unit,
    private val log: CameraLog
) {
    /** In steps of the lens. 0 is what the camera thinks is right. */
    var brightness by mutableIntStateOf(0)
        private set
    var locked by mutableStateOf(false)
        private set
    /** False while a new session finds its exposure, because a lock would hold on to nothing. */
    private var settled = true
    private var job: Job? = null

    /** Null if this lens can't do it. */
    val range: IntRange?
        get() = lens()?.takeIf { it.hasExposureCompensation }?.evRange?.let { it.lower..it.upper }
    val isAvailable get() = range != null || lens()?.hasExposureLock == true
    val isAutomatic get() = brightness == 0 && !locked
    val label get() = brightnessLabel(brightness, lens()?.evStep ?: 0f)

    /** Also works while locked: the lock then holds the new brightness. */
    fun changeBrightness(steps: Int) {
        val new = steps.coerceIn(range ?: return)
        if (new == brightness) return
        brightness = new
        apply()
        if (!settled) return // the job is still needed for the lock
        job?.cancel()
        job = scope.launch {
            delay(1000) // starts again with every move of the slider, which would fill the log
            val frame = lastFrame() ?: return@launch
            log(LogLevel.INFO, "Exposure", "Asked for ${this@AutoExposureControl}, the camera reports " +
                "step ${frame.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION)}, " +
                "lock=${frame.get(CaptureResult.CONTROL_AE_LOCK)}, ${exposureOf(frame)}")
        }
    }

    fun lock() {
        if (locked) return
        if (lens()?.hasExposureLock != true) return show("This lens can't lock exposure")
        locked = true
        log(LogLevel.INFO, "Exposure", "Locked at ${lastFrame()?.let(::exposureOf)}")
        apply()
    }

    /** Back to automatic without telling the camera, because the caller does or it is set up again anyway. */
    fun reset() {
        job?.cancel()
        settled = true
        brightness = 0
        locked = false
    }

    /** Call before the camera is set up again. A lock is made again once exposure has settled. */
    fun renewLock() {
        if (!locked) return
        settled = false
        job?.cancel()
        job = scope.launch {
            delay(500)
            withTimeoutOrNull(4000) {
                while (lastFrame()?.get(CaptureResult.CONTROL_AE_STATE) !in SettledStates) delay(50)
            }
            settled = true
            apply()
        }
    }

    /** What a tap on the picture can do: not measure exposure while that is held. */
    fun forTaps(lens: LensCaps) =
        if (locked) lens.copy(canMeterExposure = false, canLockExposure = false) else lens

    /** @param alsoLocked by something else */
    fun addTo(request: RequestOptions, alsoLocked: Boolean = false) {
        val lens = lens() ?: return
        if (lens.hasExposureCompensation) request.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, brightness)
        if (lens.hasExposureLock) request.set(CaptureRequest.CONTROL_AE_LOCK, locked && settled || alsoLocked)
    }

    /** For the log. */
    override fun toString() = when {
        isAutomatic -> "auto"
        else -> "$label EV" + if (locked) " locked" else ""
    }

    private companion object {
        val SettledStates = setOf(
            CameraMetadata.CONTROL_AE_STATE_CONVERGED, CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED
        )
    }
}
