package com.example.camerax86.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camerax86.processing.Look
import com.example.camerax86.processing.LookGroup
import com.example.camerax86.processing.LookProperty
import kotlin.math.abs
import kotlin.math.roundToInt

/** Takes the place of the shutter row, so the viewfinder stays in sight. The volume keys still work. */
@Composable
fun LookEditor(look: Look, onChange: (Look) -> Unit, onDone: () -> Unit) {
    var group by rememberSaveable { mutableStateOf(LookGroup.TONE) }
    Column(Modifier.fillMaxWidth().background(Color.Black).padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LookGroup.entries.forEach {
                Text(
                    it.label,
                    Modifier
                        .selectable(it == group, role = Role.Tab) { group = it }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    if (it == group) MaterialTheme.colorScheme.primary else DimmedWhite,
                    fontSize = 14.sp
                )
            }
            Spacer(Modifier.weight(1f))
            val narrow = PaddingValues(horizontal = 8.dp)
            TextButton(onClick = { onChange(Look().lite(look.lite)) }, enabled = look.lite(false) != Look(), contentPadding = narrow) {
                Text("Reset")
            }
            TextButton(onClick = onDone, contentPadding = narrow) { Text("Done") }
        }
        // The same height for every group, or the viewfinder would jump.
        key(group) {
            Column(Modifier.height(176.dp).verticalScroll(rememberScrollState())) {
                LookProperty.entries.filter { it.group == group }.forEach { property ->
                    PropertyRow(property, look[property]) { onChange(look.with(property, it)) }
                }
                if (group == LookGroup.DETAIL) Text(
                    "Sharpness is measured in pixels of the photo or video, so the viewfinder barely shows it.",
                    Modifier.padding(vertical = 8.dp), DimmedWhite, fontSize = 12.sp
                )
            }
        }
    }
}

/** Tapping the value makes it neutral again. */
@Composable
private fun PropertyRow(property: LookProperty, value: Float, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(property.label, Modifier.width(92.dp), Color.White, fontSize = 13.sp)
        Slider(
            value, { onChange(property.snap(it)) },
            Modifier.weight(1f).semantics { contentDescription = property.label },
            valueRange = property.range
        )
        Text(
            property.format(value),
            Modifier
                .width(60.dp)
                .clickable(onClickLabel = "Reset ${property.label}") { onChange(property.neutral) }
                .padding(vertical = 8.dp),
            if (value == property.neutral) DimmedWhite else MaterialTheme.colorScheme.primary,
            fontSize = 13.sp, textAlign = TextAlign.End
        )
    }
}

/** To the next step, and to neutral when close, because a finger can't hit that exactly. */
fun LookProperty.snap(position: Float): Float {
    val near = (range.endInclusive - range.start) * 0.015f
    return if (abs(position - neutral) < near) neutral else (position / step).roundToInt() * step
}

fun LookProperty.format(value: Float): String = when (this) {
    LookProperty.EXPOSURE -> if (value == 0f) "0 EV" else "%+.2f EV".format(value)
    LookProperty.SHARPNESS_RADIUS -> "%.1f px".format(value)
    else -> if (value.roundToInt() == 0) "0" else "%+d".format(value.roundToInt())
}
