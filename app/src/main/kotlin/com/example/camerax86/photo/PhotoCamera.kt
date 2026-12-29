package com.example.camerax86.photo

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.example.camerax86.camera.AutoExposureControl
import com.example.camerax86.camera.CameraControls
import com.example.camerax86.camera.Focus
import com.example.camerax86.camera.FocusControl
import com.example.camerax86.camera.ManualExposure
import com.example.camerax86.camera.RequestOptions
import com.example.camerax86.camera.UserMessage
import com.example.camerax86.camera.WhiteBalance
import com.example.camerax86.camera.WhiteBalanceControl
import com.example.camerax86.camera.exposureOf
import com.example.camerax86.capabilities.LensCaps
import com.example.camerax86.capabilities.readLensCaps
import com.example.camerax86.location.PlaceFinder
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import com.example.camerax86.logging.describeModes
import com.example.camerax86.processing.NoProfile
import com.example.camerax86.processing.profileWithId
import com.example.camerax86.scan.QrScanner
import com.example.camerax86.settings.CameraSettings
import com.example.camerax86.settings.CapturePriority
import com.example.camerax86.settings.FlashMode
import com.example.camerax86.settings.PhotoFormat
import com.example.camerax86.settings.SettingsStore
import com.google.common.util.concurrent.ListenableFuture
import com.example.camerax86.processing.CubeFile
import com.example.camerax86.processing.Lut
import com.example.camerax86.processing.LutInput
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.update
import com.example.camerax86.processing.CustomProfile
import com.example.camerax86.processing.ProcessingProfile
import com.example.camerax86.processing.ProcessingProfiles
import com.example.camerax86.processing.Look
import com.example.camerax86.processing.PreviewEffect
import java.util.Collections
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Preview, camera controls and photo saving. The public state is Compose state, so the UI just
 * reads it. Main thread only, except where noted.
 *
 * A setting that fails is reported, logged and rolled back to the last setup that delivered frames.
 */
@OptIn(ExperimentalCamera2Interop::class)
class PhotoCamera(private val context: Context, onlyNewPhotos: Boolean = false) : CameraControls {
    private val main = ContextCompat.getMainExecutor(context)
    private val store = SettingsStore(context)
    private val photos = PhotoStore(context)

    var settings by mutableStateOf(store.load())
        private set
    /** The looks that the user saved. */
    var presets by mutableStateOf(store.presets.load())
        private set
    /** The LUTs that the user imported. */
    var luts by mutableStateOf(store.luts.load())
        private set
    override var lens by mutableStateOf<LensCaps?>(null)
        private set
    var canSwapLens by mutableStateOf(false)
        private set
    override var zoom by mutableFloatStateOf(1f)
        private set
    override var zoomRange: ClosedFloatingPointRange<Float> by mutableStateOf(1f..1f)
        private set
    override var manualExposure by mutableStateOf<ManualExposure?>(null)
        private set
    override val isoRange get() = lens?.isoRange
    override val shutterRange get() = lens?.shutterRange
    override var activeLock by mutableStateOf<String?>(null)
        private set
    private val shots = ShotQueue()
    /** The camera is busy with a photo, or with finding out if it can do RAW. Don't set it up again. */
    val capturing get() = shots.capturing || testingRaw
    /** False if pressing the shutter would do nothing. */
    val acceptsPress get() = shots.acceptsPress && !testingRaw
    /** Photos are being taken, developed or stored. */
    val processing get() = shots.unsaved > 0
    override var message by mutableStateOf<UserMessage?>(null)
        private set

    override val autoExposure: AutoExposureControl = AutoExposureControl(
        MainScope(), { lens }, { lastFrame }, ::applyManualControls, ::show, ::log
    )
    override val whiteBalance: WhiteBalanceControl = WhiteBalanceControl(
        MainScope(), { lens }, { lastFrame }, ::applyManualControls, ::show, ::log
    )
    override val manualFocus: FocusControl = FocusControl(
        MainScope(), { lens }, { lastFrame }, ::applyManualControls, ::show, ::log
    )
    val gallery = Gallery(context, photos, main, onlyNewPhotos, ::show, ::fail, ::log)
    private val capture = PhotoCapture(context, photos, main, ::fail)
    val scanner = QrScanner(main, ::log)
    private val placeFinder = PlaceFinder(context, ::log)
    /** Null if it isn't known, or not wanted in the files. */
    val place get() = if (settings.saveLocation) placeFinder.current else null
    private val scope = MainScope()
    /** Replaces exposure and focus while several photos are taken for one. */
    private var step: Step? = null

    /** @param focus null leaves it to the camera */
    private class Step(val exposure: ManualExposure, val focus: Float?)

    private var owner: LifecycleOwner? = null
    private var provider: ProcessCameraProvider? = null
    private var previewView: PreviewView? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    /** By facing. Empty until CameraX is ready. */
    var allLenses by mutableStateOf<Map<Int, LensCaps>>(emptyMap())
        private set
    /** True while video mode has the camera. */
    private var released = false

    private val previewEffect = PreviewEffect { error -> main.execute { onPreviewEffectFailed(error) } }
    private var previewEffectWorks = true
    /** The camera has to be set up again, but not before the photo is taken. */
    private var rebindAfterPhoto = false

