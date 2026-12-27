package com.example.camerax86

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ExtendableBuilder
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.example.camerax86.data.AppLog
import com.example.camerax86.data.LogLevel
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** Lives as long as the process, so a photo that finishes after the activity closes is still saved. */
private val io = Executors.newSingleThreadExecutor()

/**
 * Preview, camera controls and photo saving. The public state is Compose state, so the UI just
 * reads it. Main thread only, except where noted.
 *
 * A setting that fails is reported, logged and rolled back to the last setup that delivered frames.
 */
@OptIn(ExperimentalCamera2Interop::class)
class PhotoCamera(private val context: Context) : CameraControls {
    private val main = ContextCompat.getMainExecutor(context)
    private val store = SettingsStore(context)
    private val photos = PhotoStore(context)

    var settings by mutableStateOf(store.load())
        private set
    override var lens by mutableStateOf<LensCaps?>(null)
        private set
    var canSwapLens by mutableStateOf(false)
        private set
    override var zoom by mutableFloatStateOf(1f)
        private set
    override var zoomRange: ClosedFloatingPointRange<Float> by mutableStateOf(1f..1f)
        private set
    override var evIndex by mutableIntStateOf(0)
        private set
    override var activeLock by mutableStateOf<String?>(null)
        private set
    /** True from the shutter press until the photo is stored. Blocks a second capture. */
    var saving by mutableStateOf(false)
        private set
    var lastPhoto by mutableStateOf<SavedPhoto?>(null)
        private set
    var thumbnail by mutableStateOf<Bitmap?>(null)
        private set
    override var message by mutableStateOf<UserMessage?>(null)
        private set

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

    private var bindId = 0
    private var workingSettings: CameraSettings? = null
    private var triedDefaults = false
    private var cameraState: LiveData<CameraState>? = null
    private var handledError: CameraState.StateError? = null
    private val stateObserver = Observer<CameraState>(::onCameraState)

    private var rawWorks by mutableStateOf<Set<Int>>(emptySet())
    private var testingRaw = false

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
    @Volatile private var stillResult: CaptureResult? = null

    // What actually applies on the current lens, whatever the saved settings ask for.

    val formats: List<PhotoFormat>
        get() = PhotoFormat.entries.filter { it != PhotoFormat.DNG || lens?.facing in rawWorks }
    val format get() = settings.format.takeIf { it in formats } ?: PhotoFormat.JPEG
    val flash get() = settings.flash.takeIf { it in lens?.flashModes.orEmpty() } ?: FlashMode.OFF
    val stockProcessing get() = settings.stockProcessing || lens?.canTurnOffProcessing != true
    val profile
        get() = ProcessingProfiles.find { it.id == settings.profileId && !stockProcessing } ?: NoProfile
    val photoSizes get() = lens?.sizesFor(format).orEmpty()
    val photoSize: Size?
        get() = settings.sizes[lens?.facing]?.takeIf { it in photoSizes } ?: photoSizes.firstOrNull()
    /** RAW files can't be mirrored, so the toggle doesn't apply to them. */
    val canMirror get() = lens?.facing == CameraSelector.LENS_FACING_FRONT && format != PhotoFormat.DNG

    // Setup

