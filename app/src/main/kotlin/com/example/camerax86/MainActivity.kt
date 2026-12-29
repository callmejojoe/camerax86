package com.example.camerax86

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import com.example.camerax86.photo.PhotoCamera
import com.example.camerax86.ui.CameraApp
import com.example.camerax86.ui.CaptureMode
import com.example.camerax86.ui.modeFor
import com.example.camerax86.video.VideoCamera
import kotlinx.coroutines.launch

open class MainActivity : ComponentActivity() {
    /** True on the lock screen, where older photos are nobody's business. */
    protected open val onlyNewPhotos = false

    private val camera by lazy { PhotoCamera(this, onlyNewPhotos) }
    private val video by lazy {
        VideoCamera(
            this, selectedProfile = { camera.selectedProfile }, selectedLook = { camera.selectedLook }, place = { camera.place },
            onSaved = camera.gallery::refresh
        )
    }

    /** What another app or a shortcut wants to open, until the camera screen has done it. */
    private var requestedMode by mutableStateOf<CaptureMode?>(null)

    /** Set by the camera screen while the volume buttons should act as the shutter. */
    private var onShutterKey: (() -> Unit)? = null

    private val askPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) start() else finish()
        }

    /** Video works without it, only silently. */
    private val askMicrophone =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            AppLog.write(LogLevel.INFO, "App", "Microphone ${if (ok) "allowed" else "denied"}")
            video.refreshStatus()
        }
    private var askedMicrophone = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        AppLog.write(
            LogLevel.INFO, "App",
            "Started on ${Build.MANUFACTURER} ${Build.MODEL}, API ${Build.VERSION.SDK_INT}"
        )
        // Light bar icons, since the whole UI is black.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
        if (savedInstanceState == null) requestedMode = modeFor(intent.action)
        // Asking takes a moment, even if the answer is known.
        if (isAllowed(Manifest.permission.CAMERA)) start() else askPermission.launch(Manifest.permission.CAMERA)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        modeFor(intent.action)?.let { requestedMode = it }
    }

    private fun start() {
        camera.start(this)
        video.start(this)
        setContent {
            CameraApp(
                camera, video, requestedMode, onModeOpened = { requestedMode = null },
                ::askMicrophoneOnce, setShutterKey = { onShutterKey = it }
            )
        }
    }

    private fun askMicrophoneOnce() {
        if (askedMicrophone) return
        askedMicrophone = true
        if (!isAllowed(Manifest.permission.RECORD_AUDIO)) askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun isAllowed(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val shutter = onShutterKey.takeIf { isVolumeKey(keyCode) }
            ?: return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) shutter() // holding the button counts as one press
        return true
    }

    // Swallowed too, otherwise releasing the button still plays the volume sound.
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        (onShutterKey != null && isVolumeKey(keyCode)) || super.onKeyUp(keyCode, event)

    private fun isVolumeKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
}
