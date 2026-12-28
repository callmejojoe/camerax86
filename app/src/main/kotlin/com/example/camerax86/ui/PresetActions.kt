package com.example.camerax86.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.processing.CustomProfile
import com.example.camerax86.settings.PRESET_NAME_LIMIT
import com.example.camerax86.settings.presetNameProblem

private const val LITE = "-lite"

private enum class PresetDialog { SAVE, REPLACE_CUSTOM, RENAME, DELETE }

/** What can be done with the selected profile, in both modes. Nothing for the built-in ones, except Custom. */
@Composable
fun PresetActions(camera: PhotoCamera, onEditLook: () -> Unit) {
    val profile = camera.selectedProfile
    var dialog by rememberSaveable { mutableStateOf<PresetDialog?>(null) }
    val close = { dialog = null }
    val editInCustom = {
        camera.copyToCustom(profile.id)
        onEditLook()
    }

    if (profile.id == CustomProfile.id) SwitchRow("Lite, all sliders use their faster version", camera.settings.look.lite) {
        camera.update(camera.settings.copy(look = camera.settings.look.lite(it)))
    }
    if (profile.id == CustomProfile.id) Row {
        TextButton(onClick = onEditLook) { Text("Edit custom look") }
        TextButton(onClick = { dialog = PresetDialog.SAVE }, enabled = !camera.settings.look.isNeutral) {
            Text("Save as preset")
        }
    } else if (camera.presets.any { it.id == profile.id }) Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = {
            if (camera.customLookUnsaved) dialog = PresetDialog.REPLACE_CUSTOM else editInCustom()
        }) { Text("Edit in Custom") }
        TextButton(onClick = { dialog = PresetDialog.RENAME }) { Text("Rename") }
        TextButton(onClick = { dialog = PresetDialog.DELETE }) { Text("Delete") }
        val liteName = profile.label.take(PRESET_NAME_LIMIT - LITE.length) + LITE
        if (profile.look?.lite != true && presetNameProblem(liteName, camera.profiles) == null) {
            TextButton(onClick = { camera.addLitePreset(liteName, profile) }) { Text("Add lite version") }
        }
    }

    when (dialog) {
        PresetDialog.SAVE -> NameDialog(
            "Save as preset", "",
            problem = { presetNameProblem(it, camera.profiles) }, onConfirm = camera::savePreset, close
        )
        PresetDialog.REPLACE_CUSTOM -> AlertDialog(
            onDismissRequest = close,
            title = { Text("Replace your custom look?") },
            text = { Text("Its current slider values aren't saved as a preset and will be lost.") },
            confirmButton = {
                TextButton(onClick = {
                    close()
                    editInCustom()
                }) { Text("Replace") }
            },
            dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
        )
        PresetDialog.RENAME -> NameDialog(
            "Rename preset", profile.label,
            problem = { name -> presetNameProblem(name, camera.profiles.filter { it.id != profile.id }) },
            onConfirm = { camera.renamePreset(profile.id, it) }, close
        )
        PresetDialog.DELETE -> AlertDialog(
            onDismissRequest = close,
            title = { Text("Delete ${profile.label}?") },
            text = { Text("Photos and videos you already took with it stay as they are.") },
            confirmButton = {
                TextButton(onClick = {
                    close()
                    camera.deletePreset(profile.id)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
        )
        null -> Unit
    }
}

@Composable
private fun NameDialog(
    title: String, initial: String, problem: (String) -> String?, onConfirm: (String) -> Unit, onDismiss: () -> Unit
) {
    var name by rememberSaveable { mutableStateOf(initial) }
    val wrong = problem(name)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name, { name = it }, Modifier.focusRequester(focus),
                label = { Text("Name") },
                // An empty field speaks for itself.
                isError = wrong != null && name.isNotEmpty(),
                supportingText = { if (name.isNotEmpty()) wrong?.let { Text(it) } },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(enabled = wrong == null, onClick = {
                onDismiss()
                onConfirm(name)
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
