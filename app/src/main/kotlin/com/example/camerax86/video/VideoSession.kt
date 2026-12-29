package com.example.camerax86.video

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.Surface
import com.example.camerax86.camera.awaitCameraFree
import com.example.camerax86.capabilities.VideoCaps
import com.example.camerax86.logging.CameraLog
import com.example.camerax86.logging.LogLevel
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** A camera or GPU that breaks sooner than this would only break again. */
const val WORKED_MS = 5000L

/** Lives as long as the process, so a recording is still saved while the activity closes. */
private val videoThread = Executors.newSingleThreadExecutor()
val videoBackground = videoThread.asCoroutineDispatcher()

/**
 * What the camera has to deliver, and the viewfinder it is for. The camera is only touched when this
 * changes, so starting a recording usually leaves it alone.
 */
data class SessionSetup(
    val caps: VideoCaps,
    val texture: SurfaceTexture,
    /** The size of its frames. */
    val input: Size,
    val fps: Range<Int>?,
    val route: FpsRoute
)

/**
 * The camera itself: opens and closes it and keeps one Camera2 session running, which feeds the
 * [GpuPath] and knows nothing of recorders. Main thread only; the slow calls are moved to
 * [videoBackground].
 *
 * @param controls asked for every request, so it always sends the latest ones
 * @param onLost after the camera went away by itself. The first is true if it broke, the second if it
 *   had been working for a while.
 */