    private var bindId = 0
    private var workingSettings: CameraSettings? = null
    private var triedDefaults = false
    private var cameraState: LiveData<CameraState>? = null
    private var handledError: CameraState.StateError? = null
    private val stateObserver = Observer<CameraState>(::onCameraState)

    private var rawWorks by mutableStateOf<Set<Int>>(emptySet())
    private var testingRaw by mutableStateOf(false)

    private var deviceRotation = Surface.ROTATION_0
    private val rotationListener = object : OrientationEventListener(context) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
            deviceRotation = UseCase.snapToSurfaceRotation(orientation)
            imageCapture?.targetRotation = deviceRotation
        }
    }

    // Written on camera threads.
    @Volatile private var previewResult: CaptureResult? = null
    @Volatile private var lastFrame: CaptureResult? = null
    @Volatile private var shot: Shot? = null

    /** What to remember about a photo until it is stored. The settings can be different by then. */
    private class Shot(
        val format: PhotoFormat, val size: Size?, val priority: String, val cameraId: String?, val settings: String
    ) {
        val takenAt = System.currentTimeMillis()
        val pressedAt = SystemClock.elapsedRealtime()
        /** When the sensor started on it. */
        @Volatile var exposedAt: Long? = null
        @Volatile var result: CaptureResult? = null
        /** More than one if they are merged. */
        val exposures: MutableList<ManualExposure> = Collections.synchronizedList(mutableListOf())
    }

    // What actually applies on the current lens, whatever the saved settings ask for.

    val formats: List<PhotoFormat>
        get() = PhotoFormat.entries.filter { it != PhotoFormat.DNG || lens?.facing in rawWorks }
    val format get() = settings.format.takeIf { it in formats } ?: PhotoFormat.JPEG
    /** Merging needs photos with an exact exposure, and pixels to work on. */
    val shotModes: List<ShotMode>
        get() = if (isoRange != null && shutterRange != null && format != PhotoFormat.DNG) ShotMode.entries
            else listOf(ShotMode.NORMAL)
    val shotMode get() = settings.shotMode.takeIf { it in shotModes } ?: ShotMode.NORMAL
    /** Only one of the merged photos would have it, and it couldn't be exposed for. */
    val canFlash get() = lens?.hasFlash == true && shotMode == ShotMode.NORMAL
    val flash get() = settings.flash.takeIf { canFlash && it in lens?.flashModes.orEmpty() } ?: FlashMode.OFF
    /** Several photos in a row have to be quick, and their exposure is already known. */
    private val capturePriority
        get() = if (shotMode == ShotMode.NORMAL) settings.capturePriority else CapturePriority.FAST
    val stockProcessing get() = settings.stockProcessing || lens?.canTurnOffProcessing != true
    /** Null if the lens doesn't say what it can do. */
    val noiseReduction get() = settings.noiseReduction.closestIn(lens?.noiseReductions.orEmpty())
    /** None for DNG, so that the viewfinder doesn't promise a look that the file won't have. */
    val profile
        get() = if (usesOwnProcessing) selectedProfile else NoProfile
    private val usesOwnProcessing get() = !stockProcessing && format != PhotoFormat.DNG
    /** Like [selectedProfile], for both modes. */
    val selectedLut get() = luts.find { it.id == settings.lutId }
    /** The one picked for photo and video, each of which only uses it without stock processing. */
    val selectedProfile get() = profileWithId(settings.profileId, profiles)
    /** The built-in ones, then the user's own. */
    val profiles get() = ProcessingProfiles + presets
    /** What the profile does to the picture, with the sliders' values if it is the custom one. */
    private val look: Look? get() = if (usesOwnProcessing) selectedLook else null
    /** With the LUT, if there is one. */
    val selectedLook get() = (lookOf(selectedProfile) ?: Look()).withLut(selectedLut)
    private fun lookOf(profile: ProcessingProfile) =
        if (profile.id == CustomProfile.id) settings.look else profile.look
    /** Only the largest, which comes first. If it turns out not to work, the next one takes over. */
    val photoSizes get() = lens?.sizesFor(format).orEmpty().take(1)
    // Every size the lens reports, not offered for now:
    // val photoSizes get() = lens?.sizesFor(format).orEmpty()
    val photoSize: Size?
        get() = settings.sizes[lens?.facing]?.takeIf { it in photoSizes } ?: photoSizes.firstOrNull()
    /** RAW files can't be mirrored, so the toggle doesn't apply to them. */
    val canMirror get() = lens?.facing == CameraSelector.LENS_FACING_FRONT && format != PhotoFormat.DNG

    // Setup

    /** Everything slow happens in the background, while the screen is being built. */
    fun start(owner: LifecycleOwner) {
        this.owner = owner
        previewEffect.look = look ?: Look()
        previewEffect.prepare()
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                rotationListener.enable()
                if (settings.saveLocation) placeFinder.start()
                // The one on the lock screen takes the camera away from this one.
                val capture = imageCapture ?: return
                if (provider?.isBound(capture) == false) bind()
            }

            override fun onResume(owner: LifecycleOwner) = gallery.refresh()
            override fun onStop(owner: LifecycleOwner) {
                rotationListener.disable()
                placeFinder.stop()
                shots.forget()
            }
            override fun onDestroy(owner: LifecycleOwner) = previewEffect.release()
        })
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val ready = runCatching { future.get().let { it to readLenses(it) } }
            main.execute {
                ready.mapCatching { (provider, lenses) ->
                    this.provider = provider
                    useLenses(lenses)
                    bind()
                }.onFailure { fail("Camera unavailable", it) }
            }
        }, Executor { thread(name = "ReadLenses", block = it::run) })
    }

    fun attachTo(view: PreviewView) {
        // TextureView: a SurfaceView can draw outside its bounds when the preview is cropped.
        view.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        view.scaleType = PreviewView.ScaleType.FILL_CENTER
        previewView = view
        bind()
    }

    /** Asks before [release]. Shows why if the camera can't be given away right now. */
    fun canRelease(): Boolean {
        if (capturing) show("Still taking the last photo")
        return !capturing
    }

    /**
     * Gives the camera to video mode. CameraX keeps it open for another second, in case it is needed
     * again, but whoever opens it before that simply gets it.
     */
    fun release() {
        if (released) return
        released = true
        shots.forget()
        bindId++ // frames still on their way no longer count
        cameraState?.removeObserver(stateObserver)
        cameraState = null
        camera = null
        imageCapture = null
        activeLock = null
        scanner.clear()
        provider?.unbindAll()
        log(LogLevel.INFO, "Bind", "Camera released for video")
    }

    /** Takes the camera back, on the lens that video mode used last. */
    fun resume(facing: Int?) {
        if (!released) return
        released = false
        if (facing != null) settings = settings.copy(facing = facing)
        bind()
    }

    /** Takes a moment, so call it off the main thread. */
    private fun readLenses(provider: ProcessCameraProvider): Map<Int, LensCaps> {
        val selectors = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
        return selectors.filter { provider.hasCamera(it) }.mapNotNull { selector ->
            runCatching { readLensCaps(provider.getCameraInfo(selector)) }
                .onSuccess { AppLog.write(LogLevel.INFO, "Capabilities", it.report, it.cameraId) }
                .onFailure { AppLog.write(LogLevel.ERROR, "Capabilities", "Couldn't read a lens: $it") }
                .getOrNull()
        }.associateBy { it.facing }
    }

    private fun useLenses(lenses: Map<Int, LensCaps>) {
        allLenses = lenses
        canSwapLens = allLenses.size > 1
        rawWorks = allLenses.values
            .filter { it.claimsRaw && store.rawTestResult(rawKey(it)) == true }
            .map { it.facing }.toSet()
    }

    private fun bind() {
        if (released) return
        val provider = provider ?: return
        val view = previewView ?: return
        val owner = owner ?: return
        val lens = allLenses[settings.facing] ?: allLenses.values.firstOrNull()
            ?: return fail("No camera found")

        if (lens.facing != this.lens?.facing) {
            zoom = 1f
            manualExposure = null
            autoExposure.reset()
            whiteBalance.reset()
            manualFocus.reset()
        }
        autoExposure.renewLock()
        whiteBalance.renewLock()
        this.lens = lens
        activeLock = null
        previewResult = null
        lastFrame = null
        val id = ++bindId
        val format = if (testingRaw) PhotoFormat.DNG else format
        val size = if (testingRaw) lens.rawSizes.first() else photoSize

        try {
            val preview = Preview.Builder()
                .setResolutionSelector(previewResolution(lens, context.resources.displayMetrics))
                .also { if (!stockProcessing) turnOffProcessing(it, lens) }
                .also { setNoiseReduction(it, noiseReduction) }
                .also { Camera2Interop.Extender(it).setSessionCaptureCallback(previewWatcher(id)) }
                .build()
            val capture = ImageCapture.Builder()
                .setCaptureMode(capturePriority.cameraX)
                .setResolutionSelector(exactResolution(size))
                .setFlashMode(flash.cameraX)
                .setTargetRotation(deviceRotation)
                .apply {
                    if (format == PhotoFormat.DNG) setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW)
                    // PNGs are made from the camera's JPEG, so ask for the best one it can give. Merging
                    // evens out the losses, and several of the best ones would take too much memory.
                    if (format == PhotoFormat.PNG && shotMode == ShotMode.NORMAL) setJpegQuality(100)
                }
                .also { if (!stockProcessing) turnOffProcessing(it, lens) }
                .also { setNoiseReduction(it, noiseReduction) }
                .also { Camera2Interop.Extender(it).setSessionCaptureCallback(stillWatcher) }
                .build()

            provider.unbindAll()
            // No ViewPort: it would make CameraX crop and re-encode the photo. The preview crops
            // itself to the photo's shape instead, see previewResolution().
            val selector = CameraSelector.Builder().requireLensFacing(lens.facing).build()
            val useCases = UseCaseGroup.Builder().addUseCase(preview).addUseCase(capture)
            // For every profile, also None, so that switching between them doesn't set up the camera again.
            val live = !stockProcessing && !testingRaw && previewEffectWorks
            if (live) useCases.addEffect(previewEffect)
            scanner.clear()
            val scanning = settings.scanCodes && !testingRaw
            if (scanning) useCases.addUseCase(scanner.useCase(lens.sensorRatio))
            previewEffect.look = look ?: Look()
            preview.surfaceProvider = view.surfaceProvider // later, CameraX would set everything up twice
            val camera = provider.bindToLifecycle(owner, selector, useCases.build())
            this.camera = camera
            imageCapture = capture

            val actual = capture.resolutionInfo?.resolution
            if (actual != null) previewEffect.photoLength = maxOf(actual.width, actual.height)
            if (!testingRaw && size != null && actual != null && actual != size) {
                if (scanning) { // more likely to be the reason
                    log(LogLevel.WARN, "Bind", "Asked for $size but got $actual, trying without scanning")
                    show("This lens can't scan codes")
                    settings = settings.copy(scanCodes = false)
                    return bind()
                }
                return dropSize(size, actual)
            }
            log(LogLevel.INFO, "Bind", "Camera set up, photo $actual, " +
                "preview ${preview.resolutionInfo?.resolution}" + (if (live) " with live profile" else "") +
                if (scanning) ", scanning for codes" else "")
            restoreControls(camera)
            watchState(camera, owner)
        } catch (e: Exception) {
            recover("That setting didn't work", e)
        }
    }

    /** Rebinding resets zoom and exposure, so put them back. */
    private fun restoreControls(camera: Camera) {
        camera.cameraInfo.zoomState.value?.let { zoomRange = it.minZoomRatio..it.maxZoomRatio }
        if (zoom != 1f) changeZoom(zoom)
        if (manualExposure != null || !autoExposure.isAutomatic || whiteBalance.current != WhiteBalance.Auto ||
            manualFocus.current != Focus.Auto
        ) {
            applyManualControls()
        }
    }

    // Failure handling

    private fun watchState(camera: Camera, owner: LifecycleOwner) {
        cameraState?.removeObserver(stateObserver)
        cameraState = camera.cameraInfo.cameraState.also { it.observe(owner, stateObserver) }
    }

    private fun onCameraState(state: CameraState) {
        val error = state.error
        if (error == null) {
            if (state.type == CameraState.Type.OPEN) handledError = null
            return
        }
        if (error == handledError) return // still the one from before the rebind
        handledError = error
        when (error.code) {
            CameraState.ERROR_STREAM_CONFIG -> recover("That setting didn't work", error.cause)
            CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE ->
                fail("Another app is using the camera", error.cause)
            CameraState.ERROR_CAMERA_DISABLED -> fail("The camera is disabled on this phone", error.cause)
            CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED ->
                fail("Turn off Do Not Disturb to use the camera", error.cause)
            CameraState.ERROR_OTHER_RECOVERABLE_ERROR ->
                log(LogLevel.WARN, "Camera", "Recoverable error: ${error.cause}")
            else -> fail("Camera error, try reopening the app", error.cause)
        }
    }

    /** The first frame proves the setup works, so this is the one to go back to and remember. */
    private fun onFirstFrame() {
        if (testingRaw) return captureRawTest()
        workingSettings = settings
        triedDefaults = false
        handledError = null
        store.save(settings)
        previewResult?.let { log(LogLevel.INFO, "Processing", "Preview: ${describeModes(it)}") }
        testRawIfNeeded()
    }

    private fun recover(text: String, error: Throwable?) {
        if (testingRaw) return finishRawTest(false, "$error")
        fail(text, error)
        val working = workingSettings
        settings = when {
            working != null && settings.needsRebind(working) -> settings.withCameraSetupOf(working)
            !triedDefaults -> {
                triedDefaults = true
                settings.withCameraSetupOf(CameraSettings(facing = settings.facing))
            }
            else -> return fail("Camera unavailable")
        }
        log(LogLevel.WARN, "Bind", "Going back to a setup that should work")
        bind()
    }

    /** A viewfinder without the profile is better than a frozen one. */
    private fun onPreviewEffectFailed(error: Throwable) {
        if (!previewEffectWorks) return
        previewEffectWorks = false
        fail("Can't show the profile live", error)
        if (capturing) rebindAfterPhoto = true else bind()
    }

    private fun onCaptured() {
        shots.captured()
        if (!rebindAfterPhoto) {
            if (shots.next()) takePhoto()
            return
        }
        shots.forget()
        rebindAfterPhoto = false
        bind()
    }

    /** CameraX can refuse a size the phone reports. Stop offering it and go back. */
    private fun dropSize(size: Size, actual: Size) {
        fail("$size isn't available")
        log(LogLevel.WARN, "Bind", "Asked for $size but got $actual, hiding $size")
        val lens = lens ?: return
        allLenses = allLenses + (lens.facing to lens.copy(
            photoSizes = lens.photoSizes - size,
            rawSizes = lens.rawSizes - size
        ))
        val previous = workingSettings?.sizes?.get(lens.facing)?.takeIf { it != size }
        settings = settings.withSize(lens.facing, previous)
        bind()
    }

    private fun fail(text: String, error: Throwable? = null) {
        log(LogLevel.ERROR, "Camera", if (error == null) text else "$text: $error")
        show(text)
    }

    private fun show(text: String) {
        message = UserMessage((message?.id ?: 0) + 1, text)
    }

    override fun dismissMessage() {
        message = null
    }

    // Settings

    fun update(new: CameraSettings) {
        if (new == settings) return
        if (!new.needsRebind(settings)) {
            val saveLocation = new.saveLocation
            if (saveLocation != settings.saveLocation) if (saveLocation) placeFinder.start() else placeFinder.stop()
            settings = new
            imageCapture?.flashMode = flash.cameraX
            previewEffect.look = look ?: Look()
            // While a camera change is unproven, onFirstFrame() saves instead. Video mode has none.
            if (released || workingSettings?.needsRebind(new) == false) store.save(new)
            return
        }
        // Rebinding now would abort the photo that is being taken.
        if (capturing) return show("Still taking the last photo")
        settings = new
        bind()
    }

    /** True if Android allows it. Otherwise it has to be asked, and then [changeSaveLocation] called. */
    val locationAllowed get() = placeFinder.isAllowed

    fun changeSaveLocation(on: Boolean) {
        if (on && !placeFinder.isAllowed) return show("Location isn't allowed for this app")
        update(settings.copy(saveLocation = on))
        if (on && !placeFinder.isTurnedOn) show("Location is turned off on this phone")
    }

    /** Saves the custom look under a name and selects it. */
    fun savePreset(name: String) {
        val preset = store.presets.add(name, settings.look)
        presets = store.presets.load()
        update(settings.copy(profileId = preset.id))
        log(LogLevel.INFO, "Presets", "Saved ${preset.label}: ${preset.look}")
    }

    /** True if the custom look would be lost by putting another one in its place. */
    val customLookUnsaved get() = !settings.look.isNeutral && profiles.none { it.look == settings.look }

    /** Puts the preset's values on the custom sliders and selects those. The preset stays as it is. */
    fun copyToCustom(id: String) {
        val look = presets.find { it.id == id }?.look ?: return
        update(settings.copy(profileId = CustomProfile.id, look = look))
    }

    /** Adds the faster version of a preset and selects it. */
    fun addLitePreset(name: String, of: ProcessingProfile) {
        val preset = store.presets.add(name, (of.look ?: return).lite())
        presets = store.presets.load()
        update(settings.copy(profileId = preset.id))
        log(LogLevel.INFO, "Presets", "Saved ${preset.label}: ${preset.look}")
    }

    fun renamePreset(id: String, name: String) {
        store.presets.rename(id, name)
        presets = store.presets.load()
    }

    fun deletePreset(id: String) {
        if (settings.profileId == id) update(settings.copy(profileId = NoProfile.id))
        store.presets.delete(id)
        presets = store.presets.load()
        log(LogLevel.INFO, "Presets", "Deleted $id")
    }

    /** Reads a .cube file, stores what it does and selects it. */
    fun importLut(uri: Uri) = thread(name = "LutImport") {
        val result = runCatching {
            val name = photos.nameOf(uri).removeSuffix(".cube").removeSuffix(".CUBE").take(60).ifBlank { "LUT" }
            val file = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use(CubeFile::read)
                ?: throw IOException("Couldn't open $uri")
            val input = file.input(name)
            store.luts.add(name, file.toTable(input)) to input
        }
        main.execute {
            result.onSuccess { (lut, input) ->
                luts = store.luts.load()
                update(settings.copy(lutId = lut.id))
                log(LogLevel.INFO, "LUT", "Imported $lut, made for $input")
                show(
                    if (input == LutInput.OTHER_LOG) "Made for log footage, so the colours may look wrong"
                    else "Imported $lut"
                )
            }.onFailure {
                val reason = (it as? IllegalArgumentException)?.message ?: "Couldn't import that file"
                fail(reason, it)
            }
        }
    }

    fun deleteLut(lut: Lut) {
        if (settings.lutId == lut.id) update(settings.copy(lutId = null))
        store.luts.delete(lut.id)
        luts = store.luts.load()
        log(LogLevel.INFO, "LUT", "Deleted $lut")
    }

    fun selectSize(size: Size) {
        lens?.let { update(settings.withSize(it.facing, size)) }
    }

    fun swapLens() {
        val other = allLenses.keys.find { it != lens?.facing } ?: return
        update(settings.copy(facing = other))
    }

    private fun CameraSettings.withSize(facing: Int, size: Size?) =
        copy(sizes = if (size == null) sizes - facing else sizes + (facing to size))

    // Zoom, exposure and focus

    override fun changeZoom(ratio: Float) {
        val camera = camera ?: return
        zoom = ratio.coerceIn(zoomRange)
        camera.cameraControl.setZoomRatio(zoom).onFailure {
            fail("Zoom didn't work", it)
            camera.cameraInfo.zoomState.value?.let { state -> zoom = state.zoomRatio }
        }
    }

    override fun meteredExposure() = lastFrame?.let(::exposureOf)

    override fun changeManualExposure(exposure: ManualExposure) {
        val isos = isoRange ?: return
        val shutters = shutterRange ?: return
        if (camera == null) return
        manualExposure = ManualExposure(exposure.iso.coerceIn(isos), exposure.shutter.coerceIn(shutters))
        autoExposure.reset()
        applyManualControls()
    }

    override fun changeBrightness(steps: Int) {
        manualExposure = null
        autoExposure.changeBrightness(steps)
    }

    override fun lockExposure() {
        if (manualExposure == null) autoExposure.lock() // otherwise it doesn't move anyway
    }

    override fun resetExposure() {
        log(LogLevel.INFO, "Exposure", "Back to automatic")
        manualExposure = null
        autoExposure.reset()
        applyManualControls()
        if (activeLock != null) unlock()
    }

    override fun resetFocus() {
        manualFocus.automatic()
        unlock()
    }

    /** Exposure, white balance and focus, for the preview and the photo, on top of what CameraX sets. */
    private fun applyManualControls() {
        // Replaces everything that was set before.
        Camera2CameraControl.from(camera?.cameraControl ?: return).setCaptureRequestOptions(manualControls()).onFailure {
            fail("Exposure, focus or white balance didn't change", it)
            manualExposure = null
            autoExposure.reset()
            whiteBalance.reset()
            manualFocus.reset()
        }
    }

    private fun manualControls(): CaptureRequestOptions {
        val step = step
        val exposure = step?.exposure ?: manualExposure
        val options = CaptureRequestOptions.Builder()
        if (exposure != null) options
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, exposure.iso)
            .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure.shutter)
            .setCaptureRequestOption(
                CaptureRequest.SENSOR_FRAME_DURATION, maxOf(exposure.shutter, 1_000_000_000L / 30)
            )
        val request = object : RequestOptions {
            override fun <T : Any> set(key: CaptureRequest.Key<T>, value: T) {
                options.setCaptureRequestOption(key, value)
            }
        }
        // Automatic is what CameraX does by itself.
        if (exposure == null && !autoExposure.isAutomatic) autoExposure.addTo(request)
        if (whiteBalance.current != WhiteBalance.Auto) whiteBalance.addTo(request)
        manualFocus.addTo(request)
        // Photos that are merged have to be the same in everything else.
        if (step != null) {
            if (whiteBalance.current == WhiteBalance.Auto && lens?.canLockWhiteBalance == true) {
                request.set(CaptureRequest.CONTROL_AWB_LOCK, true)
            }
            if (manualFocus.current == Focus.Auto && step.focus != null) {
                request.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                request.set(CaptureRequest.LENS_FOCUS_DISTANCE, step.focus)
            }
        }
        return options.build()
    }

    override fun focusAt(x: Float, y: Float) = startFocus(x, y, lock = false)

    override fun lockAt(x: Float, y: Float) = startFocus(x, y, lock = true)

    private fun startFocus(x: Float, y: Float, lock: Boolean): Boolean {
        val camera = camera ?: return false
        val lens = autoExposure.forTaps(manualFocus.forTaps(lens ?: return false))
        val view = previewView ?: return false
        val label = lens.lockLabel
        if (lock && label == null) {
            show(if (autoExposure.locked) "Exposure is locked" else "This lens can't lock focus or exposure")
            return false
        }
        val targets = (if (lens.canFocus) FocusMeteringAction.FLAG_AF else 0) or
            (if (lens.canMeterExposure) FocusMeteringAction.FLAG_AE else 0)
        if (targets == 0) {
            show(
                when {
                    autoExposure.locked -> "Exposure is locked"
                    manualFocus.current == Focus.Auto -> "This lens has fixed focus"
                    else -> "Focus is held"
                }
            )
            return false
        }
        val action = FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(x, y), targets)
            .apply {
                if (lock) {
                    disableAutoCancel()
                    if (lens.canLockExposure) setLockingMode(FocusMeteringAction.FLAG_AE)
                }
            }
            .build()
        val id = bindId
        activeLock = if (lock) label else null
        val future = camera.cameraControl.startFocusAndMetering(action)
        future.onFailure {
            fail(if (lock) "Couldn't lock" else "Couldn't focus there", it)
            if (id == bindId) unlock()
        }
        if (lock) log(LogLevel.INFO, "Focus", "$label at ${x.toInt()},${y.toInt()}")
        return true
    }

    override fun unlock() {
        if (activeLock != null) log(LogLevel.INFO, "Focus", "$activeLock released")
        activeLock = null
        camera?.cameraControl?.cancelFocusAndMetering()
            ?.onFailure { log(LogLevel.WARN, "Focus", "Couldn't reset focus: $it") }
    }

    /** Ignores requests that were only replaced by a newer one, which is normal while sliding. */
    private fun ListenableFuture<*>.onFailure(block: (Throwable) -> Unit) = addListener({
        try {
            get()
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            if (cause !is CameraControl.OperationCanceledException) block(cause)
        } catch (_: CancellationException) {
        }
    }, main)

    // Capture

    /** If the camera is still busy with the last one, this follows as soon as it is free. */
    fun takePhoto() {
        if (testingRaw) return
        shots.limit = if (shotMode == ShotMode.NORMAL) 3 else 2 // each of these is several photos
        if (!shots.press()) return
        val chosen = ProcessingProfile(profile.id, profile.label, look)
        val useCase = imageCapture ?: return show("The camera isn't ready")
        val new = Shot(format, photoSize, capturePriority.label, lens?.cameraId, describeSettings())
        val mirror = settings.mirrorSelfie && canMirror
        val onDone = { result: Result<SavedPhoto> ->
            shots.done()
            result.fold({ onPhotoSaved(new, it) }, { onPhotoFailed(new, it) })
        }
        shot = new
        shots.start()
        val mode = shotMode
        if (mode.merge == null) {
            return capture.take(useCase, format, mirror, chosen, new.takenAt, place, ::onCaptured, onDone)
        }
        val format = format
        val place = place
        scope.launch {
            val jpegs = mutableListOf<CameraJpeg>()
            val error = runCatching { takeSeveral(useCase, mode, jpegs) }.exceptionOrNull()
            val seconds = (SystemClock.elapsedRealtime() - new.pressedAt) / 1000f
            if (error == null) log(LogLevel.INFO, "Merge", "Took ${jpegs.size} photos in %.1f s".format(seconds))
            else log(LogLevel.WARN, "Merge", "Stopped after ${jpegs.size} photos and %.1f s: $error".format(seconds))
            onCaptured()
            if (jpegs.isEmpty()) return@launch onDone(Result.failure(error ?: IOException("No photo")))
            capture.mergeAndDevelop(jpegs, mode.merge, format, mirror, chosen, new.takenAt, place, onDone)
        }
    }

    /** Adds them to [jpegs] one by one, so that a problem doesn't take away those that worked. */
    private suspend fun takeSeveral(useCase: ImageCapture, mode: ShotMode, jpegs: MutableList<CameraJpeg>) {
        val isos = isoRange ?: throw IOException("This lens has no manual exposure")
        val shutters = shutterRange ?: throw IOException("This lens has no manual exposure")
        if (manualExposure == null) awaitAutoExposure()
        val metered = manualExposure ?: meteredExposure() ?: throw IOException("The camera didn't say how it exposes")
        val exposures = mode.exposures(metered, isos, shutters)
        log(LogLevel.INFO, "Merge", "${mode.label}: metered $metered, taking ${exposures.joinToString()}")
        show("Hold still")
        val focus = manualFocus.metered()
        try {
            for (exposure in exposures) {
                if (step?.exposure != exposure) expose(Step(exposure, focus))
                // CameraX gives up by itself if the camera closes, but a stuck camera would block the shutter for good.
                jpegs += withTimeout(10_000) { useCase.takeJpeg() }
            }
        } finally {
            // A lock would otherwise hold on to the last exposure instead of the one it was meant for.
            if (autoExposure.locked || activeLock != null) runCatching { expose(Step(metered, focus)) }
            step = null
            applyManualControls()
            dismissMessage()
        }
    }

    /** After several photos it takes a moment until the camera has found its own exposure again. */
    private suspend fun awaitAutoExposure() = withTimeoutOrNull(1500) {
        while (true) {
            val frame = lastFrame
            if (frame != null && frame.get(CaptureResult.CONTROL_AE_MODE) != CameraMetadata.CONTROL_AE_MODE_OFF &&
                frame.get(CaptureResult.CONTROL_AE_STATE) != CameraMetadata.CONTROL_AE_STATE_SEARCHING
            ) break
            delay(30)
        }
    }

    /** Returns once the camera uses it, so that the next photo has it. */
    private suspend fun expose(new: Step) {
        step = new
        val control = Camera2CameraControl.from(camera?.cameraControl ?: throw IOException("The camera is gone"))
        withTimeout(3000) {
            suspendCancellableCoroutine { waiting ->
                val done = control.setCaptureRequestOptions(manualControls())
                done.addListener({
                    val error = runCatching { done.get() }.exceptionOrNull().let { (it as? ExecutionException)?.cause ?: it }
                    // Replaced by a newer request, for example from a slider, which includes this step.
                    if (error == null || error is CameraControl.OperationCanceledException) waiting.resume(Unit)
                    else waiting.resumeWithException(error)
                }, main)
            }
        }
    }

    private fun onPhotoSaved(shot: Shot, photo: SavedPhoto) {
        fun log(level: LogLevel, tag: String, text: String) =
            AppLog.write(level, tag, text, shot.cameraId, shot.settings)

        log(LogLevel.INFO, "Capture", "${shot.priority}: " +
            "shutter lag ${shot.exposedAt?.let { "${it - shot.pressedAt} ms" } ?: "not reported"}, " +
            "saved after ${SystemClock.elapsedRealtime() - shot.pressedAt} ms, ${shots.unsaved} more on their way")
        val still = shot.result
        if (shot.exposures.size > 1) log(LogLevel.INFO, "Merge", "The camera used ${shot.exposures.toList().joinToString()}")
        when {
            still != null -> log(LogLevel.INFO, "Processing", "Photo: ${describeModes(still)}")
            else -> log(LogLevel.WARN, "Processing", "No result for the photo itself. " +
                "Preview: ${previewResult?.let(::describeModes)}")
        }
        // DNGs are left out because the decoder reports their embedded preview.
        val expected = shot.size.takeIf { photo.mimeType != PhotoFormat.DNG.mimeType }
        photoThread.execute {
            val actual = runCatching { photos.sizeOf(photo.uri) }.getOrNull()
            val metadata = runCatching { photos.metadataOf(photo.uri) }.getOrElse { "unreadable: $it" }
            val matches = expected == null || actual == null ||
                maxOf(actual.width, actual.height) == maxOf(expected.width, expected.height) &&
                minOf(actual.width, actual.height) == minOf(expected.width, expected.height)
            log(
                if (matches) LogLevel.INFO else LogLevel.WARN, "Capture",
                "Saved ${photo.mimeType} $actual" + if (matches) "" else ", expected $expected"
            )
            log(LogLevel.INFO, "Metadata", metadata)
        }
        gallery.refresh()
    }

    private fun onPhotoFailed(shot: Shot, error: Throwable) {
        fail("Photo failed", error)
        // JPEG always has to work, so don't get stuck on a format that doesn't.
        val aborted = (error as? ImageCaptureException)?.imageCaptureError == ImageCapture.ERROR_CAMERA_CLOSED
        if (shot.format == PhotoFormat.DNG && format == PhotoFormat.DNG && !aborted) {
            update(settings.copy(format = PhotoFormat.JPEG))
            show("DNG failed, switched to JPEG")
        }
    }

    // Capture results

    private fun previewWatcher(id: Int) = object : CameraCaptureSession.CaptureCallback() {
        private var first = true

        override fun onCaptureCompleted(
            session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
        ) {
            lastFrame = result
            if (!first) return
            first = false
            previewResult = result
            main.execute { if (id == bindId) onFirstFrame() }
        }
    }

    private val stillWatcher = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureStarted(
            session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long
        ) {
            val intent = request.get(CaptureRequest.CONTROL_CAPTURE_INTENT)
            val shot = shot ?: return
            if (intent == CameraMetadata.CONTROL_CAPTURE_INTENT_STILL_CAPTURE && shot.exposedAt == null) {
                shot.exposedAt = SystemClock.elapsedRealtime()
            }
        }

        override fun onCaptureCompleted(
            session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
        ) {
            val intent = result.get(CaptureResult.CONTROL_CAPTURE_INTENT)
                ?: request.get(CaptureRequest.CONTROL_CAPTURE_INTENT)
            if (intent != CameraMetadata.CONTROL_CAPTURE_INTENT_STILL_CAPTURE) return
            shot?.result = result
            exposureOf(result)?.let { shot?.exposures?.add(it) }
        }
    }

    // RAW test: take one DNG into the cache. Runs once per camera and firmware.

    private fun rawKey(lens: LensCaps) = "${lens.cameraId}_${Build.FINGERPRINT}"

    private fun testRawIfNeeded() {
        val lens = lens ?: return
        if (!lens.claimsRaw || capturing || store.rawTestResult(rawKey(lens)) != null) return
        log(LogLevel.INFO, "RAW", "Testing RAW capture")
        testingRaw = true
        bind()
    }

    private fun captureRawTest() {
        val capture = imageCapture ?: return finishRawTest(false, "no capture")
        val file = File(context.cacheDir, "raw_test.dng")
        val output = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(output, main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val bytes = file.length()
                file.delete()
                finishRawTest(bytes > 0, "$bytes bytes")
            }

            override fun onError(e: ImageCaptureException) {
                file.delete()
                // Leaving the app mid-test says nothing about RAW, so try again next time.
                val conclusive = e.imageCaptureError != ImageCapture.ERROR_CAMERA_CLOSED
                finishRawTest(false, "$e", conclusive)
            }
        })
    }

    private fun finishRawTest(passed: Boolean, detail: String, conclusive: Boolean = true) {
        val lens = lens
        testingRaw = false
        log(LogLevel.INFO, "RAW", "RAW test ${if (passed) "passed" else "failed"}: $detail")
        if (lens != null) {
            if (conclusive) store.saveRawTestResult(rawKey(lens), passed)
            if (passed) rawWorks = rawWorks + lens.facing
        }
        bind()
    }

    // Logging

    private fun log(level: LogLevel, tag: String, text: String) =
        AppLog.write(level, tag, text, lens?.cameraId, describeSettings())

    private fun describeSettings() = listOf(
        "size=$photoSize", "format=$format", "mode=${shotMode.label}", "priority=${capturePriority.label}", "flash=$flash", "timer=${settings.timer.seconds}s",
        "stock=$stockProcessing", "nr=$noiseReduction", "profile=${profile.id}", "lut=${look?.lut?.name ?: "none"}", "zoom=%.2f".format(zoom),
        "exposure=${manualExposure ?: autoExposure}",
        "mirror=${settings.mirrorSelfie && canMirror}", "scan=${settings.scanCodes}", "location=${settings.saveLocation}", "wb=${whiteBalance.current}", "focus=${manualFocus.current}", "lock=${activeLock ?: "none"}"
    ).joinToString(" ")
}
