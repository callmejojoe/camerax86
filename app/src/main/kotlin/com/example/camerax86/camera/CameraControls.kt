package com.example.camerax86.camera

import android.content.Context
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureResult
import com.example.camerax86.capabilities.LensCaps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** A short on-screen message. The id lets the same text show twice in a row. */
data class UserMessage(val id: Int, val text: String)

/** [shutter] is how long each frame is exposed, in nanoseconds. */
data class ManualExposure(val iso: Int, val shutter: Long) {
    override fun toString() = "ISO $iso ${shutterLabel(shutter)}"
}

/** What a frame was exposed with, or null if the camera didn't say. */
fun exposureOf(result: CaptureResult): ManualExposure? = ManualExposure(
    result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return null,
    result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return null
)

/** What photo and video have in common, so one viewfinder and one set of floating controls serve both. */
interface CameraControls {
    val lens: LensCaps?
    val zoom: Float
    val zoomRange: ClosedFloatingPointRange<Float>
    /** Null if the lens can't be set by hand. */
    val isoRange: IntRange?
    val shutterRange: LongRange?
    /** Null while the camera decides. */
    val manualExposure: ManualExposure?
    /** "AE/AF LOCK" or similar while locked, otherwise null. */
    val activeLock: String?
    val autoExposure: AutoExposureControl
    val whiteBalance: WhiteBalanceControl
    val manualFocus: FocusControl
    val message: UserMessage?

    fun dismissMessage()
    fun changeZoom(ratio: Float)
    /** What automatic exposure uses right now, or null if unknown. */
    fun meteredExposure(): ManualExposure?
    fun changeManualExposure(exposure: ManualExposure)
    /** Of automatic exposure, so this also goes back to that. See [AutoExposureControl.brightness]. */
    fun changeBrightness(steps: Int)
    fun lockExposure()
    /** Brightness, lock, ISO and shutter all back to automatic. */
    fun resetExposure()
    /** Also releases a lock on the picture. */
    fun resetFocus()
    /** Focuses and meters at a point in the viewfinder. False if this lens can do neither. */
    fun focusAt(x: Float, y: Float): Boolean
    /** Like [focusAt], but holds the result until [unlock]. */
    fun lockAt(x: Float, y: Float): Boolean
    fun unlock()
}

/**
 * Waits until nobody has this camera open. CameraX and Camera2 both close it in the background, so
 * without this, photo and video would throw each other out when switching.
 */
suspend fun awaitCameraFree(context: Context, cameraId: String): Boolean {
    val manager = context.getSystemService(CameraManager::class.java)
    val free = CompletableDeferred<Unit>()
    // Reports the current state of every camera right after registering.
    val callback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(id: String) {
            if (id == cameraId) free.complete(Unit)
        }
    }
    manager.registerAvailabilityCallback(context.mainExecutor, callback)
    try {
        return withTimeoutOrNull(3000) { free.await() } != null
    } finally {
        manager.unregisterAvailabilityCallback(callback)
    }
}
