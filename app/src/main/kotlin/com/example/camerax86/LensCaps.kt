package com.example.camerax86

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.util.DisplayMetrics
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.ImageCapture
import kotlin.math.abs

/** What one lens reports about itself. The UI only offers what is listed here. */
data class LensCaps(
    val cameraId: String,
    val facing: Int,
    val photoSizes: List<Size>,
    val rawSizes: List<Size>,
    val sensorRatio: Float,
    val flashModes: List<FlashMode>,
    val evRange: Range<Int>,
    val evStep: Float,
    val canFocus: Boolean,
    val canMeterExposure: Boolean,
    val canLockExposure: Boolean,
    val canTurnOffNoiseReduction: Boolean,
    val canTurnOffEdge: Boolean,
    /** RAW is advertised. Whether it really works is decided by a test capture. */
    val claimsRaw: Boolean,
    /** Everything above in readable form, for the log. */
    val report: String
) {
    val canTurnOffProcessing get() = canTurnOffNoiseReduction || canTurnOffEdge
    val hasFlash get() = flashModes.size > 1
    val hasExposureCompensation get() = evRange.lower < evRange.upper

    /** Null if this lens can lock neither focus nor exposure. */
    val lockLabel: String?
        get() = when {
            canFocus && canLockExposure -> "AE/AF LOCK"
            canLockExposure -> "AE LOCK"
            canFocus -> "AF LOCK"
            else -> null
        }

    fun sizesFor(format: PhotoFormat) = if (format == PhotoFormat.DNG) rawSizes else photoSizes
}