class VideoSession(
    private val context: Context,
    private val controls: () -> RequestControls,
    private val onLost: (broken: Boolean, worked: Boolean) -> Unit,
    private val log: CameraLog
) {
    private val manager = context.getSystemService(CameraManager::class.java)

    private var device: CameraDevice? = null
    private var deviceClosed = CompletableDeferred<Unit>()
    private var openedAt = 0L
    private var stream: Stream? = null

    /** Written on [videoThread]. */
    @Volatile var lastResult: CaptureResult? = null
        private set

    val cameraId get() = device?.id
    val isOpen get() = device != null
    val isStreaming get() = stream != null
    val watcher get() = stream?.watcher
    /** What is running now. Null if nothing is, so the next sync starts it. */
    val setup get() = stream?.setup

    private class Stream(
        val session: CameraCaptureSession,
        val setup: SessionSetup,
        val target: Surface,
        val watcher: Watcher
    )

    inner class Watcher : CameraCaptureSession.CaptureCallback() {
        val firstResult = CompletableDeferred<CaptureResult>()
        private var frames = 0
        private var firstTime = 0L
        private var lastTime = 0L
        /** What the sensor really delivers. Repeated frames would share a time and count once. */
        @Volatile var sensorFps = 0.0
            private set

        /** Every frame of this session. */
        @Volatile var total = 0
            private set

        /** Starts measuring again. Call on [videoBackground]. */
        fun restart() {
            frames = 0
            sensorFps = 0.0
        }

        override fun onCaptureCompleted(
            session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
        ) {
            lastResult = result
            firstResult.complete(result)
            val time = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            if (time <= lastTime) return
            if (frames++ == 0) firstTime = time
            lastTime = time
            total++
            if (time > firstTime) sensorFps = (frames - 1) * 1e9 / (time - firstTime)
        }
    }

    suspend fun open(caps: VideoCaps): CameraDevice {
        device?.let { return it }
        val id = caps.lens.cameraId
        repeat(2) { attempt ->
            try {
                return openOnce(id)
            } catch (e: Exception) {
                log(LogLevel.WARN, "Video", "Couldn't open camera $id, attempt ${attempt + 1}: $e")
                delay(400)
                if (!awaitCameraFree(context, id)) log(LogLevel.WARN, "Video", "Camera $id is still in use")
            }
        }
        return openOnce(id)
    }

    @SuppressLint("MissingPermission") // MainActivity only starts the cameras with permission
    private suspend fun openOnce(id: String): CameraDevice {
        val opened = CompletableDeferred<CameraDevice>()
        val closed = CompletableDeferred<Unit>()
        val callback = object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (!opened.complete(camera)) camera.close() // came after the timeout
            }

            override fun onDisconnected(camera: CameraDevice) = lost(camera, "disconnected", false)

            override fun onError(camera: CameraDevice, error: Int) = lost(camera, "error $error", true)

            override fun onClosed(camera: CameraDevice) {
                closed.complete(Unit)
            }

            private fun lost(camera: CameraDevice, why: String, broken: Boolean) {
                camera.close()
                if (!opened.completeExceptionally(IOException("Camera $why"))) onCameraLost(camera, why, broken)
            }
        }
        withContext(videoBackground) { manager.openCamera(id, context.mainExecutor, callback) }
        try {
            return withTimeout(5000) { opened.await() }.also {
                device = it
                deviceClosed = closed
                openedAt = SystemClock.elapsedRealtime()
            }
        } finally {
            opened.cancel()
        }
    }

    suspend fun close() {
        val closing = device
        device = null
        stream = null
        lastResult = null
        if (closing != null) {
            withContext(videoBackground) { runCatching { closing.close() } }
            withTimeoutOrNull(2000) { deviceClosed.await() }
                ?: log(LogLevel.WARN, "Video", "The camera took too long to close")
        }
    }

    private fun onCameraLost(camera: CameraDevice, why: String, broken: Boolean) {
        if (device !== camera) return
        device = null
        stream = null
        log(LogLevel.ERROR, "Video", "Camera lost: $why")
        onLost(broken, SystemClock.elapsedRealtime() - openedAt > WORKED_MS)
    }

    /**
     * Replaces the current session and waits until frames really arrive.
     *
     * @param target from [GpuPath.inputFor]
     */
    suspend fun startStream(device: CameraDevice, setup: SessionSetup, target: Surface) {
        stream = null
        lastResult = null
        val ready = CompletableDeferred<CameraCaptureSession>()
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                ready.complete(session)
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                ready.completeExceptionally(IOException("The camera refused ${setup.input} at ${setup.fps} fps"))
            }
        }
        val type = if (setup.route == FpsRoute.HIGH_SPEED) SessionConfiguration.SESSION_HIGH_SPEED
            else SessionConfiguration.SESSION_REGULAR
        val config = SessionConfiguration(type, listOf(OutputConfiguration(target)), context.mainExecutor, callback)
        config.sessionParameters = buildVideoRequest(device, setup, target, controls()).build()
        log(LogLevel.INFO, "Video", "Camera to GPU: ${setup.input} at ${setup.fps} fps (${setup.route})")
        val session = try {
            withContext(videoBackground) { device.createCaptureSession(config) }
            withTimeout(5000) { ready.await() }
        } catch (e: Exception) {
            // Only asked now, since it takes a while and some phones say no to things that work.
            val supported = withContext(NonCancellable + videoBackground) {
                runCatching { device.isSessionConfigurationSupported(config) }
            }
            log(LogLevel.WARN, "Video", "No session, supported=${supported.getOrElse { "unknown ($it)" }}: $e")
            throw e
        }
        val new = Stream(session, setup, target, Watcher())
        submit(new, buildVideoRequest(device, setup, target, controls()), repeating = true)
        withTimeoutOrNull(4000) { new.watcher.firstResult.await() } ?: throw IOException("No frames arrived")
        if (this.device !== device) throw IOException("The camera went away")
        stream = new
        applyControls() // they could have changed meanwhile
    }

    private fun submit(stream: Stream, request: CaptureRequest.Builder, repeating: Boolean) {
        val session = stream.session
        if (session is CameraConstrainedHighSpeedCaptureSession) {
            val burst = session.createHighSpeedRequestList(request.build())
            if (repeating) session.setRepeatingBurstRequests(burst, videoThread, stream.watcher)
            else session.captureBurstRequests(burst, videoThread, stream.watcher)
        } else {
            if (repeating) session.setSingleRepeatingRequest(request.build(), videoThread, stream.watcher)
            else session.captureSingleRequest(request.build(), videoThread, stream.watcher)
        }
    }

    /** Sends the current controls to the camera. [afTrigger] is for a single extra frame. */
    fun applyControls(afTrigger: Int? = null) {
        val stream = stream ?: return
        val device = device ?: return
        try {
            val request = buildVideoRequest(device, stream.setup, stream.target, controls())
            if (afTrigger != null) request.set(CaptureRequest.CONTROL_AF_TRIGGER, afTrigger)
            submit(stream, request, repeating = afTrigger == null)
        } catch (e: CameraAccessException) {
            log(LogLevel.WARN, "Video", "Controls not applied: $e")
        } catch (e: IllegalStateException) { // the session is just being replaced
            log(LogLevel.DEBUG, "Video", "Controls not applied: $e")
        } catch (e: IllegalArgumentException) {
            log(LogLevel.WARN, "Video", "Controls refused: $e")
        }
    }
}
