package com.example.camerax86.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.camerax86.camera.megapixelLabel
import com.example.camerax86.camera.ratioLabel
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.video.VideoCamera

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
fun VideoSizeSheet(video: VideoCamera, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth()) {
            video.options.groupBy { it.group }.forEach { (group, options) ->
                item {
                    Text(
                        group.label, Modifier.padding(start = 24.dp, top = 16.dp, bottom = 4.dp),
                        MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge
                    )
                }
                items(options) { option ->
                    val note = if (option.doubt != null) " (test)" else ""
                    SizeRow(option.title + note, option.width, option.height, option == video.option) {
                        video.selectOption(option)
                        onDismiss()
                    }
                }
            }
        }
    }
}
