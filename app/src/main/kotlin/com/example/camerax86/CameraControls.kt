package com.example.camerax86

import android.content.Context
import android.hardware.camera2.CameraManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** A short on-screen message. The id lets the same text show twice in a row. */
data class UserMessage(val id: Int, val text: String)

/** What photo and video have in common, so one viewfinder and one set of sliders serve both. */
interface CameraControls {
    val lens: LensCaps?
    val zoom: Float
    val zoomRange: ClosedFloatingPointRange<Float>
    val evIndex: Int
    /** "AE/AF LOCK" or similar while locked, otherwise null. */
    val activeLock: String?
    val message: UserMessage?

    fun dismissMessage()
    fun changeZoom(ratio: Float)
    fun changeExposure(index: Int)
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
