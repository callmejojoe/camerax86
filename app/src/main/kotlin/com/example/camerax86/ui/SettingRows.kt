package com.example.camerax86.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.camerax86.camera.mbpsLabel
import com.example.camerax86.processing.Lut
import com.example.camerax86.processing.ProcessingProfile
import com.example.camerax86.settings.AccentColor
import kotlin.math.abs

/** Snaps to [steps]. Hidden if the encoder leaves no choice. */
@Composable
fun BitrateRow(steps: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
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
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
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
fun AccentRow(selected: AccentColor, onSelect: (AccentColor) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Accent", Modifier.weight(1f))
        AccentColor.entries.forEach { accent ->
            val isSelected = accent == selected
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .selectable(isSelected, role = Role.RadioButton) { onSelect(accent) }
                    .semantics { contentDescription = accent.label }
                    .border(2.dp, if (isSelected) accent.main else Color.Transparent, CircleShape)
                    .padding(6.dp)
                    .background(accent.main, CircleShape)
            )
        }
    }
}

@Composable
fun ProfileRow(profiles: List<ProcessingProfile>, selected: ProcessingProfile, onSelect: (ProcessingProfile) -> Unit) =
    LongChipRow("Profile", profiles, selected.id, { it.id }, { it.label }, onSelect)

/** Null stands for none. */
@Composable
fun LutRow(luts: List<Lut>, selected: Lut?, onSelect: (Lut?) -> Unit) =
    LongChipRow("LUT", listOf(null) + luts, selected?.id.orEmpty(), { it?.id.orEmpty() }, { it?.name ?: "None" }, onSelect)

/** Scrolls sideways, because there can be more than fit. */
@Composable
private fun <T> LongChipRow(
    name: String, options: List<T>, selectedId: String, idOf: (T) -> String, labelOf: (T) -> String, onSelect: (T) -> Unit
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.padding(end = 16.dp))
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
        ) {
            options.forEach {
                key(idOf(it)) {
                    val isSelected = idOf(it) == selectedId
                    val place = remember { BringIntoViewRequester() }
                    LaunchedEffect(isSelected) { if (isSelected) place.bringIntoView() }
                    FilterChip(
                        isSelected, onClick = { onSelect(it) }, label = { Text(labelOf(it)) },
                        Modifier.bringIntoViewRequester(place)
                    )
                }
            }
        }
    }
}

@Composable
fun <T> ChipRow(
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
