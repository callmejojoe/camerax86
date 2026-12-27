package com.example.camerax86

import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.TextureView
import androidx.annotation.DrawableRes
import androidx.camera.core.CameraSelector
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

enum class CaptureMode(val captureColor: Color) {
    PHOTO(Color.White),
    VIDEO(Color(0xFFFF3B30))
}

private enum class Sheet { RESOLUTION, SETTINGS, VIDEO_SIZE, VIDEO_SETTINGS }

/** Warm peach, for everything selected or active. The launcher icon has it too, in colors.xml. */
private val Accent = Color(0xFFFFB38A)
private val AppColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.Black,
    // Selected chips and the unfilled part of sliders, which are purple by default.
    secondaryContainer = Color(0xFF5C4033),
    onSecondaryContainer = Color(0xFFFFDCC8)
)
private val DimmedWhite = Color.White.copy(alpha = 0.6f)
private val PillBackground = Color.Black.copy(alpha = 0.55f)
private val ModeLabelWidth = 84.dp

/** The camera, with the log screen on top when it's open. */
@Composable
fun CameraApp(
    camera: PhotoCamera,
    video: VideoCamera,
    askMicrophone: () -> Unit,
    setShutterKey: ((() -> Unit)?) -> Unit
) {
    var showLogs by rememberSaveable { mutableStateOf(false) }
    MaterialTheme(AppColors) {
        CameraScreen(
            camera, video, active = !showLogs, askMicrophone, setShutterKey, onOpenLogs = { showLogs = true }
        )
        if (showLogs) LogScreen(onClose = { showLogs = false })
    }
}

