package com.example.camerax86.video

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.media.MediaRecorder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.TextureView
import androidx.camera.core.CameraSelector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.camerax86.camera.AutoExposureControl
import com.example.camerax86.camera.CameraControls
import com.example.camerax86.camera.Focus
import com.example.camerax86.camera.FocusControl
import com.example.camerax86.camera.ManualExposure
import com.example.camerax86.camera.UserMessage
import com.example.camerax86.camera.WhiteBalanceControl
import com.example.camerax86.camera.exposureOf
import com.example.camerax86.camera.mbpsLabel
import com.example.camerax86.capabilities.LensCaps
import com.example.camerax86.capabilities.VideoCaps
import com.example.camerax86.capabilities.bitratesFor
import com.example.camerax86.capabilities.optionsFor
import com.example.camerax86.capabilities.readVideoCaps
import com.example.camerax86.location.Place
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import com.example.camerax86.logging.describeVideoModes
import com.example.camerax86.processing.Look
import com.example.camerax86.processing.LookProperty
import com.example.camerax86.processing.NoProfile
import com.example.camerax86.processing.ProcessingProfile
import com.example.camerax86.processing.expensiveEffects
import com.example.camerax86.processing.without
import com.example.camerax86.settings.VideoSettings
import com.example.camerax86.settings.VideoSettingsStore
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Recording stops with this much left, so the file can be finished and the phone keeps working. */
private const val RESERVED_BYTES = 200_000_000L

/**
 * Video mode: preview, controls and recording with Camera2, [GpuPath] and MediaRecorder. The public
 * state is Compose state. Main thread only; the slow calls are moved to [videoBackground].
 *
 * [sync] brings the camera in line with what is wanted right now, so everything that changes the
 * situation (surface, lens, size, app going away) just calls it.
 *
 * @param selectedProfile the one photo mode uses too, as Compose state
 * @param selectedLook what it does to the picture
 * @param place where the phone is, if videos should say so
 */
