package com.example.camerax86.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camerax86.R
import com.example.camerax86.camera.CameraControls
import com.example.camerax86.camera.Focus
import com.example.camerax86.camera.FocusControl
import com.example.camerax86.camera.ManualExposure
import com.example.camerax86.camera.TemperatureRange
import com.example.camerax86.camera.TintRange
import com.example.camerax86.camera.WhiteBalance
import com.example.camerax86.camera.WhiteBalanceControl
import com.example.camerax86.camera.focusAtSlider
import com.example.camerax86.camera.focusLabel
import com.example.camerax86.camera.shutterLabel
import com.example.camerax86.camera.sliderForFocus
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** How long the zoom slider stays after the last touch. */
private const val SLIDER_LINGER_MS = 1200L
private val ButtonSize = 48.dp
private val ButtonGap = 20.dp
/** How far a finger moves from one end of the zoom range to the other. */
private val ZoomTravel = 260.dp

/** The controls have no background of their own, so this keeps them readable on a bright picture. */
private val OnPicture = TextStyle(shadow = Shadow(Color.Black, Offset.Zero, blurRadius = 8f))

private enum class Panel { EXPOSURE, WHITE_BALANCE, FOCUS }

/** Zoom, focus, exposure and white balance, floating over the lower edge of the viewfinder. */
@Composable
fun FloatingControls(camera: CameraControls, modifier: Modifier = Modifier) {
    var panel by remember(camera, camera.lens) { mutableStateOf<Panel?>(null) }
    val balance = camera.whiteBalance
    val focus = camera.manualFocus
    fun toggle(which: Panel) {
        panel = if (panel == which) null else which
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        when (panel) {
            Panel.EXPOSURE -> ExposurePanel(camera, onDone = { panel = null })
            Panel.WHITE_BALANCE -> WhiteBalancePanel(balance, onDone = { panel = null })
            Panel.FOCUS -> FocusPanel(focus, onDone = { panel = null })
            null -> Unit
        }
        Box(Modifier.fillMaxWidth()) {
            if (balance.isAvailable) PictureButton(
                R.drawable.ic_white_balance, "White balance",
                when (balance.current) {
                    WhiteBalance.Auto -> "AUTO"
                    WhiteBalance.Locked -> "LOCK"
                    is WhiteBalance.Manual -> "M"
                    is WhiteBalance.Preset -> "SET"
                },
                active = balance.current != WhiteBalance.Auto,
                tapLabel = "Automatic white balance", holdLabel = "Temperature and tint",
                onTap = {
                    balance.automatic()
                    if (panel == Panel.WHITE_BALANCE) panel = null
                },
                onHold = { toggle(Panel.WHITE_BALANCE) },
                Modifier.align(Alignment.BottomStart).padding(start = 12.dp),
                onDoubleTap = balance::lock
            )
            ZoomControl(camera, Modifier.align(Alignment.BottomCenter))
            val lens = camera.lens
            val manual = camera.manualExposure != null
            Row(
                Modifier.align(Alignment.BottomEnd).padding(end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (focus.nearest != null) PictureButton(
                    R.drawable.ic_focus, "Focus",
                    when (focus.current) {
                        Focus.Auto -> "AUTO"
                        is Focus.Locked -> "LOCK"
                        is Focus.Manual -> "M"
                    },
                    active = focus.current != Focus.Auto,
                    tapLabel = "Automatic focus", holdLabel = "Focus distance",
                    onTap = {
                        camera.resetFocus()
                        if (panel == Panel.FOCUS) panel = null
                    },
                    onHold = { toggle(Panel.FOCUS) },
                    onDoubleTap = focus::lock
                )
                val auto = camera.autoExposure
                if (lens != null && (auto.isAvailable || camera.isoRange != null)) PictureButton(
                    R.drawable.ic_exposure, "Exposure",
                    when {
                        manual -> "M"
                        auto.locked -> "LOCK"
                        auto.brightness != 0 -> auto.label
                        else -> "AUTO"
                    },
                    active = manual || !auto.isAutomatic,
                    tapLabel = "Automatic exposure", holdLabel = "Brightness, ISO and shutter speed",
                    onTap = {
                        camera.resetExposure()
                        if (panel == Panel.EXPOSURE) panel = null
                    },
                    onHold = { toggle(Panel.EXPOSURE) },
                    onDoubleTap = camera::lockExposure
                )
            }
        }
    }
}

/**
 * 1x and 2x. Holding either of them, or the space between, shows a slider that the same finger can
 * move right away. It hides shortly after the last touch.
 */
@Composable
private fun ZoomControl(camera: CameraControls, modifier: Modifier) {
    val range = camera.zoomRange
    if (range.start >= range.endInclusive) return
    val haptics = LocalHapticFeedback.current
    var showSlider by remember(camera, camera.lens) { mutableStateOf(false) }
    var holding by remember(camera, camera.lens) { mutableStateOf(false) }
    val sliderTouch = remember { MutableInteractionSource() }
    val sliding = sliderTouch.collectIsDraggedAsState().value || sliderTouch.collectIsPressedAsState().value

    LaunchedEffect(showSlider, holding, sliding, camera.zoom) {
        if (showSlider && !holding && !sliding) {
            delay(SLIDER_LINGER_MS)
            showSlider = false
        }
    }

    val presets = listOf(1f, 2f).filter { it in range }
    val active = presets.lastOrNull { camera.zoom >= it - 0.05f }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        // Logarithmic, so 1x to 2x takes as much travel as 4x to 8x.
        if (showSlider) Slider(
            ln(camera.zoom), { camera.changeZoom(exp(it)) },
            Modifier.width(ZoomTravel).heightIn(max = 40.dp).semantics { contentDescription = "Zoom" },
            valueRange = ln(range.start)..ln(range.endInclusive),
            interactionSource = sliderTouch
        )
        Row(
            Modifier.pointerInput(camera, range) {
                val travel = ln(range.endInclusive / range.start) / ZoomTravel.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    try {
                        val up = withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                            ?: return@awaitEachGesture
                        up.consume()
                        // The space in the middle belongs to neither button.
                        val index = (up.position.x / (ButtonSize + ButtonGap).toPx()).toInt()
                        val within = up.position.x - index * (ButtonSize + ButtonGap).toPx() <= ButtonSize.toPx()
                        if (within) presets.getOrNull(index)?.let(camera::changeZoom)
                    } catch (_: PointerEventTimeoutCancellationException) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        showSlider = true
                        holding = true
                        try {
                            horizontalDrag(down.id) {
                                camera.changeZoom(camera.zoom * exp(it.positionChange().x * travel))
                                it.consume()
                            }
                        } finally {
                            holding = false
                        }
                    }
                }
            },
            horizontalArrangement = Arrangement.spacedBy(ButtonGap)
        ) {
            presets.forEach { preset ->
                val isActive = preset == active
                val color = if (isActive) MaterialTheme.colorScheme.primary else Color.White
                // Between the two, the active button shows the real zoom.
                val shown = if (isActive) "%.1f".format(camera.zoom).removeSuffix(".0") else "${preset.toInt()}"
                Box(
                    Modifier.size(ButtonSize).semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "Zoom ${preset.toInt()}x"
                        onClick {
                            camera.changeZoom(preset)
                            true
                        }
                    },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "${shown}x", color = color, fontSize = if (isActive) 16.sp else 14.sp,
                        fontWeight = FontWeight.Bold, style = OnPicture, maxLines = 1, softWrap = false
                    )
                }
            }
        }
    }
}

