package com.example.camerax86

import android.view.HapticFeedbackConstants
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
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
import kotlinx.coroutines.launch

enum class CaptureMode(val captureColor: Color) {
    PHOTO(Color.White),
    VIDEO(Color(0xFFFF3B30))
}

private enum class Sheet { RESOLUTION, SETTINGS }

private val SelectedYellow = Color(0xFFFFD60A)
private val DimmedWhite = Color.White.copy(alpha = 0.6f)
private val PillBackground = Color.Black.copy(alpha = 0.55f)
private val ModeLabelWidth = 84.dp

/** The camera, with the log screen on top when it's open. */
@Composable
fun CameraApp(camera: PhotoCamera, setShutterKey: ((() -> Unit)?) -> Unit) {
    var showLogs by rememberSaveable { mutableStateOf(false) }
    MaterialTheme(darkColorScheme(primary = SelectedYellow, onPrimary = Color.Black)) {
        CameraScreen(camera, active = !showLogs, setShutterKey, onOpenLogs = { showLogs = true })
        if (showLogs) LogScreen(onClose = { showLogs = false })
    }
}

@Composable
private fun CameraScreen(
    camera: PhotoCamera,
    active: Boolean,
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
            mode == CaptureMode.VIDEO -> Unit // TODO: video recording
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
    DisposableEffect(active, mode) {
        // Video has nothing to capture yet, so there the buttons still change the volume.
        setShutterKey(if (active && mode == CaptureMode.PHOTO) ({ shutter() }) else null)
        onDispose { setShutterKey(null) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { cancelCountdown() }

    // SpaceEvenly keeps the black gaps equal, including those above and below the viewfinder.
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SettingsBar(camera, onOpen = { sheet = it })
        // Full width where it fits; tall ratios shrink so the controls stay on screen.
        val size = camera.photoSize
        val ratio = if (size == null) 3f / 4f
            else minOf(size.width, size.height).toFloat() / maxOf(size.width, size.height)
        Viewfinder(
            camera, blink = { blink.value }, countdown, onCancelCountdown = ::cancelCountdown,
            Modifier.weight(1f, fill = false).aspectRatio(ratio)
        )
        Sliders(camera)
        ModeSwitch(
            selected = mode,
            onSelect = {
                if (it != mode) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    cancelCountdown()
                    mode = it
                }
            }
        )
        BottomRow(
            camera, mode,
            onCapture = ::onShutter,
            onSwapLens = {
                cancelCountdown()
                camera.swapLens()
            }
        )
    }

    when (sheet) {
        Sheet.RESOLUTION -> ResolutionSheet(camera, onDismiss = { sheet = null })
        Sheet.SETTINGS -> SettingsSheet(
            camera,
            onOpenLogs = {
                sheet = null
                cancelCountdown()
                onOpenLogs()
            },
            onDismiss = { sheet = null }
        )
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
            Box(
                Modifier
                    .clip(CircleShape)
                    .clickable(onClickLabel = "Change resolution") { onOpen(Sheet.RESOLUTION) }
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "${megapixelLabel(size.width, size.height)}  ${ratioLabel(size.width, size.height)}",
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
        BarButton(R.drawable.ic_settings, "Settings", onClick = { onOpen(Sheet.SETTINGS) })
    }
}

private fun <T> List<T>.after(item: T): T = this[(indexOf(item) + 1) % size]

/** An icon that turns yellow and shows [text] beside it when the setting is active. */
@Composable
private fun BarButton(
    @DrawableRes icon: Int,
    description: String,
    text: String? = null,
    onClick: () -> Unit
) {
    val color = if (text == null) Color.White else SelectedYellow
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
    camera: PhotoCamera,
    blink: () -> Float,
    countdown: Int,
    onCancelCountdown: () -> Unit,
    modifier: Modifier
) {
    val view = LocalView.current
    var hint by remember { mutableStateOf<FocusHint?>(null) }
    // The old spot means nothing on another lens or at another framing.
    LaunchedEffect(camera.lens, camera.photoSize) { hint = null }

    Box(modifier.clipToBounds()) {
        AndroidView(
            factory = { PreviewView(it).also(camera::attachTo) },
            modifier = Modifier.fillMaxSize()
        )
        if (camera.settings.grid) Grid(Modifier.matchParentSize())
        Canvas(Modifier.matchParentSize()) { drawRect(Color.Black, alpha = blink()) }
        Box(
            Modifier
                .matchParentSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, pinch, _ ->
                        if (pinch != 1f) camera.changeZoom(camera.zoom * pinch)
                    }
                }
                .pointerInput(Unit) {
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
            Pill(it, Modifier.align(Alignment.TopCenter).padding(top = 12.dp), SelectedYellow)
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
            SelectedYellow, radius = 34.dp.toPx() * scale.value, center = hint.position,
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

/** Zoom and exposure compensation, each only if the lens has a range for it. */
@Composable
private fun Sliders(camera: PhotoCamera) {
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
                if (isSelected) SelectedYellow else DimmedWhite, tween(250), label = "label"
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
        Box(
            Modifier
                .size(52.dp)
                .clip(shape)
                .background(Color(0xFF1C1C1E))
                .border(1.dp, Color.White.copy(alpha = 0.3f), shape)
                .clickable(onClickLabel = "Open the last photo", onClick = camera::openLastPhoto)
        ) {
            camera.thumbnail?.let {
                Image(
                    it.asImageBitmap(), contentDescription = "Last photo",
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                )
            }
        }
        Shutter(mode.captureColor, camera.saving, onCapture)
        if (camera.canSwapLens) {
            val front = camera.lens?.facing == CameraSelector.LENS_FACING_FRONT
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

/** Thin white ring, small gap, then a solid disc that shrinks while pressed. Spins while saving. */
@Composable
private fun Shutter(color: Color, saving: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, tween(100), label = "press")
    val discColor by animateColorAsState(
        if (saving) color.copy(alpha = 0.4f) else color, tween(300), label = "disc"
    )

    Box(
        Modifier
            .size(76.dp)
            .semantics { contentDescription = "Shutter" }
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .border(3.dp, Color.White, CircleShape)
                .padding(6.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .background(discColor, CircleShape)
        )
        if (saving) CircularProgressIndicator(Modifier.size(40.dp), color = Color.Black)
    }
}
