package com.example.camerax86.capabilities

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.ColorSpaceTransform
import android.util.DisplayMetrics
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.ImageCapture
import com.example.camerax86.camera.Light
import com.example.camerax86.camera.NoiseReduction
import com.example.camerax86.camera.WhiteBalanceModel
import com.example.camerax86.camera.modelFrom
import com.example.camerax86.camera.referenceFor
import com.example.camerax86.logging.edgeName
import com.example.camerax86.logging.noiseReductionName
import com.example.camerax86.settings.FlashMode
import com.example.camerax86.settings.PhotoFormat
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
    /** How much one step of [evRange] is. */
    val evStep: Float,
    /** Null, like [shutterRange], unless the lens lets apps set the exposure themselves. */
    val isoRange: IntRange?,
    /** In nanoseconds. */
    val shutterRange: LongRange?,
    val canFocus: Boolean,
    /** In dioptres. Null unless the lens lets apps set the distance themselves. */
    val nearestFocus: Float?,
    /** False if its distances are only numbers, not real ones. */
    val focusInMetres: Boolean,
    val canMeterExposure: Boolean,
    /** On a spot in the picture. */
    val canLockExposure: Boolean,
    /** As it is, wherever that was measured. */
    val hasExposureLock: Boolean,
    val canLockWhiteBalance: Boolean,
    /** Null unless the lens lets apps set white balance themselves. */
    val whiteBalanceModel: WhiteBalanceModel?,
    /** The camera's own settings for kinds of light. */
    val lights: List<Light>,
    val noiseReductions: List<NoiseReduction>,
    val canTurnOffEdge: Boolean,
    /** RAW is advertised. Whether it really works is decided by a test capture. */
    val claimsRaw: Boolean,
    /** Everything above in readable form, for the log. */
    val report: String
) {
    val canTurnOffProcessing get() = NoiseReduction.OFF in noiseReductions || canTurnOffEdge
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
    val isos = get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
    val shutters = get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    val manual = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities &&
        CameraMetadata.CONTROL_AE_MODE_OFF in ae && isos != null && shutters != null
    val nearest = get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    val calibration = get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
    val manualFocus = nearest > 0 && CameraMetadata.CONTROL_AF_MODE_OFF in af &&
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities
    val claimsRaw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capabilities &&
        rawSizes.isNotEmpty() && ImageCapture.OUTPUT_FORMAT_RAW in formats
    val zoom = info.zoomState.value

    val awb = modes(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
    val awbLock = get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
    val manualColours = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in capabilities &&
        CameraMetadata.CONTROL_AWB_MODE_OFF in awb
    val measured = modelFrom(
        referenceFor(
            get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1),
            get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)?.toList()
        ),
        referenceFor(
            get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt(),
            get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)?.toList()
        )
    )

    val noiseReductions = NoiseReduction.entries.filter { it.mode in noise }

    return LensCaps(
        cameraId = camera2.cameraId,
        facing = info.lensFacing,
        photoSizes = photoSizes,
        rawSizes = rawSizes,
        sensorRatio = sensor?.let { it.width().toFloat() / it.height() } ?: (4f / 3f),
        flashModes = flashModes,
        evRange = evRange,
        evStep = evStep,
        isoRange = if (manual) isos.lower..isos.upper else null,
        shutterRange = if (manual) shutters.lower..shutters.upper else null,
        canFocus = afRegions > 0 && CameraMetadata.CONTROL_AF_MODE_AUTO in af,
        nearestFocus = nearest.takeIf { manualFocus },
        focusInMetres = calibration == CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE ||
            calibration == CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED,
        canMeterExposure = aeRegions > 0,
        canLockExposure = aeRegions > 0 && aeLock,
        hasExposureLock = aeLock,
        canLockWhiteBalance = awbLock,
        whiteBalanceModel = if (manualColours) measured ?: WhiteBalanceModel.Typical else null,
        lights = Light.entries.filter { it.mode in awb },
        noiseReductions = noiseReductions,
        canTurnOffEdge = CameraMetadata.EDGE_MODE_OFF in edge,
        claimsRaw = claimsRaw,
        report = """
            facing=${if (info.lensFacing == 0) "front" else "back"}
            hardware level=${get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}
            capabilities=$capabilities
            noise reduction=${noise.map(::noiseReductionName)}, ${
                if (noiseReductions.size > 1) "offered=$noiseReductions" else "not offered because there's no choice"
            }
            edge=${edge.map(::edgeName)}
            AF modes=$af, AF regions=$afRegions
            manual focus=${
                when {
                    manualFocus -> "0..$nearest, calibration=$calibration"
                    nearest <= 0 -> "not offered because the focus is fixed"
                    else -> "not offered because the lens doesn't allow it"
                }
            }
            AE modes=$ae, AE regions=$aeRegions, AE lock=$aeLock
            flash unit=$flashUnit, offered=$flashModes
            EV=$evRange step $evStep
            ISO=$isos, shutter=$shutters ns, manual exposure=$manual
            AWB modes=$awb, AWB lock=$awbLock, manual=$manualColours, temperatures ${
                if (measured != null) "measured" else "estimated, this lens has no calibration"
            }
            zoom=${zoom?.minZoomRatio}..${zoom?.maxZoomRatio}
            FPS=${get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.joinToString()}
            RAW advertised=$claimsRaw, RAW sizes=$rawSizes
            JPEG sizes=$photoSizes
        """.trimIndent()
    )
}

/** Row by row. */
private fun ColorSpaceTransform.toList() =
    (0..2).flatMap { row -> (0..2).map { column -> getElement(column, row).toFloat() } }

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
