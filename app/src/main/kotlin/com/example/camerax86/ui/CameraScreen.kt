package com.example.camerax86.ui

import android.provider.MediaStore
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.camerax86.camera.CameraControls
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.processing.CustomProfile
import com.example.camerax86.settings.ShutterTimer
import com.example.camerax86.video.RecordState
import com.example.camerax86.video.VideoCamera
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

enum class CaptureMode(val captureColor: Color) {
    PHOTO(Color.White),
    VIDEO(Color(0xFFFF3B30))
}

/** Null for the launcher, which goes back to whatever was open. */
fun modeFor(action: String?): CaptureMode? = when (action) {
    MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE -> CaptureMode.PHOTO
    MediaStore.INTENT_ACTION_VIDEO_CAMERA -> CaptureMode.VIDEO
    else -> null
}

enum class Sheet { RESOLUTION, SETTINGS, VIDEO_SIZE, VIDEO_SETTINGS }

@Composable
fun CameraScreen(
    camera: PhotoCamera,
    video: VideoCamera,
    requestedMode: CaptureMode?,
    onModeOpened: () -> Unit,
    active: Boolean,
    askMicrophone: () -> Unit,
    setShutterKey: ((() -> Unit)?) -> Unit,
    onOpenLogs: () -> Unit
) {
    var mode by rememberSaveable { mutableStateOf(requestedMode ?: CaptureMode.PHOTO) }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    val blink = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val settings = camera.settings

    var countdown by remember { mutableIntStateOf(0) }
    var countdownJob by remember { mutableStateOf<Job?>(null) }
    fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
        countdown = 0
    }

    fun capture() {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        camera.takePhoto()
        scope.launch {
            blink.snapTo(1f)
            blink.animateTo(0f, tween(200))
        }
    }

    fun onShutter() {
        when {
            mode == CaptureMode.VIDEO -> {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                video.toggleRecording()
            }
            countdownJob != null -> cancelCountdown()
            !camera.acceptsPress -> Unit
            settings.timer == ShutterTimer.OFF -> capture()
            else -> countdownJob = scope.launch {
                for (second in settings.timer.seconds downTo 1) {
                    countdown = second
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    delay(1000)
                }
                countdown = 0
                countdownJob = null
                capture()
            }
        }
    }

    val shutter by rememberUpdatedState(::onShutter)
    DisposableEffect(active) {
        setShutterKey(if (active) ({ shutter() }) else null)
        onDispose { setShutterKey(null) }
    }
    LaunchedEffect(requestedMode) {
        if (requestedMode == null) return@LaunchedEffect
        // Switching would cut off what is being taken.
        snapshotFlow { video.busy || camera.capturing }.first { !it }
        cancelCountdown()
        mode = requestedMode
        onModeOpened()
    }
    // Only one of the two can have the camera, so each waits for the other to let go of it.
    LaunchedEffect(mode) {
        if (mode == CaptureMode.VIDEO) {
            askMicrophone()
            camera.release()
            val lenses = snapshotFlow { camera.allLenses }.first { it.isNotEmpty() }
            video.open(lenses[camera.settings.facing] ?: lenses.values.first())
        } else {
            video.close()
            camera.resume(video.lens?.facing)
        }
    }
    // Once photo mode has settled, so that switching to video is quick.
    LaunchedEffect(camera.allLenses) {
        delay(2000)
        video.prepare(camera.allLenses.values)
    }
    DisposableEffect(video.busy) {
        view.keepScreenOn = video.busy
        onDispose { view.keepScreenOn = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { cancelCountdown() }

    val isVideo = mode == CaptureMode.VIDEO
    val controls: CameraControls = if (isVideo) video else camera
    val profile = if (isVideo) video.profile else camera.profile
    val editingLook = editing && profile.id == CustomProfile.id
    BackHandler(editingLook) { editing = false }
    val size = if (isVideo) video.option?.let { Size(it.width, it.height) } else camera.photoSize
    val ratio = if (size == null) 3f / 4f
        else minOf(size.width, size.height).toFloat() / maxOf(size.width, size.height)
    CameraLayout(
        ratio,
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
        top = {
            val open = { opened: Sheet ->
                editing = false
                sheet = opened
            }
            if (isVideo) VideoBar(video, open) else SettingsBar(camera, open)
        },
        finder = {
            Viewfinder(
                controls, framing = size, grid = camera.settings.grid,
                blink = { blink.value }, countdown, onCancelCountdown = ::cancelCountdown,
                Modifier.fillMaxSize()
            ) {
                if (isVideo) {
                    AndroidView(
                        factory = { TextureView(it).also(video::attachTo) },
                        modifier = Modifier.fillMaxSize()
                    )
                    if (video.state == RecordState.RECORDING || video.state == RecordState.PAUSED) {
                        AudioMeter(video.level, Modifier.align(Alignment.TopEnd).padding(12.dp))
                    }
                } else {
                    AndroidView(
                        factory = { PreviewView(it).also(camera::attachTo) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        },
        floating = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Message(controls)
                if (!isVideo) QrCodeButton(camera.scanner)
                if (!editingLook) FloatingControls(controls, Modifier.padding(bottom = 8.dp))
            }
        },
        bottom = {
            if (editingLook) LookEditor(
                settings.look, onChange = { camera.update(camera.settings.copy(look = it)) },
                onDone = { editing = false }
            ) else Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (isVideo && video.option != null) Text(
                    "%.0f MB/min · %.1f GB free".format(video.megabytesPerMinute, video.freeBytes / 1e9),
                    color = DimmedWhite, fontSize = 12.sp
                )
                ModeSwitch(
                    selected = mode,
                    onSelect = {
                        // Switching would cut off a recording or a photo that is still being taken.
                        if (it != mode && !video.busy && (mode == CaptureMode.VIDEO || camera.canRelease())) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            cancelCountdown()
                            mode = it
                        }
                    }
                )
                BottomRow(
                    camera, video, mode,
                    onCapture = ::onShutter,
                    onSwapLens = {
                        cancelCountdown()
                        if (isVideo) camera.allLenses.values.find { it.facing != video.lens?.facing }?.let(video::open)
                        else camera.swapLens()
                    }
                )
            }
        }
    )

    val openLogs = {
        sheet = null
        cancelCountdown()
        onOpenLogs()
    }
    val editLook = {
        sheet = null
        editing = true
    }
    when (sheet) {
        Sheet.RESOLUTION -> ResolutionSheet(camera, onDismiss = { sheet = null })
        Sheet.SETTINGS -> SettingsSheet(camera, editLook, openLogs, onDismiss = { sheet = null })
        Sheet.VIDEO_SIZE -> VideoSizeSheet(video, onDismiss = { sheet = null })
        Sheet.VIDEO_SETTINGS -> VideoSettingsSheet(video, camera, editLook, openLogs, onDismiss = { sheet = null })
        null -> Unit
    }
}

/**
 * The viewfinder always has the full width, whatever its [ratio]. If it is too tall to fit between
 * the bars it goes behind them. [floating] sits on its lower edge, but never behind [bottom].
 */
@Composable
private fun CameraLayout(
    ratio: Float,
    modifier: Modifier,
    top: @Composable () -> Unit,
    finder: @Composable () -> Unit,
    floating: @Composable () -> Unit,
    bottom: @Composable () -> Unit
) = Layout(
    // Boxes, so that each slot is exactly one thing to place.
    contents = listOf({ Box { top() } }, { Box { finder() } }, { Box { floating() } }, { Box { bottom() } }),
    modifier = modifier.clipToBounds()
) { (topSlot, finderSlot, floatingSlot, bottomSlot), constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val wide = Constraints(minWidth = width, maxWidth = width, maxHeight = height)
    val topBar = topSlot.first().measure(wide)
    val bottomBar = bottomSlot.first().measure(wide)
    val controls = floatingSlot.first().measure(wide)
    val picture = finderSlot.first().measure(Constraints.fixed(width, (width / ratio).roundToInt()))

    val bottomY = height - bottomBar.height
    val gap = bottomY - topBar.height - picture.height
    val pictureY = when {
        gap >= 0 -> topBar.height + gap / 2
        // Too tall: keep the top bar clear for as long as the picture fits on the screen.
        picture.height <= height -> minOf(topBar.height, height - picture.height)
        else -> (height - picture.height) / 2
    }
    layout(width, height) {
        picture.place(0, pictureY)
        topBar.place(0, 0)
        bottomBar.place(0, bottomY)
        controls.place(0, minOf(pictureY + picture.height, bottomY) - controls.height)
    }
}

/** A short note from the camera, gone after a moment. */
@Composable
private fun Message(camera: CameraControls) {
    val message = camera.message ?: return
    LaunchedEffect(message) {
        delay(2500)
        camera.dismissMessage()
    }
    Pill(message.text, Modifier.padding(12.dp))
}
