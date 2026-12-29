package com.example.camerax86.ui

import androidx.camera.core.CameraSelector
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camerax86.R
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.video.RecordState
import com.example.camerax86.video.VideoCamera

private val ModeLabelWidth = 84.dp

/** Labels have equal widths, so sliding the row by whole labels keeps the selected one centred. */
@Composable
fun ModeSwitch(selected: CaptureMode, onSelect: (CaptureMode) -> Unit) {
    val modes = CaptureMode.entries
    val slide by animateDpAsState(
        ModeLabelWidth * ((modes.size - 1) / 2f - selected.ordinal), tween(250), label = "slide"
    )
    Row(Modifier.offset { IntOffset(slide.roundToPx(), 0) }) {
        modes.forEach { mode ->
            val isSelected = mode == selected
            val color by animateColorAsState(
                if (isSelected) MaterialTheme.colorScheme.primary else DimmedWhite, tween(250), label = "label"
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
fun BottomRow(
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
                .clickable(onClickLabel = "Open the last photo or video", onClick = camera.gallery::openLast)
        ) {
            camera.gallery.thumbnail?.let {
                Image(
                    it.asImageBitmap(), contentDescription = "Last photo or video",
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop
                )
            }
            if (camera.processing) CircularProgressIndicator(
                Modifier.align(Alignment.Center).size(28.dp), color = Color.White, strokeWidth = 3.dp
            )
        }
        Shutter(
            mode.captureColor,
            saving = !camera.acceptsPress || video.state == RecordState.STARTING || video.state == RecordState.SAVING,
            stop = video.state == RecordState.RECORDING || video.state == RecordState.PAUSED,
            onCapture
        )
        if (camera.canSwapLens) {
            val lens = if (mode == CaptureMode.VIDEO) video.lens else camera.lens
            val front = lens?.facing == CameraSelector.LENS_FACING_FRONT
            Box(
                Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.15f))
                    .clickable(video.canChangeLens, role = Role.Button, onClick = onSwapLens),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painterResource(R.drawable.ic_switch_lens),
                    contentDescription = if (front) "Switch to back lens" else "Switch to front lens",
                    tint = if (video.canChangeLens) Color.White else DimmedWhite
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
