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
import com.example.camerax86.video.VideoCamera
import kotlinx.coroutines.flow.update

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    camera: PhotoCamera, onEditLook: () -> Unit, onOpenLogs: () -> Unit, onDismiss: () -> Unit
) {
    val settings = camera.settings
    ModalBottomSheet(onDismissRequest = onDismiss, scrimColor = scrimFor(camera.stockProcessing)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            ChipRow("Format", camera.formats, camera.format, { it.name }) {
                camera.update(settings.copy(format = it))
            }
            
            if (camera.lens?.canTurnOffProcessing == true) {
                ProcessingRows(camera, camera.stockProcessing, onEditLook) {
                    camera.update(settings.copy(stockProcessing = it))
                }
            }
            if (camera.canMirror) {
                SwitchRow("Mirror selfies", settings.mirrorSelfie) {
                    camera.update(settings.copy(mirrorSelfie = it))
                }
            }

            SwitchRow("Grid", settings.grid) { camera.update(settings.copy(grid = it)) }
            AccentRow(settings.accent) { camera.update(settings.copy(accent = it)) }
            TextButton(onClick = onOpenLogs) { Text("View logs") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoSettingsSheet(
    video: VideoCamera, camera: PhotoCamera, onEditLook: () -> Unit, onOpenLogs: () -> Unit, onDismiss: () -> Unit
) {
    val settings = video.settings
    ModalBottomSheet(onDismissRequest = onDismiss, scrimColor = scrimFor(video.stockProcessing)) {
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
            if (video.canMirror) {
                SwitchRow("Mirror saved video", settings.mirror) { video.update(settings.copy(mirror = it)) }
            }
            if (video.lens?.canTurnOffProcessing == true) {
                ProcessingRows(camera, video.stockProcessing, onEditLook) {
                    video.update(settings.copy(stockProcessing = it))
                }
                if (video.reducedEffects.isNotEmpty()) Text(
                    "Off to keep up the frame rate: ${video.reducedEffects.joinToString { it.label }}. " +
                        "Lite profiles are faster.",
                    style = MaterialTheme.typography.bodySmall
                )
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

/** Not dimmed while a profile can be picked, so its colours can be judged in the viewfinder. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun scrimFor(stock: Boolean) = if (stock) BottomSheetDefaults.ScrimColor else Color.Transparent

/** Each mode has its own [stock] switch, but the profile and the presets are the same. */
@Composable
private fun ProcessingRows(camera: PhotoCamera, stock: Boolean, onEditLook: () -> Unit, onStock: (Boolean) -> Unit) {
    SwitchRow("Stock processing", stock, onStock)
    if (stock) return
    ProfileRow(camera.profiles, camera.selectedProfile) {
        camera.update(camera.settings.copy(profileId = it.id))
    }
    PresetActions(camera, onEditLook)
}

private fun durationLabel(minutes: Int) =
    if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
