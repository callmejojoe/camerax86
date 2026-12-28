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
import android.media.MediaRecorder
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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Lives as long as the process, so a recording is still saved while the activity closes. */
private val videoThread = Executors.newSingleThreadExecutor()
val videoBackground = videoThread.asCoroutineDispatcher()

/** What the preview needs. The camera is only touched when this changes. */
data class SessionSetup(val caps: VideoCaps, val texture: SurfaceTexture, val preview: Size)

/**
 * The camera itself: opens and closes it and keeps one Camera2 session running, with or without a
 * recorder attached. Main thread only; the slow calls are moved to [videoBackground].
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

    /** Null when the session is gone or no longer fits, so the next sync makes a new one. */
    var setup: SessionSetup? = null
    private var device: CameraDevice? = null
    private var deviceClosed = CompletableDeferred<Unit>()
    private var openedAt = 0L
    private var stream: Stream? = null
    private var viewfinder: Pair<SurfaceTexture, Surface>? = null

    /** Written on [videoThread]. */
    @Volatile var lastResult: CaptureResult? = null
        private set

    val cameraId get() = device?.id
    val isOpen get() = device != null
    val isStreaming get() = stream != null
    val watcher get() = stream?.watcher
    val preview get() = (stream?.setup ?: setup)?.preview

    private class Stream(
        val session: CameraCaptureSession,
        val setup: SessionSetup,
        val targets: List<Surface>,
        val fps: Range<Int>?,
        val route: FpsRoute,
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

        override fun onCaptureCompleted(
            session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
        ) {
            lastResult = result
            firstResult.complete(result)
            val time = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            if (time <= lastTime) return
            if (frames++ == 0) firstTime = time
            lastTime = time
            if (time > firstTime) sensorFps = (frames - 1) * 1e9 / (time - firstTime)
        }
    }

    suspend fun open(caps: VideoCaps): CameraDevice {
        device?.let { return it }
        val id = caps.lens.cameraId
        if (!awaitCameraFree(context, id)) log(LogLevel.WARN, "Video", "Camera $id is still in use, trying anyway")
        repeat(2) { attempt ->
            try {
                return openOnce(id)
            } catch (e: Exception) {
                log(LogLevel.WARN, "Video", "Couldn't open camera $id, attempt ${attempt + 1}: $e")
                delay(400)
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
        setup = null
        lastResult = null
        if (closing != null) {
            withContext(videoBackground) { runCatching { closing.close() } }
            withTimeoutOrNull(2000) { deviceClosed.await() }
                ?: log(LogLevel.WARN, "Video", "The camera took too long to close")
        }
        viewfinder?.second?.release()
        viewfinder = null
    }

    private fun onCameraLost(camera: CameraDevice, why: String, broken: Boolean) {
        if (device !== camera) return
        device = null
        stream = null
        setup = null
        log(LogLevel.ERROR, "Video", "Camera lost: $why")
        onLost(broken, SystemClock.elapsedRealtime() - openedAt > 5000)
    }

    private fun surfaceOf(texture: SurfaceTexture): Surface {
        viewfinder?.let { (owner, surface) -> if (owner === texture) return surface else surface.release() }
        return Surface(texture).also { viewfinder = texture to it }
    }

    /** Replaces the current session and waits until frames really arrive. Also starts [recorder]. */
    suspend fun startStream(
        device: CameraDevice,
        setup: SessionSetup,
        recorder: MediaRecorder?,
        gpu: GpuPath?,
        fps: Range<Int>?,
        route: FpsRoute
    ) {
        stream = null
        lastResult = null
        val preview = setup.preview
        setup.texture.setDefaultBufferSize(preview.width, preview.height)
        val targets = listOfNotNull(surfaceOf(setup.texture), gpu?.input ?: recorder?.surface)
        val ready = CompletableDeferred<CameraCaptureSession>()
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                ready.complete(session)
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                ready.completeExceptionally(IOException("The camera refused preview $preview with ${targets.size} streams"))
            }
        }
        val type = if (route == FpsRoute.HIGH_SPEED) SessionConfiguration.SESSION_HIGH_SPEED
            else SessionConfiguration.SESSION_REGULAR
        val config = SessionConfiguration(type, targets.map(::OutputConfiguration), context.mainExecutor, callback)
        config.sessionParameters = buildVideoRequest(device, setup, targets, fps, route, controls()).build()
        if (recorder != null) {
            // Only logged, since some phones say no to things that work.
            val supported = withContext(videoBackground) {
                runCatching { device.isSessionConfigurationSupported(config) }
            }
            log(LogLevel.INFO, "Video", "Session supported=${supported.getOrElse { "unknown ($it)" }}")
        }
        withContext(videoBackground) { device.createCaptureSession(config) }
        val session = withTimeout(5000) { ready.await() }
        val new = Stream(session, setup, targets, fps, route, Watcher())
        stream = new
        submit(new, buildVideoRequest(device, setup, targets, fps, route, controls()), repeating = true)
        if (recorder != null) withContext(videoBackground) {
            recorder.start()
            gpu?.start()
        }
        withTimeoutOrNull(4000) { new.watcher.firstResult.await() } ?: throw IOException("No frames arrived")
    }

    /** Stops the frames, so a recorder can be stopped without losing its end. */
    fun stopRepeating() {
        runCatching { stream?.session?.stopRepeating() }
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
        if (setup == null) return
        try {
            val request = buildVideoRequest(device, stream.setup, stream.targets, stream.fps, stream.route, controls())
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
