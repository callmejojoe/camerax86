package com.example.camerax86.ui

import android.util.Size
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camerax86.camera.CameraControls
import kotlinx.coroutines.delay

private class FocusHint(val position: Offset)

@Composable
fun Viewfinder(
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
            Pill(it, Modifier.align(Alignment.TopCenter).padding(top = 12.dp), MaterialTheme.colorScheme.primary)
        }
        if (countdown > 0) Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("$countdown", color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Light)
            TextButton(onClick = onCancelCountdown) { Text("Cancel") }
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
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        drawCircle(
            color, radius = 34.dp.toPx() * scale.value, center = hint.position,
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

/** Loudness while recording, or a note that there is no sound. */
@Composable
fun AudioMeter(level: Float?, modifier: Modifier) {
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
