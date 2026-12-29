package com.example.camerax86.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.camerax86.canOfferQuickTile
import com.example.camerax86.location.PlaceFinder
import com.example.camerax86.offerQuickTile
import com.example.camerax86.processing.Lut
import com.example.camerax86.camera.NoiseReduction
import com.example.camerax86.capabilities.LensCaps
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.settings.CapturePriority
import com.example.camerax86.settings.PhotoFormat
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
            ChipRow("Capture", CapturePriority.entries, settings.capturePriority, { it.label }) {
                camera.update(settings.copy(capturePriority = it))
            }
            NoiseReductionRow(camera.lens, camera.noiseReduction) {
                camera.update(settings.copy(noiseReduction = it))
            }
            if (camera.lens?.canTurnOffProcessing == true) {
                ProcessingRows(camera, camera.stockProcessing, onEditLook, camera.format != PhotoFormat.DNG) {
                    camera.update(settings.copy(stockProcessing = it))
                }
            }
            if (camera.canMirror) {
                SwitchRow("Mirror selfies", settings.mirrorSelfie) {
                    camera.update(settings.copy(mirrorSelfie = it))
                }
            }

            SwitchRow("Scan QR codes", settings.scanCodes) { camera.update(settings.copy(scanCodes = it)) }
            LocationRow(camera)
            SwitchRow("Grid", settings.grid) { camera.update(settings.copy(grid = it)) }
            AccentRow(settings.accent) { camera.update(settings.copy(accent = it)) }
            QuickTileButton()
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
            // A short name, because three chips leave little room for it.
            if (video.stabilisations.isNotEmpty()) {
                ChipRow("Steady video", video.stabilisations, video.stabilisation, { it.label }) {
                    video.update(settings.copy(stabilisation = it))
                }
            }
            if (video.canMirror) {
                SwitchRow("Mirror saved video", settings.mirror) { video.update(settings.copy(mirror = it)) }
            }
            NoiseReductionRow(video.lens, video.noiseReduction) {
                video.update(settings.copy(noiseReduction = it))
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
            LocationRow(camera)
            SwitchRow("Grid", camera.settings.grid) { camera.update(camera.settings.copy(grid = it)) }
            AccentRow(camera.settings.accent) { camera.update(camera.settings.copy(accent = it)) }
            if (video.failedCount > 0) TextButton(onClick = video::forgetFailures) {
                Text("Forget failed attempts (${video.failedCount})")
            }
            QuickTileButton()
            TextButton(onClick = onOpenLogs) { Text("View logs") }
        }
    }
}

/** Not dimmed while a profile can be picked, so its colours can be judged in the viewfinder. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun scrimFor(stock: Boolean) = if (stock) BottomSheetDefaults.ScrimColor else Color.Transparent

/** The camera's own, with or without stock processing. Hidden if the lens leaves no choice. */
@Composable
private fun NoiseReductionRow(lens: LensCaps?, selected: NoiseReduction?, onSelect: (NoiseReduction) -> Unit) {
    val offered = lens?.noiseReductions.orEmpty()
    if (offered.size > 1) ChipRow("Noise reduction", offered, selected, { it?.label.orEmpty() }) { it?.let(onSelect) }
}

/** Each mode has its own [stock] switch, but the profile and the presets are the same. */
@Composable
private fun ProcessingRows(
    camera: PhotoCamera, stock: Boolean, onEditLook: () -> Unit, usesProfile: Boolean = true, onStock: (Boolean) -> Unit
) {
    SwitchRow("Stock processing", stock, onStock)
    if (stock) return
    if (!usesProfile) return Text("Profiles don't change DNG files", style = MaterialTheme.typography.bodySmall)
    ProfileRow(camera.profiles, camera.selectedProfile) {
        camera.update(camera.settings.copy(profileId = it.id))
    }
    PresetActions(camera, onEditLook)
    LutRows(camera)
}

/** The LUT comes after the profile, also if that is None. */
@Composable
private fun LutRows(camera: PhotoCamera) {
    val selected = camera.selectedLut
    var deleting by remember { mutableStateOf<Lut?>(null) }
    // Few apps know the type of .cube files, so everything has to be on offer.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(camera::importLut)
    }
    if (camera.luts.isNotEmpty()) LutRow(camera.luts, selected) {
        camera.update(camera.settings.copy(lutId = it?.id))
    }
    Row {
        TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Import LUT (.cube)") }
        if (selected != null) TextButton(onClick = { deleting = selected }) { Text("Delete LUT") }
    }
    deleting?.let { lut ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${lut.name}?") },
            text = { Text("Photos and videos you already took with it stay as they are.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    camera.deleteLut(lut)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}

/** For photos and videos alike. */
@Composable
private fun LocationRow(camera: PhotoCamera) {
    val asking = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        camera.changeSaveLocation(true) // says so if it still isn't allowed
    }
    SwitchRow("Save location", camera.settings.saveLocation && camera.locationAllowed) { on ->
        if (on && !camera.locationAllowed) asking.launch(PlaceFinder.Permissions) else camera.changeSaveLocation(on)
    }
}

@Composable
private fun QuickTileButton() {
    val context = LocalContext.current
    if (canOfferQuickTile) TextButton(onClick = { offerQuickTile(context) }) { Text("Add Quick Settings tile") }
}

private fun durationLabel(minutes: Int) =
    if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