/** @param state shown below the icon */
@Composable
private fun PictureButton(
    @DrawableRes icon: Int,
    name: String,
    state: String,
    active: Boolean,
    tapLabel: String,
    holdLabel: String,
    onTap: () -> Unit,
    onHold: () -> Unit,
    modifier: Modifier = Modifier,
    onDoubleTap: (() -> Unit)? = null
) {
    val color = if (active) MaterialTheme.colorScheme.primary else Color.White
    Column(
        modifier
            .size(ButtonSize)
            .clip(CircleShape)
            .combinedClickable(
                role = Role.Button, onClickLabel = tapLabel, onClick = onTap,
                onLongClickLabel = holdLabel, onLongClick = onHold, onDoubleClick = onDoubleTap
            ),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(painterResource(icon), contentDescription = name, tint = color)
        Text(
            state, color = color, fontSize = 9.sp, lineHeight = 10.sp,
            fontWeight = FontWeight.Bold, style = OnPicture
        )
    }
}

/** Shows what the camera picks until one of the sliders is moved, which fixes both. */
@Composable
private fun WhiteBalancePanel(balance: WhiteBalanceControl, onDone: () -> Unit) {
    var metered by remember(balance) { mutableStateOf(balance.metered()) }
    LaunchedEffect(balance) {
        while (true) {
            metered = balance.metered() ?: metered
            delay(300)
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (balance.canSetManually) {
            val current = balance.current as? WhiteBalance.Manual ?: metered ?: WhiteBalance.Manual(5500, 0)
            val range = ln(TemperatureRange.first.toFloat())..ln(TemperatureRange.last.toFloat())
            SliderRow("Temp", "${current.temperature} K", ln(current.temperature.toFloat()), range) {
                balance.change(current.copy(temperature = (exp(it) / 50).roundToInt() * 50))
            }
            SliderRow(
                "Tint", "%+d".format(current.tint).takeIf { current.tint != 0 } ?: "0", current.tint.toFloat(),
                TintRange.first.toFloat()..TintRange.last.toFloat()
            ) {
                balance.change(current.copy(tint = it.roundToInt()))
            }
        } else if (balance.presets.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                balance.presets.forEach { light ->
                    val preset = WhiteBalance.Preset(light)
                    FilterChip(
                        balance.current == preset, onClick = { balance.change(preset) }, label = { Text(light.label) }
                    )
                }
            }
        } else {
            Text("This lens can only lock it: tap twice", color = Color.White, fontSize = 13.sp, style = OnPicture)
        }
        TextButton(onClick = onDone) { Text("Done", style = OnPicture) }
    }
}

