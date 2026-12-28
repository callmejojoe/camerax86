package com.example.camerax86.camera

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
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

/** Somewhere to put parts of a capture request. Photo and video each have their own. */
interface RequestOptions {
    fun <T : Any> set(key: CaptureRequest.Key<T>, value: T)
}

/**
 * White balance for photo and video. Main thread only. The public state is Compose state.
 *
 * @param lastFrame what the camera said about its latest frame
 * @param apply sends the current controls to the camera, which asks for [addTo]
 */
class WhiteBalanceControl(
    private val scope: CoroutineScope,
    private val lens: () -> LensCaps?,
    private val lastFrame: () -> CaptureResult?,
    private val apply: () -> Unit,
    private val show: (String) -> Unit,
    private val log: CameraLog
) {
    var current by mutableStateOf<WhiteBalance>(WhiteBalance.Auto)
        private set
    /** Lenses that take the gains but don't use them. */
    private var ignoring by mutableStateOf(emptySet<String>())

    /** From the sensor's colours to the screen's. Kept from automatic mode, where the camera knows best. */
    private var colours: ColorSpaceTransform? = null
    /** False while a new session finds its white balance, because a lock would hold on to nothing. */
    private var settled = true
    private var job: Job? = null

    /** Null if this lens can't be set by hand. */
    private val model get() = lens()?.takeIf { it.cameraId !in ignoring }?.whiteBalanceModel
    val canSetManually get() = model != null
    /** Offered instead of the sliders. */
    val presets get() = lens()?.lights.orEmpty()
    val isAvailable get() = canSetManually || presets.isNotEmpty() || lens()?.canLockWhiteBalance == true

    /** What the camera uses right now, or null if it doesn't say. */
    fun metered(): WhiteBalance.Manual? {
        val gains = lastFrame()?.get(CaptureResult.COLOR_CORRECTION_GAINS) ?: return null
        val green = (gains.greenEven + gains.greenOdd) / 2
        if (green <= 0 || gains.red <= 0 || gains.blue <= 0) return null
        return model?.settingFor(Gains(gains.red / green, gains.blue / green))
    }

    fun automatic() = change(WhiteBalance.Auto)

    fun lock() {
        val held = metered()
        when {
            lens()?.canLockWhiteBalance == true && current == WhiteBalance.Auto -> change(WhiteBalance.Locked)
            current != WhiteBalance.Auto -> Unit // doesn't move anyway
            held != null -> change(held)
            else -> show("This lens can't lock white balance")
        }
    }

    fun change(new: WhiteBalance) {
        if (new == current) return
        if (new is WhiteBalance.Manual && !prepareManual()) return
        // Sliding would fill the log.
        if (new !is WhiteBalance.Manual || current !is WhiteBalance.Manual) log(LogLevel.INFO, "White balance", "$new")
        job?.cancel()
        settled = true
        current = new
        apply()
        if (new is WhiteBalance.Manual) job = scope.launch { checkManual(new) }
    }

    /** The camera needs the colours too, and only tells them while it is in charge itself. */
    private fun prepareManual(): Boolean {
        if (current is WhiteBalance.Manual && colours != null) return true
        lastFrame()?.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { colours = it }
        if (colours != null) return true
        giveUpManual("it doesn't report a colour transform")
        return false
    }

    private suspend fun checkManual(asked: WhiteBalance.Manual) {
        delay(1000) // starts again with every move of a slider
        val frame = lastFrame() ?: return
        val mode = frame.get(CaptureResult.CONTROL_AWB_MODE)
        log(LogLevel.INFO, "White balance", "Asked for $asked, the camera reports mode $mode, ${metered()}")
        if (mode == null || mode == CameraMetadata.CONTROL_AWB_MODE_OFF) return
        current = WhiteBalance.Auto
        apply()
        giveUpManual("it stays in mode $mode")
    }

    private fun giveUpManual(why: String) {
        val id = lens()?.cameraId ?: return
        ignoring = ignoring + id
        log(LogLevel.WARN, "White balance", "Lens $id can't be set by hand: $why. Presets: ${presets.map { it.label }}")
        show(if (presets.isEmpty()) "This lens has no manual white balance" else "Not possible on this lens, use a preset")
    }

    /** Back to automatic without telling the camera, because it is about to be set up for another lens. */
    fun reset() {
        job?.cancel()
        settled = true
        current = WhiteBalance.Auto
        colours = null
    }

    /** Call before the camera is set up again. A lock is made again once white balance has settled. */
    fun renewLock() {
        if (current != WhiteBalance.Locked) return
        settled = false
        job?.cancel()
        job = scope.launch {
            delay(500)
            withTimeoutOrNull(4000) {
                while (lastFrame()?.get(CaptureResult.CONTROL_AWB_STATE) != CameraMetadata.CONTROL_AWB_STATE_CONVERGED) {
                    delay(50)
                }
            }
            settled = true
            apply()
        }
    }

    fun addTo(request: RequestOptions) {
        when (val setting = current) {
            WhiteBalance.Auto -> {
                request.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
            }
            WhiteBalance.Locked -> {
                request.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                request.set(CaptureRequest.CONTROL_AWB_LOCK, settled)
            }
            is WhiteBalance.Preset -> request.set(CaptureRequest.CONTROL_AWB_MODE, setting.light.mode)
            is WhiteBalance.Manual -> {
                val gains = model?.gainsFor(setting) ?: return
                val colours = colours ?: return
                // Below 1 a colour could never get fully bright, which would tint the highlights.
                val lowest = minOf(1f, gains.red, gains.blue)
                val green = 1 / lowest
                request.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
                request.set(
                    CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
                )
                request.set(
                    CaptureRequest.COLOR_CORRECTION_GAINS,
                    RggbChannelVector(gains.red / lowest, green, green, gains.blue / lowest)
                )
                request.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, colours)
            }
        }
    }
}
