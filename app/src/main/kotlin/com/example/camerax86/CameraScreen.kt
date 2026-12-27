package com.example.camerax86

import android.view.HapticFeedbackConstants
import androidx.annotation.DrawableRes
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch

enum class CaptureMode(val captureColor: Color) {
    PHOTO(Color.White),
    VIDEO(Color(0xFFFF3B30))
}

private val SelectedYellow = Color(0xFFFFD60A)
private val DimmedWhite = Color.White.copy(alpha = 0.6f)
private val ModeLabelWidth = 84.dp

@Composable
fun CameraScreen(camera: PhotoCamera) {
    var mode by rememberSaveable { mutableStateOf(CaptureMode.PHOTO) }
    val blink = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    // SpaceEvenly keeps the black gaps equal, including those above and below the viewfinder.
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SettingsBar()
        // Full width at 3:4; only on very short screens does it shrink so the controls still fit.
        Box(Modifier.weight(1f, fill = false).aspectRatio(3f / 4f)) {
            AndroidView(
                factory = { PreviewView(it).also(camera::attachTo) },
                modifier = Modifier.fillMaxSize()
            )
            Canvas(Modifier.matchParentSize()) { drawRect(Color.Black, alpha = blink.value) }
        }
        ModeSwitch(
            selected = mode,
            onSelect = {
                if (it != mode) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    mode = it
                }
            }
        )
        BottomRow(
            mode = mode,
            onCapture = {
                when (mode) {
                    CaptureMode.PHOTO -> {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        camera.takePhoto()
                        scope.launch {
                            blink.snapTo(1f)
                            blink.animateTo(0f, tween(200))
                        }
                    }
                    CaptureMode.VIDEO -> Unit // TODO: video recording
                }
            }
        )
    }
}

/** Placeholder buttons, not wired up yet. */
@Composable
private fun SettingsBar() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        IconPlaceholder(R.drawable.ic_flash, "Flash")
        IconPlaceholder(R.drawable.ic_timer, "Timer")
        IconButton(
            onClick = {},
            modifier = Modifier.size(48.dp).semantics { contentDescription = "Aspect ratio" }
        ) {
            Text(
                "4:3",
                color = Color.White,
                fontSize = 12.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .border(1.dp, Color.White, CircleShape)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun IconPlaceholder(
    @DrawableRes icon: Int,
    description: String,
    modifier: Modifier = Modifier
) {
    IconButton(onClick = {}, modifier = modifier.size(48.dp)) {
        Icon(painterResource(icon), contentDescription = description, tint = Color.White)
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
private fun BottomRow(mode: CaptureMode, onCapture: () -> Unit) {
    // Both side items are 52dp wide, so SpaceBetween puts the shutter in the exact centre.
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Gallery thumbnail placeholder
        val thumbnail = RoundedCornerShape(12.dp)
        Box(
            Modifier
                .size(52.dp)
                .background(Color(0xFF1C1C1E), thumbnail)
                .border(1.dp, Color.White.copy(alpha = 0.3f), thumbnail)
        )
        Shutter(mode.captureColor, onCapture)
        IconPlaceholder(
            R.drawable.ic_switch_lens,
            "Switch lens",
            Modifier.size(52.dp).background(Color.White.copy(alpha = 0.15f), CircleShape)
        )
    }
}

/** Thin white ring, small gap, then a solid disc that shrinks while pressed. */
@Composable
private fun Shutter(color: Color, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, tween(100), label = "press")
    val discColor by animateColorAsState(color, tween(300), label = "disc")

    Box(
        Modifier
            .size(76.dp)
            .semantics { contentDescription = "Shutter" }
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .border(3.dp, Color.White, CircleShape)
            .padding(6.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .background(discColor, CircleShape)
    )
}