/** Follows automatic focus until the slider is moved, which holds it there. */
@Composable
private fun FocusPanel(focus: FocusControl, onDone: () -> Unit) {
    val nearest = focus.nearest ?: return
    var metered by remember(focus) { mutableStateOf(focus.metered()) }
    LaunchedEffect(focus) {
        while (true) {
            metered = focus.metered() ?: metered
            delay(300)
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val distance = (focus.current as? Focus.Held)?.distance ?: metered ?: 0f
        SliderRow("Focus", focusLabel(distance, nearest, focus.inMetres), sliderForFocus(distance, nearest), 0f..1f) {
            focus.change(Focus.Manual(focusAtSlider(it, nearest)))
        }
        TextButton(onClick = onDone) { Text("Done", style = OnPicture) }
    }
}

/**
 * Brightness is for automatic exposure. ISO and shutter show what that picks until one of them is
 * moved, which fixes both.
 */
@Composable
private fun ExposurePanel(camera: CameraControls, onDone: () -> Unit) {
    val isos = camera.isoRange
    val shutters = camera.shutterRange
    var metered by remember(camera) { mutableStateOf(camera.meteredExposure()) }
    LaunchedEffect(camera) {
        while (true) {
            metered = camera.meteredExposure() ?: metered
            delay(300)
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val auto = camera.autoExposure
        val brightness = auto.range
        if (brightness != null) SliderRow(
            "Brightness", auto.label, auto.brightness.toFloat(), brightness.first.toFloat()..brightness.last.toFloat()
        ) {
            camera.changeBrightness(it.roundToInt())
        }
        if (isos == null || shutters == null) {
            if (brightness == null) {
                Text("ISO and shutter can't be set here", color = Color.White, fontSize = 13.sp, style = OnPicture)
            }
        } else {
            val current = camera.manualExposure ?: metered ?: ManualExposure(isos.first, shutters.last)
            val iso = current.iso.coerceIn(isos)
            val shutter = current.shutter.coerceIn(shutters)
            SliderRow("ISO", "$iso", ln(iso.toFloat()), ln(isos.first.toFloat())..ln(isos.last.toFloat())) {
                camera.changeManualExposure(ManualExposure(exp(it).roundToInt(), shutter))
            }
            SliderRow(
                "Shutter", shutterLabel(shutter), ln(shutter.toFloat()),
                ln(shutters.first.toFloat())..ln(shutters.last.toFloat())
            ) {
                camera.changeManualExposure(ManualExposure(iso, exp(it.toDouble()).roundToLong()))
            }
        }
        TextButton(onClick = onDone) { Text("Done", style = OnPicture) }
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
        Text(name, Modifier.width(68.dp), Color.White, fontSize = 12.sp, style = OnPicture)
        Slider(
            position, onChange,
            Modifier.weight(1f).heightIn(max = 40.dp).semantics { contentDescription = name },
            valueRange = range
        )
        Text(value, Modifier.width(60.dp), Color.White, fontSize = 12.sp, textAlign = TextAlign.End, style = OnPicture)
    }
}
