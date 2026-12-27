package com.example.camerax86

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import androidx.camera.core.CameraSelector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.camerax86.data.AppLog
import com.example.camerax86.data.LogLevel
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

enum class RecordState { IDLE, STARTING, RECORDING, PAUSED, SAVING }

/** Lives as long as the process, so a recording is still saved while the activity closes. */
private val videoThread = Executors.newSingleThreadExecutor()
private val background = videoThread.asCoroutineDispatcher()

private const val AUDIO_SAMPLE_RATE = 48_000
private const val AUDIO_BITRATE = 128_000
/** Recording stops with this much left, so the file can be finished and the phone keeps working. */
private const val RESERVED_BYTES = 200_000_000L

/**
 * Video mode: preview, controls and recording with Camera2 and MediaRecorder. The public state is
 * Compose state. Main thread only; the slow calls are moved to [background].
 *
 * [sync] brings the camera in line with what is wanted right now, so everything that changes the
 * situation (surface, lens, size, app going away) just calls it.
 */
class VideoCamera(private val context: Context, private val onSaved: () -> Unit) : CameraControls {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val store = VideoSettingsStore(context)
    private val videos = VideoStore(context)
    private val scope = MainScope()
    /** Opening, starting, stopping and closing take turns. */
    private val steps = Mutex()

    var settings by mutableStateOf(store.load())
        private set
    var state by mutableStateOf(RecordState.IDLE)
        private set
    var seconds by mutableLongStateOf(0)
        private set
    /** 0..1, or null while recording without sound. */
    var level by mutableStateOf<Float?>(null)
        private set
    var torch by mutableStateOf(false)
        private set
    var freeBytes by mutableLongStateOf(0)
        private set
    private var caps by mutableStateOf<VideoCaps?>(null)
    private var failed by mutableStateOf(store.failed)

    override var lens by mutableStateOf<LensCaps?>(null)
        private set
    override var zoom by mutableFloatStateOf(1f)
        private set
    override var evIndex by mutableIntStateOf(0)
        private set
    override var activeLock by mutableStateOf<String?>(null)
        private set
    override var message by mutableStateOf<UserMessage?>(null)
        private set
    override val zoomRange get() = caps?.zoomRange ?: 1f..1f

    // What actually applies on the current lens, whatever the saved settings ask for.

    val busy get() = state != RecordState.IDLE
    val codecs get() = caps?.options?.keys.orEmpty().filter { optionsFor(it).isNotEmpty() }
    val codec get() = settings.codec.takeIf { it in codecs } ?: codecs.firstOrNull() ?: VideoCodec.H264
    val options get() = optionsFor(codec)
    val option: VideoOption?
        get() = options.find { it.key == settings.options[lens?.facing] } ?: options.safest()
    val bitrates get() = bitratesFor(codec)
    val bitrate: Int
        get() {
            val option = option ?: return 0
            return settings.bitrate?.takeIf { it in bitrates } ?: defaultBitrate(option, codec, bitrates)
        }
    val stockProcessing get() = settings.stockProcessing || lens?.canTurnOffProcessing != true
    val canStabilise get() = caps?.canStabilise == true
    val hasTorch get() = caps?.hasTorch == true
    val hiddenCount get() = failed.size
    val megabytesPerMinute get() = megabytesPerMinute(bitrate + if (hasMic) AUDIO_BITRATE else 0)
    val minutesLeft get() = ((freeBytes - RESERVED_BYTES).coerceAtLeast(0) / 1e6 / megabytesPerMinute).toInt()

    private var hasMic by mutableStateOf(false)

    private val capsCache = mutableMapOf<String, VideoCaps>()
    private var active = false
    private var started = false
    private var textureView: TextureView? = null
    private var texture: SurfaceTexture? = null
    private var deviceTurn = 0
    private var thermalStatus = PowerManager.THERMAL_STATUS_NONE

    private var device: CameraDevice? = null
    private var deviceClosed = CompletableDeferred<Unit>()
    private var openedAt = 0L
    private var stream: Stream? = null
    private var viewfinder: Pair<SurfaceTexture, Surface>? = null
    private var setup: Setup? = null
    private var recording: Recording? = null
    private var ticker: Job? = null
    private var focusJob: Job? = null
    /** Where focus and exposure are measured, 0..1 in the upright viewfinder. Null for automatic. */
    private var focusPoint: Pair<Float, Float>? = null
    private var exposureLocked = false

