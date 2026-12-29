package com.example.camerax86.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.compose.ui.graphics.Color
import androidx.core.content.edit
import com.example.camerax86.camera.NoiseReduction
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import com.example.camerax86.photo.ShotMode
import com.example.camerax86.processing.LutStore
import com.example.camerax86.processing.NoProfile
import com.example.camerax86.processing.Look
import com.example.camerax86.processing.LookProperty
import java.io.File

enum class FlashMode(val label: String, val cameraX: Int) {
    OFF("Off", ImageCapture.FLASH_MODE_OFF),
    AUTO("Auto", ImageCapture.FLASH_MODE_AUTO),
    ON("On", ImageCapture.FLASH_MODE_ON)
}

enum class PhotoFormat(val mimeType: String, val extension: String) {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    DNG("image/x-adobe-dng", "dng")
}

/** What CameraX aims for when it takes a photo. */
enum class CapturePriority(val label: String, val cameraX: Int) {
    /** Takes the photo right away and compresses it slightly more. */
    FAST("Fast", ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY),
    /** May wait for focus and exposure first. */
    QUALITY("Best quality", ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
}

enum class ShutterTimer(val seconds: Int) { OFF(0), THREE(3), TEN(10) }

/** Presets for everything selected or active. The first one is also in the launcher icon. */
enum class AccentColor(
    val label: String,
    val main: Color,
    /** Selected chips and the unfilled part of sliders. */
    val container: Color,
    val onContainer: Color
) {
    PEACH("Peach", Color(0xFFFFB38A), Color(0xFF5C4033), Color(0xFFFFDCC8)),
    LEMON("Lemon", Color(0xFFFFD966), Color(0xFF574A1F), Color(0xFFFFEFBF)),
    MINT("Mint", Color(0xFF8FE3B8), Color(0xFF2B5140), Color(0xFFCBF5DE)),
    SKY("Sky", Color(0xFF8CC8FF), Color(0xFF2B4A63), Color(0xFFCFE7FF)),
    LILAC("Lilac", Color(0xFFCDB4FF), Color(0xFF483C66), Color(0xFFE9DEFF)),
    ROSE("Rose", Color(0xFFFF9DB5), Color(0xFF5E3441), Color(0xFFFFD6E0))
}

/**
 * What the user picked. It may ask for something the current lens can't do (flash on the front,
 * say), so read the effective values from [PhotoCamera] instead of using these directly.
 */
data class CameraSettings(
    val facing: Int = CameraSelector.LENS_FACING_BACK,
    /** Photo size per lens facing. No entry means the largest one. */
    val sizes: Map<Int, Size> = emptyMap(),
    val format: PhotoFormat = PhotoFormat.JPEG,
    val capturePriority: CapturePriority = CapturePriority.FAST,
    val stockProcessing: Boolean = true,
    /** What the phone does by itself. */
    val noiseReduction: NoiseReduction = NoiseReduction.HIGH_QUALITY,
    val profileId: String = NoProfile.id,
    val flash: FlashMode = FlashMode.OFF,
    val timer: ShutterTimer = ShutterTimer.OFF,
    val mirrorSelfie: Boolean = false,
    val grid: Boolean = false,
    val accent: AccentColor = AccentColor.PEACH,
    // new in CameraSettings
    val look: Look = Look(),
    /** Comes after the profile. Null for none. */
    val lutId: String? = null,
    val shotMode: ShotMode = ShotMode.NORMAL,
    /** Looks for QR codes in the viewfinder. */
    val scanCodes: Boolean = false,
    /** Stores where photos and videos were taken in the files themselves. */
    val saveLocation: Boolean = false
) {
    /** True if switching between the two needs the camera to be set up again. */
    fun needsRebind(other: CameraSettings) = this != withCameraSetupOf(other)

    /** Takes only the parts that can fail to bind, keeping timer, grid and so on. */
    fun withCameraSetupOf(other: CameraSettings) = copy(
        facing = other.facing,
        sizes = other.sizes,
        format = other.format,
        capturePriority = other.capturePriority,
        stockProcessing = other.stockProcessing,
        noiseReduction = other.noiseReduction,
        shotMode = other.shotMode,
        scanCodes = other.scanCodes
    )
}

/** Older versions had no setting for it, but turned it off together with the stock processing. */
fun SharedPreferences.readNoiseReduction(default: NoiseReduction): NoiseReduction =
    NoiseReduction.entries.find { it.name == getString("noise_reduction", null) }
        ?: if (getBoolean("stock", true)) default else NoiseReduction.OFF

fun SharedPreferences.readLook(): Look {
    // Older versions had three sliders, with other scales.
    val old = mapOf(
        LookProperty.SATURATION to (getFloat("saturation", 1f) - 1) * 100,
        LookProperty.CONTRAST to (getFloat("contrast", 1f) - 1) * 200,
        LookProperty.TEMPERATURE to getFloat("warmth", 0f) * 500
    )
    return Look(*LookProperty.entries.map { it to getFloat("look_${it.key}", old[it] ?: it.neutral) }.toTypedArray())
        .lite(getBoolean("look_lite", false))
}

fun SharedPreferences.Editor.putLook(look: Look) {
    LookProperty.entries.forEach { putFloat("look_${it.key}", look[it]) }
    putBoolean("look_lite", look.lite)
    listOf("saturation", "contrast", "warmth").forEach(::remove)
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("camera", Context.MODE_PRIVATE)
    private val facings = listOf(CameraSelector.LENS_FACING_BACK, CameraSelector.LENS_FACING_FRONT)
    val presets = PresetStore(prefs)
    val luts = LutStore(File(context.filesDir, "luts")) {
        AppLog.write(LogLevel.ERROR, "LUT", "Couldn't read a stored LUT: $it")
    }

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
            capturePriority = enumPref("capture_priority", default.capturePriority),
            stockProcessing = prefs.getBoolean("stock", default.stockProcessing),
            noiseReduction = prefs.readNoiseReduction(default.noiseReduction),
            profileId = prefs.getString("profile", null) ?: default.profileId,
            flash = enumPref("flash", default.flash),
            timer = enumPref("timer", default.timer),
            mirrorSelfie = prefs.getBoolean("mirror", default.mirrorSelfie),
            grid = prefs.getBoolean("grid", default.grid),
            accent = enumPref("accent", default.accent),
            // new in load()
            look = prefs.readLook(),
            lutId = prefs.getString("lut", null),
            shotMode = enumPref("shot_mode", default.shotMode),
            scanCodes = prefs.getBoolean("scan_codes", default.scanCodes),
            saveLocation = prefs.getBoolean("save_location", default.saveLocation)
        )
    }

    fun save(s: CameraSettings) = prefs.edit {
        putInt("facing", s.facing)
        facings.forEach { putString("size_$it", s.sizes[it]?.toString()) }
        putString("format", s.format.name)
        putString("capture_priority", s.capturePriority.name)
        putBoolean("stock", s.stockProcessing)
        putString("noise_reduction", s.noiseReduction.name)
        putString("profile", s.profileId)
        putString("flash", s.flash.name)
        putString("timer", s.timer.name)
        putBoolean("mirror", s.mirrorSelfie)
        putBoolean("grid", s.grid)
        putString("accent", s.accent.name)
        // new in save()
        putLook(s.look)
        putString("lut", s.lutId)
        putString("shot_mode", s.shotMode.name)
        putBoolean("scan_codes", s.scanCodes)
        putBoolean("save_location", s.saveLocation)
    }

    /** Null until the RAW test has run for this camera. [key] should change with the firmware. */
    fun rawTestResult(key: String): Boolean? =
        if (prefs.contains("raw_$key")) prefs.getBoolean("raw_$key", false) else null

    fun saveRawTestResult(key: String, passed: Boolean) =
        prefs.edit { putBoolean("raw_$key", passed) }

    private inline fun <reified T : Enum<T>> enumPref(key: String, default: T): T =
        prefs.getString(key, null)?.let { name -> enumValues<T>().find { it.name == name } } ?: default
}