class VideoCamera(
    private val context: Context,
    private val selectedProfile: () -> ProcessingProfile,
    private val selectedLook: () -> Look,
    private val place: () -> Place?,
    private val onSaved: () -> Unit
) : CameraControls {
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
    /** Effects that are off because the phone couldn't keep up with them. */
    var reducedEffects by mutableStateOf(emptySet<LookProperty>())
        private set
    private var caps by mutableStateOf<VideoCaps?>(null)
    private var manualChoice by mutableStateOf<ManualExposure?>(null)
    private var hasMic by mutableStateOf(false)
    private var changingLens by mutableStateOf(false)
    private var recording by mutableStateOf<Recording?>(null)

    private val session: VideoSession = VideoSession(context, ::currentControls, ::onCameraLost, ::log)
    private val focus = VideoFocus(scope, session, exposureHeld = { manualExposure != null || autoExposure.locked }, ::log)
    override val autoExposure: AutoExposureControl = AutoExposureControl(
        scope, { lens }, { session.lastResult }, { session.applyControls() }, ::show, ::log
    )
    override val whiteBalance: WhiteBalanceControl = WhiteBalanceControl(
        scope, { lens }, { session.lastResult }, { session.applyControls() }, ::show, ::log
    )
    override val manualFocus: FocusControl = FocusControl(
        scope, { lens }, { session.lastResult }, { session.applyControls() }, ::show, ::log
    )
    private val planner = VideoPlanner(store, { caps }, ::bitrateFor)

    override var lens by mutableStateOf<LensCaps?>(null)
        private set
    override var zoom by mutableFloatStateOf(1f)
        private set
    override var message by mutableStateOf<UserMessage?>(null)
        private set
    override val activeLock: String? get() = focus.lock
    override val zoomRange get() = caps?.zoomRange ?: 1f..1f
    override val isoRange get() = lens?.isoRange.takeIf { canSetExposure }
    override val shutterRange: LongRange?
        get() = lens?.shutterRange?.takeIf { canSetExposure }?.let { shutterRangeAt(it, option?.fps ?: 30) }
    /** The shutter follows the size: 1/30 is fine at 30 FPS but too long at 120. */
    override val manualExposure: ManualExposure?
        get() = manualChoice?.let { it.copy(shutter = it.shutter.coerceIn(shutterRange ?: return null)) }
    /** Android only allows automatic exposure in high speed sessions. */
    private val canSetExposure get() = option?.route != FpsRoute.HIGH_SPEED

    // What actually applies on the current lens, whatever the saved settings ask for.

    val busy get() = state != RecordState.IDLE
    val canChangeLens
        get() = !busy || !changingLens && (state == RecordState.RECORDING || state == RecordState.PAUSED)
    val codecs get() = caps?.codecs.orEmpty()
    val codec get() = recording?.plan?.codec ?: settings.codec.takeIf { it in codecs } ?: codecs.firstOrNull() ?: VideoCodec.H264
    val options get() = caps.optionsFor(codec)
    /** While recording it stays what it was at the start, whichever lens is in use. */
    val option: VideoOption? get() = recording?.plan?.option ?: options.lastUsed(settings.sizes[lens?.facing].orEmpty())
    val bitrates get() = caps.bitratesFor(codec)
    val bitrate: Int get() = recording?.plan?.bitrate ?: option?.let { bitrateFor(it, codec) } ?: 0
    val stockProcessing get() = settings.stockProcessing || lens?.canTurnOffProcessing != true
    val profile get() = if (stockProcessing) NoProfile else selectedProfile()
    private val wantedLook get() = if (stockProcessing) Look() else selectedLook()
    /** The viewfinder always mirrors the front lens. This is about the saved video. */
    val canMirror get() = lens?.facing == CameraSelector.LENS_FACING_FRONT
    /** Null if the lens doesn't say what it can do. */
    val noiseReduction get() = settings.noiseReduction.closestIn(lens?.noiseReductions.orEmpty())
    /** Empty if this lens can't do any. */
    val stabilisations get() = caps?.stabilisations.orEmpty()
    val stabilisation get() = settings.stabilisation.takeIf { it in stabilisations } ?: Stabilisation.OFF
    val hasTorch get() = caps?.hasTorch == true
    val failedCount get() = planner.failedCount
    val megabytesPerMinute get() = megabytesPerMinute(bitrate + if (hasMic) AUDIO_BITRATE else 0)
    val minutesLeft get() = ((freeBytes - RESERVED_BYTES).coerceAtLeast(0) / 1e6 / megabytesPerMinute).toInt()

    private val capsCache = mutableMapOf<String, VideoCaps>()
    private var active = false
    private var started = false
    private var textureView: TextureView? = null
    private var texture: SurfaceTexture? = null
    private var deviceTurn = 0
    private var thermalStatus = PowerManager.THERMAL_STATUS_NONE
    private var gpu: GpuPath? = null
    private var ticker: Job? = null
    private var fpsWatcher: Job? = null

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

    fun start(owner: LifecycleOwner) {
        owner.lifecycle.addObserver(lifecycleObserver)
        owner.lifecycleScope.launch {
            // Another choice of effects deserves another try. Other sliders don't cost anything.
            snapshotFlow { wantedLook.expensiveEffects to wantedLook.lite }.collect { reducedEffects = emptySet() }
        }
        owner.lifecycleScope.launch {
            snapshotFlow { Triple(wantedLook, reducedEffects, option) }.collect { gpu?.let(::showLook) }
        }
    }

    private val lifecycleObserver = object : DefaultLifecycleObserver {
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
    }

    fun attachTo(view: TextureView) {
        textureView = view
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(new: SurfaceTexture, width: Int, height: Int) {
                texture = new
                requestSync()
            }

            /** TextureView resizes its buffers by itself, and the GPU follows. */
            override fun onSurfaceTextureSizeChanged(changed: SurfaceTexture, width: Int, height: Int) = Unit

            /** False: the GPU may still be drawing on it, so it is released after closing. */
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

    /** Turns video mode on, or changes the lens while it is on, also in the middle of a recording. */
    fun open(lens: LensCaps) {
        if (busy) return changeLensWhileRecording(lens)
        if (lens.facing != this.lens?.facing) resetControls()
        active = true
        focus.clear()
        this.lens = lens
        caps = null
        refreshStatus()
        scope.launch {
            try {
                val read = capsOf(lens)
                if (this@VideoCamera.lens !== lens) return@launch // swapped again meanwhile
                caps = read
                if (option == null) return@launch fail("This lens can't record video")
                sync()
            } catch (e: Exception) {
                fail("This lens can't record video", e)
            }
        }
    }

    /** Finds out ahead of time what these lenses can do, so that [open] is quicker. */
    suspend fun prepare(lenses: Collection<LensCaps>) = lenses.forEach { lens ->
        // If it fails, open() will say so.
        runCatching { capsOf(lens) }.onFailure { if (it is CancellationException) throw it }
    }

    private suspend fun capsOf(lens: LensCaps): VideoCaps {
        capsCache[lens.cameraId]?.let { return it }
        val read = withContext(videoBackground) { readVideoCaps(context, lens) }
        if (capsCache.put(lens.cameraId, read) == null) {
            read.reports.forEach { (tag, text) -> AppLog.write(LogLevel.INFO, tag, text, lens.cameraId) }
            log(LogLevel.INFO, "Video", planner.summary)
        }
        return read
    }

    /** What was set for one lens means nothing on another. */
    private fun resetControls() {
        zoom = 1f
        manualChoice = null
        torch = false
        autoExposure.reset()
        whiteBalance.reset()
        manualFocus.reset()
    }

    private fun changeLensWhileRecording(to: LensCaps) {
        val from = lens ?: return
        if (!canChangeLens || to.facing == from.facing) return
        changingLens = true
        scope.launch {
            try {
                steps.withLock { changeLens(from, to) }
            } finally {
                changingLens = false
            }
            sync()
        }
    }

    /** The recorder keeps going meanwhile, with sound and the last frame. Call with [steps] held. */
    private suspend fun changeLens(from: LensCaps, to: LensCaps) {
        val current = recording ?: return
        val start = SystemClock.elapsedRealtime()
        current.lensChanged = true
        try {
            continueOn(to, current)
            log(LogLevel.INFO, "Record", "Changed the lens in ${SystemClock.elapsedRealtime() - start} ms")
        } catch (e: Exception) {
            log(LogLevel.ERROR, "Record", "Couldn't change the lens: $e")
            try {
                continueOn(from, current)
                show("Couldn't switch the lens")
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Record", "Couldn't go back either: $e")
                finish("Camera stopped, video saved", cameraBroke = true)
            }
        }
    }

    private suspend fun continueOn(to: LensCaps, current: Recording) {
        val read = capsOf(to) // before closing the other camera, to keep the gap short
        val wanted = current.plan.option
        val (width, height) = sizeToContinue(
            read.previewSizes.map { it.width to it.height }, wanted.width, wanted.height
        )
        val listed = read.optionsFor(current.plan.codec).find { it.fps == wanted.fps && it.route == FpsRoute.LISTED }
        val setup = SessionSetup(
            read, texture ?: throw IOException("No viewfinder"), Size(width, height),
            listed?.let { Range(it.minFps, it.fps) } ?: read.previewFps, FpsRoute.LISTED
        )
        session.close()
        resetControls()
        focus.clear()
        lens = to
        caps = read
        val front = to.facing == CameraSelector.LENS_FACING_FRONT
        startCamera(
            setup, recordingMatrix(
                output = current.rotation,
                camera = orientationHint(read.sensorOrientation, current.deviceTurn, front),
                mirrored = front && settings.mirror
            )
        )
        current.watcher = session.watcher ?: throw IOException("The camera stopped")
    }

    /** Leaves video mode. Returns once the camera is closed, so photo mode can have it. */
    suspend fun close() {
        active = false
        torch = false
        focus.clear()
        // In our own scope: switching back quickly cancels the caller, but not the closing.
        scope.launch { sync() }.join()
    }

    private fun requestSync() {
        scope.launch { sync() }
    }

    private fun wanted(): SessionSetup? {
        if (!active || !started) return null
        val option = option ?: return null
        val setup = setupFor(option, planner.pathFor(option, codec)) ?: return null
        // Frame rates that need tricks are only for recording.
        return if (option.route == FpsRoute.LISTED) setup
            else setup.copy(fps = setup.caps.previewFps, route = FpsRoute.LISTED)
    }

    /** What recording this takes. Null while there is no lens or no viewfinder. */
    private fun setupFor(option: VideoOption, path: RecordPath): SessionSetup? = SessionSetup(
        caps ?: return null, texture ?: return null, planner.inputSize(option, path),
        Range(option.minFps, option.fps), option.route
    )

    private suspend fun sync() = steps.withLock {
        val want = wanted()
        // The options are frozen while recording, so only the surface or the app can go away.
        if (recording != null) {
            if (want != null && want.texture === session.setup?.texture) return@withLock
            finish("Recording interrupted, video saved")
        }
        if (want != null && want == session.setup) return@withLock
        if (want == null) return@withLock shutDown()
        if (want.caps.lens.cameraId != session.cameraId) session.close()
        try {
            startCamera(want)
            session.lastResult?.let { log(LogLevel.INFO, "Processing", "Video preview: ${describeVideoModes(it)}") }
        } catch (e: Exception) {
            session.close()
            fail("Camera unavailable", e)
        }
    }

    /** From the camera through the GPU to the viewfinder. */
    private suspend fun startCamera(want: SessionSetup, recordingMatrix: FloatArray? = null) {
        fpsWatcher?.cancel() // or it would take the pause for a phone that can't keep up
        // Side by side, since both take a while. If the camera fails, the next try still has the GPU.
        val newGpu = if (gpu == null) scope.async(Dispatchers.IO) { newGpu() } else null
        val opened = runCatching { session.open(want.caps) }
        val gpu = newGpu?.await()?.also { gpu = it } ?: gpu ?: throw IOException("No graphics")
        val device = opened.getOrThrow()
        val input = withContext(videoBackground) {
            gpu.showOn(want.texture)
            gpu.inputFor(want.input, recordingMatrix)
        }
        if (recording == null) reducedEffects = emptySet() // or the video would change back and forth
        showLook(gpu)
        autoExposure.renewLock()
        whiteBalance.renewLock()
        session.startStream(device, want, input)
        renewLock()
        fpsWatcher = session.watcher?.let { scope.launch { watchFps(gpu, it, want.fps?.upper ?: 30) } }
    }

    private fun showLook(gpu: GpuPath) {
        gpu.look = wantedLook.without(reducedEffects)
        option?.let { gpu.videoLength = maxOf(it.width, it.height) }
    }

    /** Gives up one expensive effect after another for as long as the phone can't keep up. */
    private suspend fun watchFps(gpu: GpuPath, camera: VideoSession.Watcher, fps: Int) {
        val guard = FpsGuard(fps)
        var reported = false
        while (true) {
            delay(2000)
            if (!guard.isTooSlow(gpu.drawn, camera.total)) continue
            val effect = (wantedLook.expensiveEffects - reducedEffects).firstOrNull()
            if (effect == null) {
                if (!reported) log(LogLevel.WARN, "Effects", "Below $fps fps, with no expensive effect to turn off")
                reported = true
                continue
            }
            reducedEffects += effect
            log(LogLevel.WARN, "Effects", "Below $fps fps, so ${effect.label} is off now")
            show("${effect.label} turned off to keep $fps fps")
        }
    }

    private fun newGpu(): GpuPath {
        lateinit var path: GpuPath
        path = GpuPath(wantedLook) { context.mainExecutor.execute { onGpuBroke(path) } }
        return path
    }

    private fun onGpuBroke(broken: GpuPath) {
        log(LogLevel.ERROR, "Video", "GPU error: ${broken.error}")
        val worked = broken.ageMs > WORKED_MS
        scope.launch {
            steps.withLock {
                if (gpu !== broken) return@launch
                finish(null)
                shutDown()
            }
            if (worked) sync() else show("Graphics error, try reopening the app")
        }
    }

    /** Closes everything, in the order it depends on each other. */
    private suspend fun shutDown() {
        fpsWatcher?.cancel()
        session.close()
        val old = gpu ?: return
        gpu = null
        withContext(videoBackground) { old.release() }
    }

    private fun onCameraLost(broken: Boolean, worked: Boolean) {
        scope.launch {
            // If it was reopened by now, the current recording belongs to the new one.
            steps.withLock { if (!session.isOpen) finish("Camera stopped, video saved", cameraBroke = broken) }
            if (broken && worked) sync() // but don't keep reopening a camera that fails at once
            else if (!session.isOpen) {
                show(if (broken) "Camera error, try reopening the app" else "Another app is using the camera")
            }
        }
    }

    // Settings

    fun update(new: VideoSettings) {
        if (new == settings) return
        if (busy) return show("Stop recording first")
        val checkModes = new.noiseReduction != settings.noiseReduction || new.stabilisation != settings.stabilisation
        settings = new
        store.save(new)
        scope.launch {
            sync()
            session.applyControls()
            if (checkModes) logModes()
        }
    }

    /** Whether the camera really does what was picked. */
    private suspend fun logModes() {
        delay(1000) // frames with the old modes are still on their way
        session.lastResult?.let {
            log(LogLevel.INFO, "Processing", "Asked for noise reduction=$noiseReduction, " +
                "stabilisation=$stabilisation. The camera reports ${describeVideoModes(it)}")
        }
    }

    fun selectOption(option: VideoOption) {
        val facing = lens?.facing ?: return
        focus.clear()
        update(settings.withSize(facing, option.key))
    }

    fun selectCodec(codec: VideoCodec) = update(settings.copy(codec = codec))

    fun selectBitrate(bitrate: Int) {
        val facing = lens?.facing ?: return
        update(settings.copy(bitrates = settings.bitrates + ((facing to codec) to bitrate)))
    }

    private fun bitrateFor(option: VideoOption, codec: VideoCodec): Int =
        rememberedBitrate(settings.bitrates[lens?.facing to codec], option, codec, caps.bitratesFor(codec))

    fun toggleTorch() {
        torch = !torch
        session.applyControls()
    }

    /** Forgets what failed, so every size starts with the simplest way again. */
    fun forgetFailures() {
        val forgotten = planner.forgetFailures()
        log(LogLevel.INFO, "Video", "Trying again: $forgotten")
    }

    /** Updates what can change behind the app's back: free storage and the microphone permission. */
    fun refreshStatus() {
        hasMic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        scope.launch { freeBytes = withContext(videoBackground) { videos.freeBytes() } }
    }

    // Zoom, exposure and focus

    private fun currentControls(): RequestControls = RequestControls(
        zoom, manualExposure, focus.point, focus.exposureLocked, torch, stabilisation, stockProcessing,
        noiseReduction, autoExposure, whiteBalance, manualFocus
    )

    override fun changeZoom(ratio: Float) {
        zoom = ratio.coerceIn(zoomRange)
        session.applyControls()
    }

    override fun meteredExposure() = session.lastResult?.let(::exposureOf)

    override fun changeManualExposure(exposure: ManualExposure) {
        val isos = isoRange ?: return
        val shutters = shutterRange ?: return
        manualChoice = ManualExposure(exposure.iso.coerceIn(isos), exposure.shutter.coerceIn(shutters))
        autoExposure.reset()
        session.applyControls()
    }

    override fun changeBrightness(steps: Int) {
        manualChoice = null
        autoExposure.changeBrightness(steps)
    }

    override fun lockExposure() {
        if (manualExposure == null) autoExposure.lock() // otherwise it doesn't move anyway
    }

    override fun resetExposure() {
        log(LogLevel.INFO, "Exposure", "Back to automatic")
        manualChoice = null
        autoExposure.reset()
        if (activeLock != null) unlock() else session.applyControls()
    }

    override fun resetFocus() {
        manualFocus.automatic()
        unlock()
    }

    override fun focusAt(x: Float, y: Float) = startFocus(x, y, lock = false)

    override fun lockAt(x: Float, y: Float) = startFocus(x, y, lock = true)

    private fun startFocus(x: Float, y: Float, lock: Boolean): Boolean {
        val view = textureView?.takeIf { it.width > 0 && it.height > 0 } ?: return false
        val lens = autoExposure.forTaps(manualFocus.forTaps(lens ?: return false))
        if (!session.isStreaming) return false
        val label = lens.lockLabel
        if (lock && label == null) {
            show(if (autoExposure.locked) "Exposure is locked" else "This lens can't lock focus or exposure")
            return false
        }
        if (!lens.canFocus && !lens.canMeterExposure) {
            show(
                when {
                    autoExposure.locked -> "Exposure is locked"
                    manualFocus.current == Focus.Auto -> "This lens has fixed focus"
                    else -> "Focus is held"
                }
            )
            return false
        }
        focus.start(lens, x / view.width to y / view.height, label.takeIf { lock })
        if (lock) log(LogLevel.INFO, "Focus", "$label at ${x.toInt()},${y.toInt()}")
        return true
    }

    private fun renewLock() {
        lens?.let { focus.renewLock(autoExposure.forTaps(manualFocus.forTaps(it))) }
    }

    override fun unlock() = focus.release(lens)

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
                    withContext(videoBackground) {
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

    /** Tries one plan after another until one starts. Those that fail are logged with the exact cause. */
    private suspend fun begin() {
        val option = option
        if (busy) return
        if (!session.isStreaming || option == null) return show("The camera isn't ready")
        if (thermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL) return show("The phone is too hot to record")
        refreshStatus()
        val free = withContext(videoBackground) { videos.freeBytes() }
        if (free < RESERVED_BYTES * 3 / 2) return show("Not enough storage to record")

        state = RecordState.STARTING
        seconds = 0
        val plans = planner.plansFor(option, codec, sound = hasMic)
        val asked = plans.first()
        val errors = mutableMapOf<RecordPlan, Exception>()
        for (plan in plans) {
            if (!active || !started || texture == null) break // left the app while starting
            try {
                log(LogLevel.INFO, "Record", "Starting $plan")
                val new = startPlan(plan, free)
                recording = new
                state = RecordState.RECORDING
                level = if (plan.sound) 0f else null
                ticker = scope.launch { tick(new) }
                if (errors.isNotEmpty()) fellBack(asked, plan, errors)
                else if (!plan.sound) show("Recording without sound")
                return
            } catch (e: Exception) {
                log(LogLevel.ERROR, "Record", "Couldn't start $plan: $e" + (e.cause?.let { "\nCaused by $it" } ?: ""))
                errors[plan] = e
            }
        }
        state = RecordState.IDLE
        if (errors.isNotEmpty()) fail("Couldn't start recording", errors.values.first())
    }

    private suspend fun startPlan(plan: RecordPlan, free: Long): Recording {
        val option = plan.option
        val target = setupFor(option, plan.path) ?: throw IOException("No lens or viewfinder")
        if (gpu?.error != null) shutDown() // broken by the attempt before
        if (target != session.setup) startCamera(target) // otherwise it already runs as it should
        val gpu = gpu ?: throw IOException("No GPU")
        val watcher = session.watcher ?: throw IOException("The camera stopped")

        val front = target.caps.lens.facing == CameraSelector.LENS_FACING_FRONT
        val turn = deviceTurn // it can change while this waits
        val rotation = orientationHint(target.caps.sensorOrientation, turn, front)

        val file = withContext(videoBackground) { videos.create() }
        var recorder: MediaRecorder? = null
        try {
            val ready = withContext(videoBackground) {
                newRecorder(context).also {
                    recorder = it
                    it.prepareFor(plan, file, rotation, free - RESERVED_BYTES, ::log) { level, reason ->
                        recorderStopped(it, level, reason)
                    }
                    gpu.connect(
                        it.surface, Size(option.width, option.height),
                        recordingMatrix(rotation, rotation, mirrored = front && settings.mirror), option.fps
                    )
                    watcher.restart()
                    it.start()
                    gpu.start()
                }
            }
            gpu.error?.let { throw it }
            if (!session.isStreaming) throw IOException("The camera stopped")
            return Recording(plan, ready, gpu, file, watcher, rotation, turn)
        } catch (e: Throwable) {
            withContext(videoBackground) {
                runCatching { gpu.stop() }
                recorder?.let { runCatching { it.reset() }; it.release() }
                runCatching { gpu.disconnect() }
                runCatching { file.descriptor.close() }
                videos.delete(file.uri)
            }
            throw e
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
        var minute = 0L
        var before = current.gpu.count
        while (true) {
            delay(100)
            seconds = current.elapsedMs / 1000
            if (seconds / 60 > minute) {
                minute = seconds / 60
                val now = current.gpu.count
                log(
                    LogLevel.INFO, "Record", "Minute $minute: %.2f fps, missed ${now.missed - before.missed} frames, "
                        .format(now.fpsSince(before)) + "thermal status $thermalStatus"
                )
                before = now
            }
            if (current.plan.sound) {
                val peak = if (state == RecordState.RECORDING) {
                    runCatching { current.recorder.maxAmplitude }.getOrDefault(0)
                } else 0
                level = audioLevel(peak)
            }
            if (++ticks == 10) {
                session.lastResult?.let { log(LogLevel.INFO, "Processing", "Recording: ${describeVideoModes(it)}") }
            }
            if (ticks % 10 == 0) {
                freeBytes = withContext(videoBackground) { videos.freeBytes() }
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
        val place = place()

        val uri = ended.file.uri
        var stopError: Throwable? = null
        var drawn = FrameCount()
        val info = withContext(videoBackground) {
            runCatching { ended.gpu.stop() }
            drawn = ended.gpu.count
            stopError = runCatching { ended.recorder.stop() }.exceptionOrNull()
            runCatching { ended.recorder.release() }
            runCatching { ended.gpu.disconnect() }
            val tags = if (stopError != null) null else runCatching { videos.addTags(ended.file, place) }
                .onSuccess { log(LogLevel.INFO, "Metadata", "Added the phone, app and date to the video" + if (place != null) ", and the location" else "") }
                .onFailure { log(LogLevel.WARN, "Metadata", "Video saved without the phone's name: $it") }
                .getOrNull()
            runCatching { ended.file.descriptor.close() }
            // Published before checking it, so it's safe even if the app is killed now.
            runCatching { videos.publish(uri) }.onFailure { log(LogLevel.ERROR, "Record", "Couldn't publish: $it") }
            runCatching { videos.inspect(uri) }
                .recoverCatching {
                    if (tags == null) throw it
                    // Unreadable videos get deleted, so first make sure that it isn't because of the tags.
                    log(LogLevel.WARN, "Metadata", "Unreadable with tags, removing them: $it")
                    videos.removeTags(uri, tags)
                    videos.inspect(uri)
                }
                .onFailure { log(LogLevel.ERROR, "Record", "Unreadable video: $it") }
                .getOrNull()
        }
        if (stopError != null) log(LogLevel.WARN, "Record", "Stopping reported: $stopError")
        if (reason != null) show(reason)

        if (info != null) {
            verify(ended, info, drawn, cameraBroke)
            onSaved()
        } else {
            withContext(videoBackground) { videos.delete(uri) } // it can't be played
            if (elapsed < 1000 && !cameraBroke && ended.gpu.error == null) {
                log(LogLevel.WARN, "Record", "Stopped after $elapsed ms, before there was anything to save")
                show("Too short to save")
            } else {
                fail("The video couldn't be saved", stopError)
                if (!ended.lensChanged) planFailed(ended.plan, "no playable video after $elapsed ms: ${ended.gpu.error ?: stopError}")
            }
        }
        state = RecordState.IDLE
        refreshStatus()
    }

    // After a recording: did it work, and if not, what now?

    private fun verify(ended: Recording, info: VideoInfo, drawn: FrameCount, cameraBroke: Boolean) {
        val plan = ended.plan
        val check = checkVideo(
            plan, info, ended.watcher.sensorFps, drawn, ended.gpu.error, cameraBroke,
            heavyLook = wantedLook.expensiveEffects.isNotEmpty()
        )
        log(if (check.suspicious) LogLevel.WARN else LogLevel.INFO, "Verify", check.report)
        if (ended.lensChanged) {
            if (check.problem != null) show("The video had a problem, see the logs")
        } else if (check.problem != null) planFailed(plan, check.problem) else if (check.conclusive) planWorked(plan)
    }

    private fun planWorked(plan: RecordPlan) {
        val failed = planner.rememberSuccess(plan)
        if (failed.isNotEmpty()) log(
            LogLevel.WARN, "Cause", "${plan.option.title} ${plan.codec.label} failed ${failed.joinToString { it.label }}, " +
                "but works ${plan.path.label}.\n${explainPaths(plan.option, plan.path)}"
        )
    }

    /** A recording came out wrong. The next one is made another way, or at another size if none is left. */
    private fun planFailed(plan: RecordPlan, why: String) {
        val title = plan.option.fullTitle
        if (planner.hasWorked(plan)) {
            log(LogLevel.ERROR, "Fallback", "$plan failed: $why. It worked before, so it stays")
            return show("$title had a problem this time")
        }
        planner.rememberFailure(plan)
        val left = planner.pathsLeft(plan)
        if (left.isEmpty()) return revertTo(planner.revertPlan(plan), plan, why)
        log(LogLevel.ERROR, "Fallback", "$plan failed: $why. Next time: ${left.first().label}")
        show("$title failed, record again to try another way")
    }

    /** Every way failed. The size stays on offer, but the last one that worked is selected. */
    private fun revertTo(target: RecordPlan?, plan: RecordPlan, why: String) {
        log(
            LogLevel.ERROR, "Cause", "${plan.option.title} ${plan.codec.label} failed: $why. " +
                "${explainPaths(plan.option, null)}\nBack to ${target?.option?.title}"
        )
        if (target == null) return show("${plan.option.fullTitle} failed")
        useSettingsOf(target)
        show("${plan.option.fullTitle} ${plan.codec.label} failed, back to ${target.option.title}")
    }

    /** Something started, but only after other plans didn't. */
    private fun fellBack(asked: RecordPlan, plan: RecordPlan, errors: Map<RecordPlan, Exception>) {
        val error = errors.values.first()
        when {
            // The same thing works without sound, so the microphone was the problem, not the size.
            asked.sound && !plan.sound -> {
                log(LogLevel.WARN, "Fallback", "Recording $plan because sound failed: $error")
                useSettingsOf(plan)
                show("Microphone failed, recording without sound")
            }
            asked.sameSizeAs(plan) && asked.bitrate != plan.bitrate -> {
                log(LogLevel.WARN, "Fallback", "${mbpsLabel(asked.bitrate)} failed, using ${mbpsLabel(plan.bitrate)}: $error")
                useSettingsOf(plan)
                show("That bitrate failed, using ${mbpsLabel(plan.bitrate)}")
            }
            else -> {
                errors.keys.filter { it.sameSizeAs(asked) && it.path != plan.path || !it.sameSizeAs(plan) }
                    .filterNot(planner::hasWorked)
                    .forEach(planner::rememberFailure)
                if (!asked.sameSizeAs(plan)) revertTo(plan, asked, "$error")
            }
        }
    }

    private fun useSettingsOf(plan: RecordPlan) {
        val facing = lens?.facing ?: return
        val kept = plan.bitrate == bitrateFor(plan.option, plan.codec)
        settings = settings.withSize(facing, plan.option.key).copy(
            codec = plan.codec,
            // It only started without the remembered bitrate, so forget that one.
            bitrates = if (kept) settings.bitrates else settings.bitrates - (facing to plan.codec)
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

    private fun log(level: LogLevel, tag: String, text: String) =
        AppLog.write(level, tag, text, lens?.cameraId, describeSettings())

    private fun describeSettings() = listOf(
        "video=${option?.key}", "codec=${codec.label}", "bitrate=${mbpsLabel(bitrate)}", "mic=$hasMic",
        "stock=$stockProcessing", "nr=$noiseReduction", "profile=${profile.id}", "lut=${wantedLook.lut?.name ?: "none"}",
        "reduced=${reducedEffects.joinToString("+") { it.key }.ifEmpty { "none" }}", "stabilisation=$stabilisation", "torch=$torch",
        "mirror=${settings.mirror && canMirror}",
        "zoom=%.2f".format(zoom), "exposure=${manualExposure ?: autoExposure}", "wb=${whiteBalance.current}", "focus=${manualFocus.current}", "lock=${activeLock ?: "none"}"
    ).joinToString(" ")
}