@Composable
private fun CameraScreen(
    camera: PhotoCamera,
    video: VideoCamera,
    active: Boolean,
    askMicrophone: () -> Unit,
    setShutterKey: ((() -> Unit)?) -> Unit,
    onOpenLogs: () -> Unit
) {
    var mode by rememberSaveable { mutableStateOf(CaptureMode.PHOTO) }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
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
            camera.saving -> Unit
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
    DisposableEffect(video.busy) {
        view.keepScreenOn = video.busy
        onDispose { view.keepScreenOn = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { cancelCountdown() }

    // SpaceEvenly keeps the black gaps equal, including those above and below the viewfinder.
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val isVideo = mode == CaptureMode.VIDEO
        if (isVideo) VideoBar(video, onOpen = { sheet = it }) else SettingsBar(camera, onOpen = { sheet = it })
        // Full width where it fits; tall ratios shrink so the controls stay on screen.
        val size = if (isVideo) video.option?.let { Size(it.width, it.height) } else camera.photoSize
        val ratio = if (size == null) 3f / 4f
            else minOf(size.width, size.height).toFloat() / maxOf(size.width, size.height)
        val controls: CameraControls = if (isVideo) video else camera
        Viewfinder(
            controls, framing = size, grid = camera.settings.grid,
            blink = { blink.value }, countdown, onCancelCountdown = ::cancelCountdown,
            Modifier.weight(1f, fill = false).aspectRatio(ratio)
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
        if (isVideo && video.option != null) Text(
            "%.0f MB/min · %.1f GB free".format(video.megabytesPerMinute, video.freeBytes / 1e9),
            color = DimmedWhite, fontSize = 12.sp
        )
        Sliders(controls)
        ModeSwitch(
            selected = mode,
            onSelect = {
                // Switching would cut off a recording or a photo that is still being saved.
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

    val openLogs = {
        sheet = null
        cancelCountdown()
        onOpenLogs()
    }
    when (sheet) {
        Sheet.RESOLUTION -> ResolutionSheet(camera, onDismiss = { sheet = null })
        Sheet.SETTINGS -> SettingsSheet(camera, openLogs, onDismiss = { sheet = null })
        Sheet.VIDEO_SIZE -> VideoSizeSheet(video, onDismiss = { sheet = null })
        Sheet.VIDEO_SETTINGS -> VideoSettingsSheet(video, camera, openLogs, onDismiss = { sheet = null })
        null -> Unit
    }
}

@Composable
private fun SettingsBar(camera: PhotoCamera, onOpen: (Sheet) -> Unit) {
    val settings = camera.settings
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        camera.lens?.takeIf { it.hasFlash }?.let { lens ->
            val flash = camera.flash
            BarButton(
                R.drawable.ic_flash, "Flash: ${flash.label}",
                text = flash.label.takeIf { flash != FlashMode.OFF },
                onClick = { camera.update(settings.copy(flash = lens.flashModes.after(flash))) }
            )
        }
        val timer = settings.timer
        BarButton(
            R.drawable.ic_timer, "Timer: ${timer.seconds} seconds",
            text = "${timer.seconds}s".takeIf { timer != ShutterTimer.OFF },
            onClick = { camera.update(settings.copy(timer = ShutterTimer.entries.after(timer))) }
        )
        camera.photoSize?.let { size ->
            SizeButton("${megapixelLabel(size.width, size.height)}  ${ratioLabel(size.width, size.height)}") {
                onOpen(Sheet.RESOLUTION)
            }
        }
        BarButton(R.drawable.ic_settings, "Settings", onClick = { onOpen(Sheet.SETTINGS) })
    }
}

/** While recording, the timer takes the place of everything that can't be changed. */
@Composable
private fun VideoBar(video: VideoCamera, onOpen: (Sheet) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (video.hasTorch) BarButton(
            R.drawable.ic_flash, if (video.torch) "Turn torch off" else "Turn torch on",
            text = "On".takeIf { video.torch }, onClick = video::toggleTorch
        )
        if (video.busy) {
            val text = when (video.state) {
                RecordState.STARTING -> "Starting…"
                RecordState.SAVING -> "Saving…"
                RecordState.PAUSED -> "${clockLabel(video.seconds)} paused"
                else -> clockLabel(video.seconds)
            }
            val recording = video.state == RecordState.RECORDING
            Text(
                text,
                Modifier
                    .background(if (recording) CaptureMode.VIDEO.captureColor else PillBackground, CircleShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.width(72.dp)) // as wide as the torch button, to keep the timer centred
        } else {
            video.option?.let {
                SizeButton("${it.title}  ${ratioLabel(it.width, it.height)}  ${video.codec.label}") {
                    onOpen(Sheet.VIDEO_SIZE)
                }
            }
            BarButton(R.drawable.ic_settings, "Settings", onClick = { onOpen(Sheet.VIDEO_SETTINGS) })
        }
    }
}

@Composable
private fun SizeButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(CircleShape)
            .clickable(onClickLabel = "Change resolution", onClick = onClick)
            .heightIn(min = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = Color.White,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .border(1.dp, Color.White, CircleShape)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

private fun <T> List<T>.after(item: T): T = this[(indexOf(item) + 1) % size]

/** An icon that turns peach and shows [text] beside it when the setting is active. */
@Composable
private fun BarButton(
    @DrawableRes icon: Int,
    description: String,
    text: String? = null,
    onClick: () -> Unit
) {
    val color = if (text == null) Color.White else Accent
    Row(
        Modifier
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .size(width = 72.dp, height = 48.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(painterResource(icon), contentDescription = description, tint = color)
        if (text != null) Text(
            text, Modifier.padding(start = 2.dp), color,
            fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false
        )
    }
}

private class FocusHint(val position: Offset)

@Composable
private fun Viewfinder(
    camera: CameraControls,
    framing: Size?,
    grid: Boolean,
    blink: () -> Float,
    countdown: Int,
    onCancelCountdown: () -> Unit,
    modifier: Modifier,
    preview: @Composable BoxScope.() -> Unit
) {
    val view = LocalView.current
    var hint by remember { mutableStateOf<FocusHint?>(null) }
    // The old spot means nothing on another lens or at another framing.
    LaunchedEffect(camera, camera.lens, framing) { hint = null }

    Box(modifier.clipToBounds()) {
        preview()
        if (grid) Grid(Modifier.matchParentSize())
        Canvas(Modifier.matchParentSize()) { drawRect(Color.Black, alpha = blink()) }
        Box(
            Modifier
                .matchParentSize()
                .pointerInput(camera) {
                    detectTransformGestures { _, _, pinch, _ ->
                        if (pinch != 1f) camera.changeZoom(camera.zoom * pinch)
                    }
                }
                .pointerInput(camera) {
                    detectTapGestures(
                        onLongPress = {
                            if (camera.lockAt(it.x, it.y)) {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                hint = FocusHint(it)
                            }
                        },
                        onTap = {
                            if (camera.activeLock != null) {
                                camera.unlock()
                                hint = null
                            } else if (camera.focusAt(it.x, it.y)) {
                                hint = FocusHint(it)
                            }
                        }
                    )
                }
        )
        hint?.let { FocusCircle(it, locked = camera.activeLock != null) }

        camera.activeLock?.let {
            Pill(it, Modifier.align(Alignment.TopCenter).padding(top = 12.dp), Accent)
        }
        if (countdown > 0) Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("$countdown", color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Light)
            TextButton(onClick = onCancelCountdown) { Text("Cancel") }
        }
        camera.message?.let { message ->
            LaunchedEffect(message) {
                delay(2500)
                camera.dismissMessage()
            }
            Pill(message.text, Modifier.align(Alignment.BottomCenter).padding(12.dp))
        }
    }
}

/** Shrinks onto the tapped spot, then fades out, or stays while the lock is held. */
@Composable
private fun FocusCircle(hint: FocusHint, locked: Boolean) {
    val alpha = remember(hint) { Animatable(1f) }
    val scale = remember(hint) { Animatable(1.4f) }
    LaunchedEffect(hint) { scale.animateTo(1f, tween(200)) }
    LaunchedEffect(hint, locked) {
        if (locked) {
            alpha.snapTo(1f)
        } else {
            delay(900)
            alpha.animateTo(0f, tween(400))
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        drawCircle(
            Accent, radius = 34.dp.toPx() * scale.value, center = hint.position,
            alpha = alpha.value, style = Stroke(1.5.dp.toPx())
        )
    }
}

@Composable
private fun Grid(modifier: Modifier) = Canvas(modifier) {
    val line = Color.White.copy(alpha = 0.35f)
    for (i in 1..2) {
        val x = size.width * i / 3
        val y = size.height * i / 3
        drawLine(line, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        drawLine(line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
    }
}

@Composable
private fun Pill(text: String, modifier: Modifier, color: Color = Color.White) = Text(
    text,
    modifier.background(PillBackground, CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
    color,
    fontSize = 13.sp,
    fontWeight = FontWeight.Medium,
    textAlign = TextAlign.Center
)

/** Loudness while recording, or a note that there is no sound. */
@Composable
private fun AudioMeter(level: Float?, modifier: Modifier) {
    if (level == null) return Pill("No sound", modifier)
    val shown by animateFloatAsState(level, tween(100), label = "level")
    Canvas(modifier.size(56.dp, 6.dp).semantics { contentDescription = "Sound level" }) {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(PillBackground, cornerRadius = round)
        // Close to the top of the scale it will start to distort.
        val color = if (shown > 0.95f) CaptureMode.VIDEO.captureColor else Color.White
        drawRoundRect(color, size = size.copy(width = size.width * shown), cornerRadius = round)
    }
}

/** Zoom and exposure compensation, each only if the lens has a range for it. */
@Composable
private fun Sliders(camera: CameraControls) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        val zooms = camera.zoomRange
        if (zooms.start < zooms.endInclusive) {
            // Logarithmic, so 1x to 2x takes as much travel as 4x to 8x.
            SliderRow(
                "Zoom", "%.1fx".format(camera.zoom), ln(camera.zoom),
                ln(zooms.start)..ln(zooms.endInclusive)
            ) { camera.changeZoom(exp(it)) }
        }
        val lens = camera.lens
        if (lens != null && lens.hasExposureCompensation) {
            SliderRow(
                "EV", "%+.1f".format(camera.evIndex * lens.evStep), camera.evIndex.toFloat(),
                lens.evRange.lower.toFloat()..lens.evRange.upper.toFloat()
            ) { camera.changeExposure(it.roundToInt()) }
        }
    }
}

@Composable
private fun SliderRow(
    name: String,
    value: String,
    position: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(44.dp), DimmedWhite, fontSize = 12.sp)
        Slider(
            position, onChange,
            Modifier.weight(1f).heightIn(max = 40.dp).semantics { contentDescription = name },
            valueRange = range
        )
        Text(value, Modifier.width(48.dp), Color.White, fontSize = 12.sp, textAlign = TextAlign.End)
    }
}

/** Labels have equal widths, so sliding the row by whole labels keeps the selected one centred. */
@Composable
private fun ModeSwitch(selected: CaptureMode, onSelect: (CaptureMode) -> Unit) {
    val modes = CaptureMode.entries
    val slide by animateDpAsState(
        ModeLabelWidth * ((modes.size - 1) / 2f - selected.ordinal), tween(250), label = "slide"
    )
    Row(Modifier.offset { IntOffset(slide.roundToPx(), 0) }) {
        modes.forEach { mode ->
            val isSelected = mode == selected
            val color by animateColorAsState(
                if (isSelected) Accent else DimmedWhite, tween(250), label = "label"
            )
            Box(
                Modifier
                    .size(ModeLabelWidth, 48.dp)
                    .selectable(
                        selected = isSelected,
                        interactionSource = null,
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelect(mode) }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = mode.name,
                    color = color,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun BottomRow(
    camera: PhotoCamera,
    video: VideoCamera,
    mode: CaptureMode,
    onCapture: () -> Unit,
    onSwapLens: () -> Unit
) {
    // Both side items are 52dp wide, so SpaceBetween puts the shutter in the exact centre.
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        val shape = RoundedCornerShape(12.dp)
        if (video.busy) PauseButton(video) else Box(
            Modifier
                .size(52.dp)
                .clip(shape)
                .background(Color(0xFF1C1C1E))
                .border(1.dp, Color.White.copy(alpha = 0.3f), shape)
                .clickable(onClickLabel = "Open the last photo or video", onClick = camera::openLastPhoto)
        ) {
            camera.thumbnail?.let {
                Image(
                    it.asImageBitmap(), contentDescription = "Last photo or video",
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                )
            }
        }
        Shutter(
            mode.captureColor,
            saving = camera.saving || video.state == RecordState.STARTING || video.state == RecordState.SAVING,
            stop = video.state == RecordState.RECORDING || video.state == RecordState.PAUSED,
            onCapture
        )
        if (camera.canSwapLens && !video.busy) {
            val lens = if (mode == CaptureMode.VIDEO) video.lens else camera.lens
            val front = lens?.facing == CameraSelector.LENS_FACING_FRONT
            Box(
                Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.15f))
                    .clickable(role = Role.Button, onClick = onSwapLens),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(R.drawable.ic_switch_lens),
                    contentDescription = if (front) "Switch to back lens" else "Switch to front lens",
                    tint = Color.White
                )
            }
        } else {
            Spacer(Modifier.size(52.dp))
        }
    }
}

@Composable
private fun PauseButton(video: VideoCamera) {
    val paused = video.state == RecordState.PAUSED
    val enabled = paused || video.state == RecordState.RECORDING
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.15f))
            .clickable(enabled, role = Role.Button, onClick = video::togglePause),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painterResource(if (paused) R.drawable.ic_resume else R.drawable.ic_pause),
            contentDescription = if (paused) "Resume recording" else "Pause recording",
            tint = if (enabled) Color.White else DimmedWhite
        )
    }
}

/**
 * Thin white ring, small gap, then a solid disc that shrinks while pressed. Spins while saving, and
 * turns into a small square when pressing it stops something.
 */
@Composable
private fun Shutter(color: Color, saving: Boolean, stop: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, tween(100), label = "press")
    val inset by animateDpAsState(if (stop) 23.dp else 6.dp, tween(200), label = "inset")
    val corner by animateDpAsState(if (stop) 6.dp else 32.dp, tween(200), label = "corner")
    val discColor by animateColorAsState(
        if (saving) color.copy(alpha = 0.4f) else color, tween(300), label = "disc"
    )

    Box(
        Modifier
            .size(76.dp)
            .semantics { contentDescription = if (stop) "Stop recording" else "Shutter" }
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .border(3.dp, Color.White, CircleShape)
                .padding(inset)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .background(discColor, RoundedCornerShape(corner))
        )
        if (saving) CircularProgressIndicator(Modifier.size(40.dp), color = Color.Black)
    }
}