    /** Written on [videoThread]. */
    @Volatile private var lastResult: CaptureResult? = null

    /** What the preview needs. The camera is only touched when this changes. */
    private data class Setup(val caps: VideoCaps, val texture: SurfaceTexture, val preview: Size)

    private class Stream(
        val session: CameraCaptureSession,
        val targets: List<Surface>,
        val preview: Size,
        val fps: Range<Int>?,
        val route: FpsRoute,
        val watcher: Watcher
    )

    private data class Plan(val option: VideoOption, val codec: VideoCodec, val bitrate: Int, val sound: Boolean) {
        override fun toString() = "${option.title} (${option.key}, ${option.route}) ${codec.label} " +
            "${mbpsLabel(bitrate)} ${if (sound) "with sound" else "no sound"}"
    }

    private class Recording(val plan: Plan, val recorder: MediaRecorder, val file: VideoFile) {
        private var counted = 0L
        private var runningSince: Long? = SystemClock.elapsedRealtime()
        /** Without the pauses. */
        val elapsedMs get() = counted + (runningSince?.let { SystemClock.elapsedRealtime() - it } ?: 0)

        fun clock(running: Boolean) {
            counted = elapsedMs
            runningSince = if (running) SystemClock.elapsedRealtime() else null
        }
    }

    private inner class Watcher : CameraCaptureSession.CaptureCallback() {
        val firstResult = CompletableDeferred<CaptureResult>()

        override fun onCaptureCompleted(
            session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
        ) {
            lastResult = result
            firstResult.complete(result)
        }
    }

