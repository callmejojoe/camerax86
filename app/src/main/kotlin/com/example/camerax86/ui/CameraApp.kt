package com.example.camerax86.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.settings.AccentColor
import com.example.camerax86.video.VideoCamera

/** Everything selected or active reads the accent from here, as the primary colour. */
private fun colorsFor(accent: AccentColor) = darkColorScheme(
    primary = accent.main,
    onPrimary = Color.Black,
    // Selected chips and the unfilled part of sliders, which are purple by default.
    secondaryContainer = accent.container,
    onSecondaryContainer = accent.onContainer
)

/** The camera, with the log screen on top when it's open. */
@Composable
fun CameraApp(
    camera: PhotoCamera,
    video: VideoCamera,
    requestedMode: CaptureMode?,
    onModeOpened: () -> Unit,
    askMicrophone: () -> Unit,
    setShutterKey: ((() -> Unit)?) -> Unit
) {
    var showLogs by rememberSaveable { mutableStateOf(false) }
    val accent = camera.settings.accent
    MaterialTheme(remember(accent) { colorsFor(accent) }) {
        CameraScreen(
            camera, video, requestedMode, onModeOpened, active = !showLogs, askMicrophone, setShutterKey, onOpenLogs = { showLogs = true }
        )
        if (showLogs) LogScreen(onClose = { showLogs = false })
    }
}
