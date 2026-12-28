package com.example.camerax86.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Shared by the parts of the camera screen.

val DimmedWhite = Color.White.copy(alpha = 0.6f)
val PillBackground = Color.Black.copy(alpha = 0.55f)

@Composable
fun Pill(text: String, modifier: Modifier, color: Color = Color.White) = Text(
    text,
    modifier.background(PillBackground, CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
    color,
    fontSize = 13.sp,
    fontWeight = FontWeight.Medium,
    textAlign = TextAlign.Center
)