    private val rotationListener = object : OrientationEventListener(context) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation != ORIENTATION_UNKNOWN) deviceTurn = quarterTurn(orientation)
        }
    }

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        val hotter = status > thermalStatus
        thermalStatus = status
        if (!hotter || recording == null) return@OnThermalStatusChangedListener
        log(LogLevel.WARN, "Heat", "Thermal status went up to $status while recording")
        if (status >= PowerManager.THERMAL_STATUS_CRITICAL) stopRecording("Phone too hot, video saved")
        else if (status >= PowerManager.THERMAL_STATUS_SEVERE) show("The phone is getting hot")
    }

    // Setup

    fun start(owner: LifecycleOwner) = owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            started = true
            rotationListener.enable()
            power.addThermalStatusListener(context.mainExecutor, thermalListener)
            requestSync()
        }

        override fun onResume(owner: LifecycleOwner) = refreshStatus()

        override fun onPause(owner: LifecycleOwner) {
            if (busy) stopRecording("Left the app, video saved")
        }

        override fun onStop(owner: LifecycleOwner) {
            started = false
            rotationListener.disable()
            power.removeThermalStatusListener(thermalListener)
            requestSync()
        }
    })

    fun attachTo(view: TextureView) {
        textureView = view
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(new: SurfaceTexture, width: Int, height: Int) {
                texture = new
                requestSync()
            }

            // TextureView resets the buffer size to its own size here.
            override fun onSurfaceTextureSizeChanged(changed: SurfaceTexture, width: Int, height: Int) {
                (stream?.preview ?: setup?.preview)?.let { changed.setDefaultBufferSize(it.width, it.height) }
            }

            /** False: the camera may still be drawing on it, so it is released after closing. */
            override fun onSurfaceTextureDestroyed(old: SurfaceTexture): Boolean {
                if (texture === old) texture = null
                scope.launch {
                    sync()
                    old.release()
                }
                return false
            }

            override fun onSurfaceTextureUpdated(updated: SurfaceTexture) = Unit
        }
    }

    /** Turns video mode on, or changes the lens while it is on. */
    fun open(lens: LensCaps) {
        if (busy) return show("Stop recording first")
        if (lens.facing != this.lens?.facing) {
            zoom = 1f
            evIndex = 0
            torch = false
        }
        active = true
        clearFocus()
        this.lens = lens
        caps = null
        refreshStatus()
        scope.launch {
            try {
                val read = capsCache[lens.cameraId] ?: withContext(background) { readVideoCaps(context, lens) }
                if (capsCache.put(lens.cameraId, read) == null) {
                    read.reports.forEach { (tag, text) -> AppLog.write(LogLevel.INFO, tag, text, lens.cameraId) }
                    log(LogLevel.INFO, "Video", "Hidden after failing earlier: ${failed.ifEmpty { "nothing" }}")
                }
                if (this@VideoCamera.lens !== lens) return@launch // swapped again meanwhile
                caps = read
                if (option == null) return@launch fail("This lens can't record video")
                sync()
            } catch (e: Exception) {
                fail("This lens can't record video", e)
            }
        }
    }

    /** Leaves video mode. Returns once the camera is closed, so photo mode can have it. */
    suspend fun close() {
        active = false
        torch = false
        clearFocus()
        // In our own scope: switching back quickly cancels the caller, but not the closing.
        scope.launch { sync() }.join()
    }

    private fun requestSync() {
        scope.launch { sync() }
    }

    private fun wanted(): Setup? {
        if (!active || !started) return null
        val caps = caps ?: return null
        return Setup(caps, texture ?: return null, previewSize(caps, option ?: return null) ?: return null)
    }

    private suspend fun sync() = steps.withLock {
        val want = wanted()
        // The options are frozen while recording, so only the surface or the app can go away.
        if (recording != null) {
            if (want != null && want.texture === setup?.texture) return@withLock
            finish("Recording interrupted, video saved")
        }
        if (want == setup && (want != null || device == null)) return@withLock
        if (want == null || want.caps.lens.cameraId != device?.id) closeDevice()
        if (want == null) return@withLock
        try {
            startPreview(want)
        } catch (e: Exception) {
            closeDevice()
            fail("Camera unavailable", e)
        }
    }

    private suspend fun startPreview(want: Setup) {
        val device = openDevice(want.caps)
        setup = want
        openStream(device, want, want.preview, null, want.caps.previewFps, FpsRoute.LISTED)
        lastResult?.let { log(LogLevel.INFO, "Processing", "Video preview: ${describeVideoModes(it)}") }
    }

    /** In the video's shape, so the viewfinder shows what is recorded, and no bigger than the screen. */
    private fun previewSize(caps: VideoCaps, option: VideoOption): Size? =
        caps.previewSizes.minWithOrNull(previewOrder(option.ratio, context.resources.displayMetrics))

    @SuppressLint("MissingPermission") // MainActivity only starts the cameras with permission
    private suspend fun openDevice(caps: VideoCaps): CameraDevice {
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

    @SuppressLint("MissingPermission")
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
        withContext(background) { manager.openCamera(id, context.mainExecutor, callback) }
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

    private suspend fun closeDevice() {
        val closing = device
        device = null
        stream = null
        setup = null
        lastResult = null
        if (closing != null) {
            withContext(background) { runCatching { closing.close() } }
            withTimeoutOrNull(2000) { deviceClosed.await() }
                ?: log(LogLevel.WARN, "Video", "The camera took too long to close")
        }
        viewfinder?.second?.release()
        viewfinder = null
    }

    private fun surfaceOf(texture: SurfaceTexture): Surface {
        viewfinder?.let { (owner, surface) -> if (owner === texture) return surface else surface.release() }
        return Surface(texture).also { viewfinder = texture to it }
    }

    private fun onCameraLost(camera: CameraDevice, why: String, broken: Boolean) {
        if (device !== camera) return
        device = null
        stream = null
        setup = null
        log(LogLevel.ERROR, "Video", "Camera lost: $why")
        val worked = SystemClock.elapsedRealtime() - openedAt > 5000
        scope.launch {
            // If it was reopened by now, the current recording belongs to the new one.
            steps.withLock { if (device == null) finish("Camera stopped, video saved", cameraBroke = broken) }
            if (broken && worked) sync() // but don't keep reopening a camera that fails at once
            else if (device == null) {
                show(if (broken) "Camera error, try reopening the app" else "Another app is using the camera")
            }
        }
    }

    // Camera session

    /** Replaces the current session and waits until frames really arrive. */
    private suspend fun openStream(
        device: CameraDevice,
        setup: Setup,
        preview: Size,
        recorder: MediaRecorder?,
        fps: Range<Int>?,
        route: FpsRoute
    ) {
        stream = null
        lastResult = null
        setup.texture.setDefaultBufferSize(preview.width, preview.height)
        val targets = listOfNotNull(surfaceOf(setup.texture), recorder?.surface)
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
        config.sessionParameters = buildRequest(device, setup, preview, targets, fps, route).build()
        if (recorder != null) {
            // Only logged, since some phones say no to things that work.
            val supported = withContext(background) {
                runCatching { device.isSessionConfigurationSupported(config) }
            }
            log(LogLevel.INFO, "Video", "Session supported=${supported.getOrElse { "unknown ($it)" }}")
        }
        withContext(background) { device.createCaptureSession(config) }
        val session = withTimeout(5000) { ready.await() }
        val new = Stream(session, targets, preview, fps, route, Watcher())
        stream = new
        submit(new, buildRequest(device, setup, preview, targets, fps, route), repeating = true)
        if (recorder != null) withContext(background) { recorder.start() }
        withTimeoutOrNull(4000) { new.watcher.firstResult.await() } ?: throw IOException("No frames arrived")
        // A new session starts with fresh focus and exposure, so a lock has to be made again.
        focusPoint?.takeIf { activeLock != null }?.let { measureAt(it, lock = true) }
    }

    private fun buildRequest(
        device: CameraDevice, setup: Setup, preview: Size, targets: List<Surface>, fps: Range<Int>?, route: FpsRoute
    ): CaptureRequest.Builder {
        val caps = setup.caps
        val lens = caps.lens
        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        targets.forEach(request::addTarget)
        request.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        request.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        if (fps != null) request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
        if (route == FpsRoute.VENDOR) {
            // 1 should mean 60 FPS. That's from memory of MediaTek's own camera app, not documented.
            caps.vendorFpsKey?.let { request.set(it, intArrayOf(1)) }
        }
        if (lens.hasExposureCompensation) request.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex)
        if (lens.canLockExposure) request.set(CaptureRequest.CONTROL_AE_LOCK, exposureLocked)

        if (caps.hasZoomRatio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            request.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else {
            request.set(CaptureRequest.SCALER_CROP_REGION, zoomedArea(caps))
        }

        val point = focusPoint
        if (point != null) {
            val area = arrayOf(meteringArea(caps, preview, point))
            if (lens.canFocus) request.set(CaptureRequest.CONTROL_AF_REGIONS, area)
            if (lens.canMeterExposure) request.set(CaptureRequest.CONTROL_AE_REGIONS, area)
        }
        if (point != null && lens.canFocus) {
            request.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        } else if (caps.hasContinuousFocus) {
            request.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        }

        if (caps.hasTorch) request.set(
            CaptureRequest.FLASH_MODE,
            if (torch) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
        )
        // Not both at once: Android warns that they can work against each other.
        val electronic = settings.stabilise && caps.hasVideoStabilisation
        val optical = settings.stabilise && !electronic
        if (caps.hasVideoStabilisation) request.set(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            if (electronic) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
            else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        )
        if (caps.hasOpticalStabilisation) request.set(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            if (optical) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
            else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
        )
        if (!stockProcessing) {
            if (lens.canTurnOffNoiseReduction) {
                request.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
            }
            if (lens.canTurnOffEdge) request.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
        }
        return request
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
    private fun applyControls(afTrigger: Int? = null) {
        val stream = stream ?: return
        val device = device ?: return
        val setup = setup ?: return
        try {
            val request = buildRequest(device, setup, stream.preview, stream.targets, stream.fps, stream.route)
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

    // Settings

    fun update(new: VideoSettings) {
        if (new == settings) return
        if (busy) return show("Stop recording first")
        settings = new
        store.save(new)
        scope.launch {
            sync()
            applyControls()
        }
    }

    fun selectOption(option: VideoOption) {
        val facing = lens?.facing ?: return
        clearFocus()
        update(settings.copy(options = settings.options + (facing to option.key), bitrate = null))
    }

    fun selectCodec(codec: VideoCodec) = update(settings.copy(codec = codec, bitrate = null))

    fun toggleTorch() {
        torch = !torch
        applyControls()
    }

    /** Offers everything again that was hidden because it failed. */
    fun retryHidden() {
        log(LogLevel.INFO, "Video", "Offering again: $failed")
        failed = emptySet()
        store.failed = failed
    }

    private fun bitratesFor(codec: VideoCodec) =
        caps?.encoders?.get(codec)?.let { bitrateSteps(it.bitrates) } ?: listOf(5_000_000)

    private fun optionsFor(codec: VideoCodec) =
        caps?.options?.get(codec).orEmpty().filter { failKey(it, codec) !in failed }

    /** Has the firmware in it, because an update may fix or break things. */
    private fun failKey(option: VideoOption, codec: VideoCodec) =
        "${lens?.cameraId} ${option.key} ${codec.name} ${Build.FINGERPRINT}"

    /** Updates what can change behind the app's back: free storage and the microphone permission. */
    fun refreshStatus() {
        hasMic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        scope.launch { freeBytes = withContext(background) { videos.freeBytes() } }
    }

    // Zoom, exposure and focus

    override fun changeZoom(ratio: Float) {
        zoom = ratio.coerceIn(zoomRange)
        applyControls()
    }

    override fun changeExposure(index: Int) {
        val range = lens?.takeIf { it.hasExposureCompensation }?.evRange ?: return
        evIndex = range.clamp(index)
        applyControls()
    }

    override fun focusAt(x: Float, y: Float) = startFocus(x, y, lock = false)

    override fun lockAt(x: Float, y: Float) = startFocus(x, y, lock = true)

    private fun startFocus(x: Float, y: Float, lock: Boolean): Boolean {
        val view = textureView?.takeIf { it.width > 0 && it.height > 0 } ?: return false
        val lens = lens ?: return false
        if (stream == null) return false
        val label = lens.lockLabel
        if (lock && label == null) {
            show("This lens can't lock focus or exposure")
            return false
        }
        if (!lens.canFocus && !lens.canMeterExposure) {
            show("This lens has fixed focus")
            return false
        }
        activeLock = if (lock) label else null
        if (lock) log(LogLevel.INFO, "Focus", "$label at ${x.toInt()},${y.toInt()}")
        measureAt(x / view.width to y / view.height, lock)
        return true
    }

    private fun measureAt(point: Pair<Float, Float>, lock: Boolean) {
        val lens = lens ?: return
        focusJob?.cancel()
        focusPoint = point
        exposureLocked = false
        applyControls()
        if (lens.canFocus) applyControls(CameraMetadata.CONTROL_AF_TRIGGER_START)
        focusJob = scope.launch {
            if (lock) {
                // Give it a moment to react, then hold whatever it settles on.
                delay(300)
                withTimeoutOrNull(2500) { while (!hasSettled(lens)) delay(50) }
                exposureLocked = lens.canLockExposure
                applyControls()
            } else {
                delay(5000)
                unlock()
            }
        }
    }

    private fun hasSettled(lens: LensCaps): Boolean {
        val result = lastResult ?: return false
        val focused = !lens.canFocus || result.get(CaptureResult.CONTROL_AF_STATE) in setOf(
            CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED, CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
        )
        val exposed = result.get(CaptureResult.CONTROL_AE_STATE) in setOf(
            null, CameraMetadata.CONTROL_AE_STATE_CONVERGED, CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED
        )
        return focused && exposed
    }

    override fun unlock() {
        if (activeLock != null) log(LogLevel.INFO, "Focus", "$activeLock released")
        val hadPoint = focusPoint != null
        clearFocus()
        if (!hadPoint) return
        if (lens?.canFocus == true) applyControls(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        applyControls()
    }

    private fun clearFocus() {
        focusJob?.cancel()
        focusPoint = null
        exposureLocked = false
        activeLock = null
    }

    private fun zoomedArea(caps: VideoCaps): Rect {
        val all = caps.sensorArea
        val width = (all.width() / zoom).roundToInt()
        val height = (all.height() / zoom).roundToInt()
        val left = (all.width() - width) / 2
        val top = (all.height() - height) / 2
        return Rect(left, top, left + width, top + height)
    }

    private fun meteringArea(caps: VideoCaps, preview: Size, point: Pair<Float, Float>): MeteringRectangle {
        // With a zoom ratio, these coordinates already cover only the zoomed part.
        val area = if (caps.hasZoomRatio) caps.sensorArea else zoomedArea(caps)
        val front = caps.lens.facing == CameraSelector.LENS_FACING_FRONT
        val (x, y) = viewToSensor(point.first, point.second, caps.sensorOrientation, mirrored = front)
        // The stream is the largest centred part of the area with the preview's shape.
        val ratio = preview.width.toFloat() / preview.height
        val width = minOf(area.width().toFloat(), area.height() * ratio)
        val height = width / ratio
        val half = area.width() / 20
        val centreX = (area.exactCenterX() + (x - 0.5f) * width).toInt().coerceIn(area.left + half, area.right - half)
        val centreY = (area.exactCenterY() + (y - 0.5f) * height).toInt().coerceIn(area.top + half, area.bottom - half)
        return MeteringRectangle(
            Rect(centreX - half, centreY - half, centreX + half, centreY + half), MeteringRectangle.METERING_WEIGHT_MAX
        )
    }

    // Recording

    fun toggleRecording() {
        when (state) {
            RecordState.IDLE -> scope.launch {
                steps.withLock { begin() }
                sync() // brings the preview back if nothing worked
            }
            RecordState.RECORDING, RecordState.PAUSED -> stopRecording()
            RecordState.STARTING, RecordState.SAVING -> Unit
        }
    }

    private fun stopRecording(reason: String? = null) {
        scope.launch {
            steps.withLock { finish(reason) }
            sync()
        }
    }

    fun togglePause() {
        scope.launch {
            steps.withLock {
                val current = recording ?: return@withLock
                val resume = state == RecordState.PAUSED
                try {
                    withContext(background) {
                        if (resume) current.recorder.resume() else current.recorder.pause()
                    }
                    current.clock(running = resume)
                    state = if (resume) RecordState.RECORDING else RecordState.PAUSED
                } catch (e: Exception) {
                    fail(if (resume) "Couldn't resume" else "Couldn't pause", e)
                }
            }
        }
    }

    private fun safePlan(sound: Boolean): Plan? {
        val codec = VideoCodec.H264.takeIf { it in codecs } ?: codecs.firstOrNull() ?: return null
        val option = optionsFor(codec).safest() ?: return null
        return Plan(option, codec, defaultBitrate(option, codec, bitratesFor(codec)), sound)
    }

    /** Tries what was asked for, then 1080p30, then 1080p30 without sound. */
    private suspend fun begin() {
        val option = option
        if (busy) return
        if (stream == null || option == null) return show("The camera isn't ready")
        if (thermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL) return show("The phone is too hot to record")
        refreshStatus()
        val free = withContext(background) { videos.freeBytes() }
        if (free < RESERVED_BYTES * 3 / 2) return show("Not enough storage to record")

        state = RecordState.STARTING
        seconds = 0
        val asked = Plan(option, codec, bitrate, hasMic)
        val plans = listOfNotNull(asked, safePlan(asked.sound), safePlan(sound = false)).distinct()
        var firstError: Exception? = null
        for (plan in plans) {
            if (!active || !started || texture == null) break // left the app while starting
            try {
                log(LogLevel.INFO, "Record", "Starting $plan")
                val new = startPlan(plan, free)
                recording = new
                state = RecordState.RECORDING
                level = if (plan.sound) 0f else null
                ticker = scope.launch { tick(new) }
                if (plan != asked) fellBack(asked, plan, firstError)
                else if (!plan.sound) show("Recording without sound")
                return
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Record", "Couldn't start $plan: $e")
                firstError = firstError ?: e
            }
        }
        state = RecordState.IDLE
        // The session is broken or belongs to a dead recorder. sync() makes a new one.
        setup = null
        if (firstError != null) fail("Couldn't start recording", firstError)
    }

    private suspend fun startPlan(plan: Plan, free: Long): Recording {
        val caps = caps ?: throw IOException("No lens")
        val option = plan.option
        // High speed sessions need the same size for both streams.
        val preview = if (option.route == FpsRoute.HIGH_SPEED) Size(option.width, option.height)
            else previewSize(caps, option) ?: throw IOException("No preview size")
        val target = Setup(caps, texture ?: throw IOException("No viewfinder"), preview)
        val device = openDevice(caps) // a failed attempt can take the camera down
        setup = target

        val file = withContext(background) { videos.create() }
        var recorder: MediaRecorder? = null
        try {
            val ready = withContext(background) {
                newRecorder().also {
                    recorder = it
                    configure(it, plan, file, caps, free)
                }
            }
            openStream(device, target, preview, ready, Range(option.minFps, option.fps), option.route)
            return Recording(plan, ready, file)
        } catch (e: Exception) {
            withContext(background) {
                recorder?.let { runCatching { it.reset() }; it.release() }
                runCatching { file.descriptor.close() }
                videos.delete(file.uri)
            }
            throw e
        }
    }

    @Suppress("DEPRECATION") // the other constructor needs API 31
    private fun newRecorder() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()

    /** The order of these calls matters to MediaRecorder. */
    private fun configure(recorder: MediaRecorder, plan: Plan, file: VideoFile, caps: VideoCaps, free: Long) {
        val option = plan.option
        recorder.apply {
            if (plan.sound) setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(file.descriptor.fileDescriptor)
            setVideoEncoder(plan.codec.recorderId)
            setVideoSize(option.width, option.height)
            setVideoFrameRate(option.fps)
            setVideoEncodingBitRate(plan.bitrate)
            // Without this, MediaRecorder quietly shrinks anything above the phone's recording
            // profiles. At the same rate as the video it doesn't slow anything down.
            if (!option.standard) setCaptureRate(option.fps.toDouble())
            if (plan.sound) {
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(AUDIO_SAMPLE_RATE)
                setAudioEncodingBitRate(AUDIO_BITRATE)
                setAudioChannels(1)
            }
            setOrientationHint(
                orientationHint(
                    caps.sensorOrientation, deviceTurn, caps.lens.facing == CameraSelector.LENS_FACING_FRONT
                )
            )
            // Some phones refuse limits above 4 GB. The storage check while recording covers those.
            runCatching { setMaxFileSize(free - RESERVED_BYTES) }
                .onFailure { log(LogLevel.INFO, "Record", "No file size limit: $it") }
            setOnInfoListener { _, what, extra ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    recorderStopped(this, LogLevel.WARN, "Maximum file size reached, video saved")
                } else log(LogLevel.DEBUG, "Record", "Recorder info $what/$extra")
            }
            setOnErrorListener { _, what, extra ->
                log(LogLevel.ERROR, "Record", "Recorder error $what/$extra")
                recorderStopped(this, LogLevel.ERROR, "Recorder error, video saved")
            }
            prepare()
        }
    }

    private fun recorderStopped(recorder: MediaRecorder, level: LogLevel, reason: String) {
        context.mainExecutor.execute {
            if (recording?.recorder !== recorder) return@execute
            log(level, "Record", reason)
            stopRecording(reason)
        }
    }

    private suspend fun tick(current: Recording) {
        var ticks = 0
        while (true) {
            delay(100)
            seconds = current.elapsedMs / 1000
            if (current.plan.sound) {
                val peak = if (state == RecordState.RECORDING) {
                    runCatching { current.recorder.maxAmplitude }.getOrDefault(0)
                } else 0
                level = audioLevel(peak)
            }
            if (++ticks == 10) {
                lastResult?.let { log(LogLevel.INFO, "Processing", "Recording: ${describeVideoModes(it)}") }
            }
            if (ticks % 10 == 0) {
                freeBytes = withContext(background) { videos.freeBytes() }
                if (freeBytes < RESERVED_BYTES) return stopRecording("Storage is full, video saved")
            }
        }
    }

    /** Stops and stores the recording, if there is one. Call with [steps] held, then [sync]. */
    private suspend fun finish(reason: String?, cameraBroke: Boolean = false) {
        val ended = recording ?: return
        state = RecordState.SAVING
        ticker?.cancel()
        recording = null
        level = null
        val elapsed = ended.elapsedMs
        runCatching { stream?.session?.stopRepeating() }

        val uri = ended.file.uri
        var stopError: Throwable? = null
        val info = withContext(background) {
            stopError = runCatching { ended.recorder.stop() }.exceptionOrNull()
            runCatching { ended.recorder.release() }
            runCatching { ended.file.descriptor.close() }
            // Published before checking it, so it's safe even if the app is killed now.
            runCatching { videos.publish(uri) }.onFailure { log(LogLevel.ERROR, "Record", "Couldn't publish: $it") }
            runCatching { videos.inspect(uri) }.onFailure { log(LogLevel.ERROR, "Record", "Unreadable video: $it") }
                .getOrNull()
        }
        setup = null // the session still points at the old recorder
        if (stopError != null) log(LogLevel.WARN, "Record", "Stopping reported: $stopError")
        if (reason != null) show(reason)

        if (info != null) {
            verify(ended.plan, info, cameraBroke)
            onSaved()
        } else {
            withContext(background) { videos.delete(uri) } // it can't be played
            if (elapsed < 1000) {
                log(LogLevel.WARN, "Record", "Stopped after $elapsed ms, before there was anything to save")
                show("Too short to save")
            } else {
                fail("The video couldn't be saved", stopError)
                reject(ended.plan, "no playable video after $elapsed ms")
            }
        }
        state = RecordState.IDLE
        refreshStatus()
    }

    /** Compares the file with what was asked for. */
    private fun verify(plan: Plan, info: VideoInfo, cameraBroke: Boolean) {
        val option = plan.option
        val sizeFits = maxOf(info.width, info.height) == maxOf(option.width, option.height) &&
            minOf(info.width, info.height) == minOf(option.width, option.height)
        val slow = info.fps < option.fps * 0.9 && info.durationMs >= 2000
        val bitrateOff = info.bitrate !in (plan.bitrate * 0.6).toInt()..(plan.bitrate * 1.4).toInt()
        log(
            if (!sizeFits || slow || bitrateOff) LogLevel.WARN else LogLevel.INFO, "Verify",
            "Asked for $plan\nGot $info" +
                (if (bitrateOff) "\nBitrate is far off, which is normal for very still scenes" else "") +
                if (info.durationMs < 2000) "\nToo short to judge the frame rate" else ""
        )
        val problem = when {
            cameraBroke -> "the camera failed while recording"
            !sizeFits -> "saved ${info.width}x${info.height}"
            !info.mimeType.equals(plan.codec.mimeType, ignoreCase = true) -> "saved ${info.mimeType}"
            // An ordinary size can be slow just because the phone is hot or busy.
            slow && !option.standard -> "only %.1f fps".format(info.fps)
            else -> return
        }
        reject(plan, problem)
    }

    /** Hides a combination that failed and goes back to 1080p30. */
    private fun reject(plan: Plan, why: String) {
        val safe = safePlan(plan.sound)
        if (safe == null || plan.option == safe.option && plan.codec == safe.codec) {
            log(LogLevel.ERROR, "Fallback", "$plan failed: $why. It's the fallback itself, so it stays")
            return
        }
        failed = failed + failKey(plan.option, plan.codec)
        store.failed = failed
        log(LogLevel.WARN, "Fallback", "$plan failed: $why. Hiding it, back to ${safe.option.title}")
        useSettingsOf(safe)
        show("${plan.option.fullTitle} ${plan.codec.label} failed, back to ${safe.option.title}")
    }

    private fun fellBack(asked: Plan, plan: Plan, error: Exception?) {
        when {
            // The same thing works without sound, so the microphone was the problem.
            asked.sound && !plan.sound -> {
                log(LogLevel.WARN, "Fallback", "Recording $plan because sound failed: $error")
                useSettingsOf(plan)
                show("Microphone failed, recording without sound")
            }
            asked.option == plan.option && asked.codec == plan.codec -> {
                log(LogLevel.WARN, "Fallback", "${mbpsLabel(asked.bitrate)} failed, using ${mbpsLabel(plan.bitrate)}: $error")
                useSettingsOf(plan)
                show("That bitrate failed, using ${mbpsLabel(plan.bitrate)}")
            }
            else -> reject(asked, "$error")
        }
    }

    private fun useSettingsOf(plan: Plan) {
        val facing = lens?.facing ?: return
        settings = settings.copy(
            options = settings.options + (facing to plan.option.key), codec = plan.codec, bitrate = null
        )
        store.save(settings)
    }

    // Messages and logging

    private fun fail(text: String, error: Throwable? = null) {
        log(LogLevel.ERROR, "Video", if (error == null) text else "$text: $error")
        show(text)
    }

    private fun show(text: String) {
        message = UserMessage((message?.id ?: 0) + 1, text)
    }

    override fun dismissMessage() {
        message = null
    }

    private fun describeVideoModes(r: CaptureResult) = describeModes(r) +
        ", video stabilisation=${r.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)}" +
        ", optical=${r.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)}" +
        ", flash=${r.get(CaptureResult.FLASH_MODE)}" +
        ", FPS range=${r.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)}" +
        ", frame=${r.get(CaptureResult.SENSOR_FRAME_DURATION)?.let { it / 1000 }}us"

    private fun log(level: LogLevel, tag: String, text: String) =
        AppLog.write(level, tag, text, lens?.cameraId, describeSettings())

    private fun describeSettings() = listOf(
        "video=${option?.key}", "codec=${codec.label}", "bitrate=${mbpsLabel(bitrate)}", "mic=$hasMic",
        "stock=$stockProcessing", "stabilise=${settings.stabilise && canStabilise}", "torch=$torch",
        "zoom=%.2f".format(zoom), "ev=$evIndex", "lock=${activeLock ?: "none"}"
    ).joinToString(" ")
}