@OptIn(ExperimentalCamera2Interop::class)
fun readLensCaps(info: CameraInfo): LensCaps {
    val camera2 = Camera2CameraInfo.from(info)
    fun <T> get(key: CameraCharacteristics.Key<T>): T? = camera2.getCameraCharacteristic(key)
    fun modes(key: CameraCharacteristics.Key<IntArray>) = get(key)?.toList().orEmpty()

    val streams = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    fun sizes(format: Int): List<Size> =
        (streams?.getOutputSizes(format).orEmpty().toList() +
            streams?.getHighResolutionOutputSizes(format).orEmpty())
            .distinct()
            .sortedByDescending { it.width.toLong() * it.height }

    val photoSizes = sizes(ImageFormat.JPEG)
    val rawSizes = sizes(ImageFormat.RAW_SENSOR)
    val capabilities = modes(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
    val noise = modes(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
    val edge = modes(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
    val af = modes(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
    val ae = modes(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
    val afRegions = get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
    val aeRegions = get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
    val aeLock = get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
    val flashUnit = get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    val evRange = get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
    val evStep = get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
    val sensor = get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
    val formats = ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats

    val flashModes = buildList {
        add(FlashMode.OFF)
        if (flashUnit && CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH in ae) add(FlashMode.AUTO)
        if (flashUnit && CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH in ae) add(FlashMode.ON)
    }
    val claimsRaw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capabilities &&
        rawSizes.isNotEmpty() && ImageCapture.OUTPUT_FORMAT_RAW in formats
    val zoom = info.zoomState.value

    return LensCaps(
        cameraId = camera2.cameraId,
        facing = info.lensFacing,
        photoSizes = photoSizes,
        rawSizes = rawSizes,
        sensorRatio = sensor?.let { it.width().toFloat() / it.height() } ?: (4f / 3f),
        flashModes = flashModes,
        evRange = evRange,
        evStep = evStep,
        canFocus = afRegions > 0 && CameraMetadata.CONTROL_AF_MODE_AUTO in af,
        canMeterExposure = aeRegions > 0,
        canLockExposure = aeRegions > 0 && aeLock,
        canTurnOffNoiseReduction = CameraMetadata.NOISE_REDUCTION_MODE_OFF in noise,
        canTurnOffEdge = CameraMetadata.EDGE_MODE_OFF in edge,
        claimsRaw = claimsRaw,
        report = """
            facing=${if (info.lensFacing == 0) "front" else "back"}
            hardware level=${get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}
            capabilities=$capabilities
            noise reduction=${noise.map(::noiseReductionName)}
            edge=${edge.map(::edgeName)}
            AF modes=$af, AF regions=$afRegions
            AE modes=$ae, AE regions=$aeRegions, AE lock=$aeLock
            flash unit=$flashUnit, offered=$flashModes
            EV=$evRange step $evStep
            zoom=${zoom?.minZoomRatio}..${zoom?.maxZoomRatio}
            FPS=${get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.joinToString()}
            RAW advertised=$claimsRaw, RAW sizes=$rawSizes
            JPEG sizes=$photoSizes
        """.trimIndent()
    )
}

/**
 * Best preview size first: in the wanted shape, then not larger than the screen, then the sharpest.
 */
fun previewOrder(ratio: Float, screen: DisplayMetrics): Comparator<Size> {
    val screenLong = maxOf(screen.widthPixels, screen.heightPixels)
    val screenShort = minOf(screen.widthPixels, screen.heightPixels)
    return compareBy<Size> { abs(it.width.toFloat() / it.height / ratio - 1) > 0.02f }
        .thenBy { it.width > screenLong || it.height > screenShort }
        .thenByDescending { it.width.toLong() * it.height }
}

/** The processing the camera says it really applied to a frame. */
fun describeModes(r: CaptureResult) =
    "noise reduction=${noiseReductionName(r.get(CaptureResult.NOISE_REDUCTION_MODE))}, " +
        "edge=${edgeName(r.get(CaptureResult.EDGE_MODE))}, " +
        "AE state=${r.get(CaptureResult.CONTROL_AE_STATE)}, " +
        "AF state=${r.get(CaptureResult.CONTROL_AF_STATE)}, " +
        "ISO=${r.get(CaptureResult.SENSOR_SENSITIVITY)}, " +
        "exposure=${r.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { it / 1000 }}us"

fun noiseReductionName(mode: Int?) = when (mode) {
    null -> "not reported"
    CameraMetadata.NOISE_REDUCTION_MODE_OFF -> "OFF"
    CameraMetadata.NOISE_REDUCTION_MODE_FAST -> "FAST"
    CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY -> "HIGH_QUALITY"
    CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL -> "MINIMAL"
    CameraMetadata.NOISE_REDUCTION_MODE_ZERO_SHUTTER_LAG -> "ZERO_SHUTTER_LAG"
    else -> mode.toString()
}

fun edgeName(mode: Int?) = when (mode) {
    null -> "not reported"
    CameraMetadata.EDGE_MODE_OFF -> "OFF"
    CameraMetadata.EDGE_MODE_FAST -> "FAST"
    CameraMetadata.EDGE_MODE_HIGH_QUALITY -> "HIGH_QUALITY"
    CameraMetadata.EDGE_MODE_ZERO_SHUTTER_LAG -> "ZERO_SHUTTER_LAG"
    else -> mode.toString()
}

/** "12.4 MP", or two decimals below 1 MP so the small sizes don't all read "0.1 MP". */
fun megapixelLabel(width: Int, height: Int): String {
    val mp = width.toLong() * height / 1_000_000.0
    return (if (mp >= 1) "%.1f MP" else "%.2f MP").format(mp)
}

private val NamedRatios =
    listOf(1 to 1, 5 to 4, 4 to 3, 3 to 2, 16 to 10, 5 to 3, 16 to 9, 2 to 1, 20 to 9, 21 to 9)

/** "4:3" when exact, "~16:9" when within 1% (1920x1088), otherwise "1.90:1". */
fun ratioLabel(width: Int, height: Int): String {
    val long = maxOf(width, height)
    val short = minOf(width, height)
    val ratio = long.toFloat() / short
    NamedRatios.find { (w, h) -> long * h == short * w }?.let { (w, h) -> return "$w:$h" }

    val divisor = gcd(long, short)
    if (long / divisor <= 21) return "${long / divisor}:${short / divisor}"
    return NamedRatios.find { (w, h) -> abs(ratio * h / w - 1) < 0.01f }
        ?.let { (w, h) -> "~$w:$h" }
        ?: "%.2f:1".format(ratio)
}

private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
