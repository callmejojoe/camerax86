package com.example.camerax86

import android.util.Size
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResolutionSheet(camera: PhotoCamera, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth()) {
            items(camera.photoSizes) { size ->
                SizeRow(size, selected = size == camera.photoSize) {
                    camera.selectSize(size)
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun SizeRow(size: Size, selected: Boolean, onClick: () -> Unit) {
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
        Text(megapixelLabel(size.width, size.height), Modifier.weight(1f), color)
        Text(ratioLabel(size.width, size.height), Modifier.weight(1f), color)
        Text("${size.width} × ${size.height}", color = color)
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
