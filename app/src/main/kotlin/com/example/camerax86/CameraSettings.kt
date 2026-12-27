package com.example.camerax86

import android.content.Context
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.core.content.edit

enum class FlashMode(val label: String, val cameraX: Int) {
    OFF("Off", ImageCapture.FLASH_MODE_OFF),
    AUTO("Auto", ImageCapture.FLASH_MODE_AUTO),
    ON("On", ImageCapture.FLASH_MODE_ON)
}

enum class PhotoFormat(val mimeType: String) {
    JPEG("image/jpeg"),
    PNG("image/png"),
    DNG("image/x-adobe-dng")
}

enum class ShutterTimer(val seconds: Int) { OFF(0), THREE(3), TEN(10) }

/**
 * What the user picked. It may ask for something the current lens can't do (flash on the front,
 * say), so read the effective values from [PhotoCamera] instead of using these directly.
 */
data class CameraSettings(
    val facing: Int = CameraSelector.LENS_FACING_BACK,
    /** Photo size per lens facing. No entry means the largest one. */
    val sizes: Map<Int, Size> = emptyMap(),
    val format: PhotoFormat = PhotoFormat.JPEG,
    val stockProcessing: Boolean = true,
    val profileId: String = NoProfile.id,
    val flash: FlashMode = FlashMode.OFF,
    val timer: ShutterTimer = ShutterTimer.OFF,
    val mirrorSelfie: Boolean = false,
    val grid: Boolean = false
) {
    /** True if switching between the two needs the camera to be set up again. */
    fun needsRebind(other: CameraSettings) = this != withCameraSetupOf(other)

    /** Takes only the parts that can fail to bind, keeping timer, grid and so on. */
    fun withCameraSetupOf(other: CameraSettings) = copy(
        facing = other.facing,
        sizes = other.sizes,
        format = other.format,
        stockProcessing = other.stockProcessing
    )
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("camera", Context.MODE_PRIVATE)
    private val facings = listOf(CameraSelector.LENS_FACING_BACK, CameraSelector.LENS_FACING_FRONT)

    fun load(): CameraSettings {
        val default = CameraSettings()
        return CameraSettings(
            facing = prefs.getInt("facing", default.facing),
            sizes = facings.mapNotNull { facing ->
                prefs.getString("size_$facing", null)
                    ?.let { runCatching { Size.parseSize(it) }.getOrNull() }
                    ?.let { facing to it }
            }.toMap(),
            format = enumPref("format", default.format),
            stockProcessing = prefs.getBoolean("stock", default.stockProcessing),
            profileId = prefs.getString("profile", null) ?: default.profileId,
            flash = enumPref("flash", default.flash),
            timer = enumPref("timer", default.timer),
            mirrorSelfie = prefs.getBoolean("mirror", default.mirrorSelfie),
            grid = prefs.getBoolean("grid", default.grid)
        )
    }

    fun save(s: CameraSettings) = prefs.edit {
        putInt("facing", s.facing)
        facings.forEach { putString("size_$it", s.sizes[it]?.toString()) }
        putString("format", s.format.name)
        putBoolean("stock", s.stockProcessing)
        putString("profile", s.profileId)
        putString("flash", s.flash.name)
        putString("timer", s.timer.name)
        putBoolean("mirror", s.mirrorSelfie)
        putBoolean("grid", s.grid)
    }

    /** Null until the RAW test has run for this camera. [key] should change with the firmware. */
    fun rawTestResult(key: String): Boolean? =
        if (prefs.contains("raw_$key")) prefs.getBoolean("raw_$key", false) else null

    fun saveRawTestResult(key: String, passed: Boolean) =
        prefs.edit { putBoolean("raw_$key", passed) }

    private inline fun <reified T : Enum<T>> enumPref(key: String, default: T): T =
        prefs.getString(key, null)?.let { name -> enumValues<T>().find { it.name == name } } ?: default
}
