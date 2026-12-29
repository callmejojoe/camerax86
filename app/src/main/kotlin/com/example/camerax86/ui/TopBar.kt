package com.example.camerax86.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camerax86.R
import com.example.camerax86.camera.clockLabel
import com.example.camerax86.camera.megapixelLabel
import com.example.camerax86.camera.ratioLabel
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.photo.ShotMode
import com.example.camerax86.settings.FlashMode
import com.example.camerax86.settings.ShutterTimer
import com.example.camerax86.video.RecordState
import com.example.camerax86.video.VideoCamera
import kotlinx.coroutines.flow.update

@Composable
fun SettingsBar(camera: PhotoCamera, onOpen: (Sheet) -> Unit) {
    val settings = camera.settings
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        camera.lens?.takeIf { camera.canFlash }?.let { lens ->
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
        val modes = camera.shotModes
        val mode = camera.shotMode
        if (modes.size > 1) BarButton(
            R.drawable.ic_layers, "Shot mode: ${mode.label}",
            text = mode.label.takeIf { mode != ShotMode.NORMAL },
            onClick = { camera.update(settings.copy(shotMode = modes.after(mode))) }
        )
        // With a single size there is nothing to pick.
        camera.photoSize?.takeIf { camera.photoSizes.size > 1 }?.let { size ->
            SizeButton("${megapixelLabel(size.width, size.height)}  ${ratioLabel(size.width, size.height)}") {
                onOpen(Sheet.RESOLUTION)
            }
        }
        BarButton(R.drawable.ic_settings, "Settings", onClick = { onOpen(Sheet.SETTINGS) })
    }
}

/** While recording, the timer takes the place of everything that can't be changed. */
@Composable
fun VideoBar(video: VideoCamera, onOpen: (Sheet) -> Unit) {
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

/** An icon that takes the accent colour and shows [text] beside it when the setting is active. */
@Composable
private fun BarButton(
    @DrawableRes icon: Int,
    description: String,
    text: String? = null,
    onClick: () -> Unit
) {
    val color = if (text == null) Color.White else MaterialTheme.colorScheme.primary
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