    fun start(owner: LifecycleOwner) {
        this.owner = owner
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = rotationListener.enable()
            override fun onResume(owner: LifecycleOwner) = refreshLastPhoto()
            override fun onStop(owner: LifecycleOwner) = rotationListener.disable()
        })
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                provider = future.get().also(::readLenses)
                bind()
            } catch (e: Exception) {
                fail("Camera unavailable", e)
            }
        }, main)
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
        if (saving) show("Still saving the last photo")
        return !saving
    }

    /** Gives the camera to video mode. Returns once it is really closed. */
    suspend fun release() {
        if (!released) {
            released = true
            bindId++ // frames still on their way no longer count
            cameraState?.removeObserver(stateObserver)
            cameraState = null
            camera = null
            imageCapture = null
            activeLock = null
            provider?.unbindAll()
            log(LogLevel.INFO, "Bind", "Camera released for video")
        }
        lens?.let { awaitCameraFree(context, it.cameraId) }
    }

    /** Takes the camera back, on the lens that video mode used last. */
    fun resume(facing: Int?) {
        if (!released) return
        released = false
        if (facing != null) settings = settings.copy(facing = facing)
        bind()
    }

    private fun readLenses(provider: ProcessCameraProvider) {
        val selectors = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
        allLenses = selectors.filter { provider.hasCamera(it) }.mapNotNull { selector ->
            runCatching { readLensCaps(provider.getCameraInfo(selector)) }
                .onSuccess { AppLog.write(LogLevel.INFO, "Capabilities", it.report, it.cameraId) }
                .onFailure { log(LogLevel.ERROR, "Capabilities", "Couldn't read a lens: $it") }
                .getOrNull()
        }.associateBy { it.facing }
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
            evIndex = 0
        }
        this.lens = lens
        activeLock = null
        previewResult = null
        val id = ++bindId
        val format = if (testingRaw) PhotoFormat.DNG else format
        val size = if (testingRaw) lens.rawSizes.first() else photoSize

        try {
            val preview = Preview.Builder()
                .setResolutionSelector(previewResolution(lens))
                .also { applyProcessing(it, lens) }
                .also { Camera2Interop.Extender(it).setSessionCaptureCallback(previewWatcher(id)) }
                .build()
            val capture = ImageCapture.Builder()
                .setResolutionSelector(exactResolution(size))
                .setFlashMode(flash.cameraX)
                .setTargetRotation(deviceRotation)
                .apply {
                    if (format == PhotoFormat.DNG) setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW)
                    // PNGs are made from the camera's JPEG, so ask for the best one it can give.
                    if (format == PhotoFormat.PNG) setJpegQuality(100)
                }
                .also { applyProcessing(it, lens) }
                .also { Camera2Interop.Extender(it).setSessionCaptureCallback(stillWatcher) }
                .build()

            provider.unbindAll()
            // No ViewPort: it would make CameraX crop and re-encode the photo. The preview crops
            // itself to the photo's shape instead, see previewResolution().
            val selector = CameraSelector.Builder().requireLensFacing(lens.facing).build()
            val camera = provider.bindToLifecycle(owner, selector, preview, capture)
            preview.surfaceProvider = view.surfaceProvider
            this.camera = camera
            imageCapture = capture

            val actual = capture.resolutionInfo?.resolution
            if (!testingRaw && size != null && actual != null && actual != size) {
                return dropSize(size, actual)
            }
            log(LogLevel.INFO, "Bind", "Camera set up, photo $actual, " +
                "preview ${preview.resolutionInfo?.resolution}")
            restoreControls(camera)
            watchState(camera, owner)
        } catch (e: Exception) {
            recover("That setting didn't work", e)
        }
    }

    /**
     * Every stream is centre-cropped from the sensor, so a preview in the sensor's own shape always
     * contains the photo's framing. The viewfinder then only has to crop it to the photo's ratio.
     */
    private fun previewResolution(lens: LensCaps): ResolutionSelector {
        val order = previewOrder(lens.sensorRatio, context.resources.displayMetrics)
        return ResolutionSelector.Builder()
            .setResolutionFilter { sizes, _ -> sizes.sortedWith(order) }
            .build()
    }

    private fun exactResolution(size: Size?) = ResolutionSelector.Builder()
        .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
        .setResolutionFilter { sizes, _ -> sizes.sortedByDescending { it == size } }
        .build()

    private fun <T> applyProcessing(builder: ExtendableBuilder<T>, lens: LensCaps) {
        if (stockProcessing) return
        Camera2Interop.Extender(builder).apply {
            if (lens.canTurnOffNoiseReduction) setCaptureRequestOption(
                CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF
            )
            if (lens.canTurnOffEdge) setCaptureRequestOption(
                CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF
            )
        }
    }

    /** Rebinding resets zoom and exposure compensation, so put them back. */
    private fun restoreControls(camera: Camera) {
        camera.cameraInfo.zoomState.value?.let { zoomRange = it.minZoomRatio..it.maxZoomRatio }
        if (zoom != 1f) changeZoom(zoom)
        if (evIndex != 0) changeExposure(evIndex)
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
            settings = new
            imageCapture?.flashMode = flash.cameraX
            // While a camera change is unproven, onFirstFrame() saves instead.
            if (workingSettings?.needsRebind(new) == false) store.save(new)
            return
        }
        // Rebinding now would abort the photo that is being taken.
        if (saving) return show("Still saving the last photo")
        settings = new
        bind()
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

    override fun changeExposure(index: Int) {
        val camera = camera ?: return
        val range = lens?.takeIf { it.hasExposureCompensation }?.evRange ?: return
        evIndex = range.clamp(index)
        camera.cameraControl.setExposureCompensationIndex(evIndex).onFailure {
            fail("Exposure didn't change", it)
            evIndex = camera.cameraInfo.exposureState.exposureCompensationIndex
        }
    }

    override fun focusAt(x: Float, y: Float) = startFocus(x, y, lock = false)

    override fun lockAt(x: Float, y: Float) = startFocus(x, y, lock = true)

    private fun startFocus(x: Float, y: Float, lock: Boolean): Boolean {
        val camera = camera ?: return false
        val lens = lens ?: return false
        val view = previewView ?: return false
        val label = lens.lockLabel
        if (lock && label == null) {
            show("This lens can't lock focus or exposure")
            return false
        }
        val targets = (if (lens.canFocus) FocusMeteringAction.FLAG_AF else 0) or
            (if (lens.canMeterExposure) FocusMeteringAction.FLAG_AE else 0)
        if (targets == 0) {
            show("This lens has fixed focus")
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

    fun takePhoto() {
        if (saving) return
        val capture = imageCapture ?: return show("The camera isn't ready")
        saving = true
        stillResult = null
        val format = format
        val process = profile.process
        val mirror = settings.mirrorSelfie && canMirror
        try {
            if (format == PhotoFormat.PNG || process != null) {
                captureAndDevelop(capture, format, mirror, process)
            } else {
                captureToFile(capture, format, mirror)
            }
        } catch (e: Exception) {
            onPhotoFailed(e)
        }
    }

    /** CameraX writes the camera's own file. Mirroring only sets an EXIF flag, so nothing is lost. */
    private fun captureToFile(capture: ImageCapture, format: PhotoFormat, mirror: Boolean) {
        val output = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            photos.newPhotoValues(format)
        ).setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = mirror }).build()

        capture.takePicture(output, main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val uri = result.savedUri
                if (uri == null) onPhotoFailed(IllegalStateException("No file was saved"))
                else onPhotoSaved(SavedPhoto(uri, format.mimeType))
            }

            override fun onError(e: ImageCaptureException) = onPhotoFailed(e)
        })
    }

    /** For PNG and profiles: works on the decoded pixels, off the main thread. */
    private fun captureAndDevelop(
        capture: ImageCapture,
        format: PhotoFormat,
        mirror: Boolean,
        process: ((Bitmap) -> Bitmap)?
    ) = capture.takePicture(io, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val rotation = image.imageInfo.rotationDegrees
            val result = runCatching {
                val jpeg = image.use {
                    val buffer = it.planes[0].buffer
                    ByteArray(buffer.remaining()).also(buffer::get)
                }
                try {
                    val upright = decodeUpright(jpeg, rotation, mirror)
                    val developed = process?.invoke(upright) ?: upright
                    SavedPhoto(photos.saveBitmap(developed, format), format.mimeType)
                } catch (e: Throwable) { // includes running out of memory: keep the shot anyway
                    val uri = photos.saveJpegBytes(jpeg, rotation, mirror)
                    main.execute { fail("Couldn't make the $format, saved a JPEG", e) }
                    SavedPhoto(uri, PhotoFormat.JPEG.mimeType)
                }
            }
            main.execute { result.fold(::onPhotoSaved, ::onPhotoFailed) }
        }

        override fun onError(e: ImageCaptureException) = main.execute { onPhotoFailed(e) }
    })

    private fun onPhotoSaved(photo: SavedPhoto) {
        saving = false
        val still = stillResult
        when {
            still != null -> log(LogLevel.INFO, "Processing", "Photo: ${describeModes(still)}")
            else -> log(LogLevel.WARN, "Processing", "No result for the photo itself. " +
                "Preview: ${previewResult?.let(::describeModes)}")
        }
        // DNGs are left out because the decoder reports their embedded preview.
        val expected = photoSize.takeIf { photo.mimeType != PhotoFormat.DNG.mimeType }
        io.execute {
            val actual = runCatching { photos.sizeOf(photo.uri) }.getOrNull()
            main.execute {
                val matches = expected == null || actual == null ||
                    maxOf(actual.width, actual.height) == maxOf(expected.width, expected.height) &&
                    minOf(actual.width, actual.height) == minOf(expected.width, expected.height)
                log(
                    if (matches) LogLevel.INFO else LogLevel.WARN, "Capture",
                    "Saved ${photo.mimeType} $actual" + if (matches) "" else ", expected $expected"
                )
            }
        }
        refreshLastPhoto()
    }

    private fun onPhotoFailed(error: Throwable) {
        saving = false
        fail("Photo failed", error)
        // JPEG always has to work, so don't get stuck on a format that doesn't.
        val aborted = (error as? ImageCaptureException)?.imageCaptureError == ImageCapture.ERROR_CAMERA_CLOSED
        if (format == PhotoFormat.DNG && !aborted) {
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
            if (!first) return
            first = false
            previewResult = result
            main.execute { if (id == bindId) onFirstFrame() }
        }
    }

    private val stillWatcher = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
        ) {
            val intent = result.get(CaptureResult.CONTROL_CAPTURE_INTENT)
                ?: request.get(CaptureRequest.CONTROL_CAPTURE_INTENT)
            if (intent == CameraMetadata.CONTROL_CAPTURE_INTENT_STILL_CAPTURE) stillResult = result
        }
    }

    // RAW test: take one DNG into the cache. Runs once per camera and firmware.

    private fun rawKey(lens: LensCaps) = "${lens.cameraId}_${Build.FINGERPRINT}"

    private fun testRawIfNeeded() {
        val lens = lens ?: return
        if (!lens.claimsRaw || saving || store.rawTestResult(rawKey(lens)) != null) return
        log(LogLevel.INFO, "RAW", "Testing RAW capture")
        saving = true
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
        saving = false
        log(LogLevel.INFO, "RAW", "RAW test ${if (passed) "passed" else "failed"}: $detail")
        if (lens != null) {
            if (conclusive) store.saveRawTestResult(rawKey(lens), passed)
            if (passed) rawWorks = rawWorks + lens.facing
        }
        bind()
    }

    // Gallery

    /** Videos count too: the thumbnail shows whatever was taken last. */
    fun refreshLastPhoto() = io.execute {
        val photo = runCatching { photos.latest() }
            .onFailure { log(LogLevel.WARN, "Gallery", "Couldn't look up the last photo: $it") }
            .getOrNull()
        val image = photo?.let {
            runCatching { photos.thumbnail(it.uri) }
                .onFailure { e -> log(LogLevel.WARN, "Gallery", "No thumbnail: $e") }
                .getOrNull()
        }
        main.execute {
            lastPhoto = photo
            thumbnail = image
        }
    }

    fun openLastPhoto() {
        val photo = lastPhoto ?: return show("Nothing taken yet")
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(photo.uri, photo.mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            fail("No app can open this", e)
        }
    }

    // Logging

    private fun log(level: LogLevel, tag: String, text: String) =
        AppLog.write(level, tag, text, lens?.cameraId, describeSettings())

    private fun describeSettings() = listOf(
        "size=$photoSize", "format=$format", "flash=$flash", "timer=${settings.timer.seconds}s",
        "stock=$stockProcessing", "profile=${profile.id}", "zoom=%.2f".format(zoom), "ev=$evIndex",
        "mirror=${settings.mirrorSelfie && canMirror}", "lock=${activeLock ?: "none"}"
    ).joinToString(" ")
}
