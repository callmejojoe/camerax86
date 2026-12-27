package com.example.camerax86

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResolutionSheet(camera: PhotoCamera, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth()) {
            items(camera.photoSizes) { size ->
                SizeRow(
                    megapixelLabel(size.width, size.height), size.width, size.height,
                    selected = size == camera.photoSize
                ) {
                    camera.selectSize(size)
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun SizeRow(name: String, width: Int, height: Int, selected: Boolean, onClick: () -> Unit) {
    val color =
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(name, Modifier.weight(1f), color)
        Text(ratioLabel(width, height), Modifier.weight(1f), color)
        Text("$width × $height", color = color)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(camera: PhotoCamera, onOpenLogs: () -> Unit, onDismiss: () -> Unit) {
    val settings = camera.settings
    ModalBottomSheet(onDismissRequest = onDismiss) {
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
            SwitchRow("Grid", settings.grid) { camera.update(settings.copy(grid = it)) }
            TextButton(onClick = onOpenLogs) { Text("View logs") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoSizeSheet(video: VideoCamera, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth()) {
            items(video.options) { option ->
                val note = if (option.experimental) " (test)" else ""
                SizeRow(option.title + note, option.width, option.height, option == video.option) {
                    video.selectOption(option)
                    onDismiss()
                }
            }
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
            BitrateRow(video.bitrates, video.bitrate) { video.update(settings.copy(bitrate = it)) }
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
            if (video.hiddenCount > 0) TextButton(onClick = video::retryHidden) {
                Text("Offer failed options again (${video.hiddenCount})")
            }
            TextButton(onClick = onOpenLogs) { Text("View logs") }
        }
    }
}

private fun durationLabel(minutes: Int) =
    if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"

/** Snaps to [steps]. Hidden if the encoder leaves no choice. */
@Composable
private fun BitrateRow(steps: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Bitrate", Modifier.weight(1f))
        if (steps.size > 1) Slider(
            selected.toFloat(),
            { position -> onSelect(steps.minBy { abs(it - position) }) },
            Modifier.weight(2f).semantics { contentDescription = "Bitrate" },
            valueRange = steps.first().toFloat()..steps.last().toFloat()
        )
        Text(mbpsLabel(selected), Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun <T> ChipRow(
    label: String,
    options: List<T>,
    selected: T,
    text: (T) -> String,
    onSelect: (T) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f))
        options.forEach {
            FilterChip(it == selected, onClick = { onSelect(it) }, label = { Text(text(it)) })
        }
    }
}
