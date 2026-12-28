package com.example.camerax86.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.processing.ProcessingProfiles
import com.example.camerax86.video.VideoCamera
import kotlinx.coroutines.flow.update
import androidx.compose.material3.Slider
import com.example.camerax86.processing.CustomProfile
import com.example.camerax86.processing.Look

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(camera: PhotoCamera, onOpenLogs: () -> Unit, onDismiss: () -> Unit) {
    val settings = camera.settings
    // Not dimmed while a profile can be picked, so its colours can be judged in the viewfinder.
    val scrim = if (camera.stockProcessing) BottomSheetDefaults.ScrimColor else Color.Transparent
    ModalBottomSheet(onDismissRequest = onDismiss, scrimColor = scrim) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            ChipRow("Format", camera.formats, camera.format, { it.name }) {
                camera.update(settings.copy(format = it))
            }
            
            if (camera.lens?.canTurnOffProcessing == true) {
                SwitchRow("Stock processing", camera.stockProcessing) {
                    camera.update(settings.copy(stockProcessing = it))
                }
                if (!camera.stockProcessing) {
                    ChipRow("Profile", ProcessingProfiles, camera.profile, { it.label }) {
                        camera.update(settings.copy(profileId = it.id))
                    }
                }
            }
            if (camera.canMirror) {
                SwitchRow("Mirror selfies", settings.mirrorSelfie) {
                    camera.update(settings.copy(mirrorSelfie = it))
                }
            }

            if (camera.profile.id == CustomProfile.id) {
                val look = settings.look
                fun set(new: Look) = camera.update(settings.copy(look = new))
                Text("Saturation")
                Slider(look.saturation, { set(look.copy(saturation = it)) }, valueRange = 0f..2f)
                Text("Contrast")
                Slider(look.contrast, { set(look.copy(contrast = it)) }, valueRange = 0.5f..1.5f)
                Text("Warmth")
                Slider(look.warmth, { set(look.copy(warmth = it)) }, valueRange = -0.2f..0.2f)
            }
            SwitchRow("Grid", settings.grid) { camera.update(settings.copy(grid = it)) }
            AccentRow(settings.accent) { camera.update(settings.copy(accent = it)) }
            TextButton(onClick = onOpenLogs) { Text("View logs") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoSettingsSheet(video: VideoCamera, camera: PhotoCamera, onOpenLogs: () -> Unit, onDismiss: () -> Unit) {
    val settings = video.settings
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            ChipRow("Codec", video.codecs, video.codec, { it.label }, video::selectCodec)
            BitrateRow(video.bitrates, video.bitrate, video::selectBitrate)
            Text(
                "About %.0f MB per minute, room for %s".format(
                    video.megabytesPerMinute, durationLabel(video.minutesLeft)
                ),
                style = MaterialTheme.typography.bodySmall
            )
            if (video.canStabilise) {
                SwitchRow("Stabilisation", settings.stabilise) { video.update(settings.copy(stabilise = it)) }
            }
            if (video.lens?.canTurnOffProcessing == true) {
                SwitchRow("Stock processing", video.stockProcessing) {
                    video.update(settings.copy(stockProcessing = it))
                }
            }
            SwitchRow("Grid", camera.settings.grid) { camera.update(camera.settings.copy(grid = it)) }
            AccentRow(camera.settings.accent) { camera.update(camera.settings.copy(accent = it)) }
            if (video.failedCount > 0) TextButton(onClick = video::forgetFailures) {
                Text("Forget failed attempts (${video.failedCount})")
            }
            TextButton(onClick = onOpenLogs) { Text("View logs") }
        }
    }
}

private fun durationLabel(minutes: Int) =
    if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
