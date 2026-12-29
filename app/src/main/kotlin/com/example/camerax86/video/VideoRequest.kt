package com.example.camerax86.video

import android.graphics.Rect
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.os.Build
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import com.example.camerax86.camera.AutoExposureControl
import com.example.camerax86.camera.FocusControl
import com.example.camerax86.camera.ManualExposure
import com.example.camerax86.camera.NoiseReduction
import com.example.camerax86.camera.RequestOptions
import com.example.camerax86.camera.WhiteBalanceControl
import com.example.camerax86.capabilities.VideoCaps
import kotlin.math.roundToInt

/** Every control as it is right now, for the next capture request. */
class RequestControls(
    val zoom: Float,
    /** Null while the camera decides. */
    val exposure: ManualExposure?,
    /** Where focus and exposure are measured, 0..1 in the upright viewfinder. Null for automatic. */
    val focusPoint: Pair<Float, Float>?,
    /** On that point. */
    val exposureLocked: Boolean,
    val torch: Boolean,
    val stabilisation: Stabilisation,
    val stockProcessing: Boolean,
    /** Null to leave it to the camera. */
    val noiseReduction: NoiseReduction?,
    val autoExposure: AutoExposureControl,
    val whiteBalance: WhiteBalanceControl,
    val manualFocus: FocusControl
)

fun buildVideoRequest(
    device: CameraDevice,
    setup: SessionSetup,
    target: Surface,
    controls: RequestControls
): CaptureRequest.Builder {
    val caps = setup.caps
    val lens = caps.lens
    val fps = setup.fps
    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
    request.addTarget(target)
    request.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
    request.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
    if (fps != null) request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
    if (setup.route == FpsRoute.VENDOR) {
        // 1 should mean 60 FPS. That's from memory of MediaTek's own camera app, not documented.
        caps.vendorFpsKey?.let { request.set(it, intArrayOf(1)) }
    }
    controls.exposure?.let {
        // Turns off the FPS range too, so the frame duration has to say how fast to go.
        request.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        request.set(CaptureRequest.SENSOR_SENSITIVITY, it.iso)
        request.set(CaptureRequest.SENSOR_EXPOSURE_TIME, it.shutter)
        request.set(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / (fps?.upper ?: 30))
    }
    val options = object : RequestOptions {
        override fun <T : Any> set(key: CaptureRequest.Key<T>, value: T) = request.set(key, value)
    }
    controls.autoExposure.addTo(options, alsoLocked = controls.exposureLocked)
    controls.whiteBalance.addTo(options)

    if (caps.hasZoomRatio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        request.set(CaptureRequest.CONTROL_ZOOM_RATIO, controls.zoom)
    } else {
        request.set(CaptureRequest.SCALER_CROP_REGION, zoomedArea(caps, controls.zoom))
    }

    val point = controls.focusPoint
    if (point != null) {
        val area = arrayOf(meteringArea(caps, controls.zoom, setup.input, point))
        if (lens.canFocus) request.set(CaptureRequest.CONTROL_AF_REGIONS, area)
        if (lens.canMeterExposure) request.set(CaptureRequest.CONTROL_AE_REGIONS, area)
    }
    if (point != null && lens.canFocus) {
        request.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
    } else if (caps.hasContinuousFocus) {
        request.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
    }
    controls.manualFocus.addTo(options) // last, so it wins over the modes above

    if (caps.hasTorch) request.set(
        CaptureRequest.FLASH_MODE,
        if (controls.torch) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
    )
    if (caps.hasVideoStabilisation) request.set(
        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
        if (controls.stabilisation == Stabilisation.ELECTRONIC) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
        else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
    )
    if (caps.hasOpticalStabilisation) request.set(
        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
        if (controls.stabilisation == Stabilisation.OPTICAL) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
        else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
    )
    controls.noiseReduction?.let { request.set(CaptureRequest.NOISE_REDUCTION_MODE, it.mode) }
    if (!controls.stockProcessing && lens.canTurnOffEdge) {
        request.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
    }
    return request
}

private fun zoomedArea(caps: VideoCaps, zoom: Float): Rect {
    val all = caps.sensorArea
    val width = (all.width() / zoom).roundToInt()
    val height = (all.height() / zoom).roundToInt()
    val left = (all.width() - width) / 2
    val top = (all.height() - height) / 2
    return Rect(left, top, left + width, top + height)
}

private fun meteringArea(caps: VideoCaps, zoom: Float, input: Size, point: Pair<Float, Float>): MeteringRectangle {
    // With a zoom ratio, these coordinates already cover only the zoomed part.
    val area = if (caps.hasZoomRatio) caps.sensorArea else zoomedArea(caps, zoom)
    val front = caps.lens.facing == CameraSelector.LENS_FACING_FRONT
    val (x, y) = viewToSensor(point.first, point.second, caps.sensorOrientation, mirrored = front)
    // The stream is the largest centred part of the area with the input's shape.
    val ratio = input.width.toFloat() / input.height
    val width = minOf(area.width().toFloat(), area.height() * ratio)
    val height = width / ratio
    val half = area.width() / 20
    val centreX = (area.exactCenterX() + (x - 0.5f) * width).toInt().coerceIn(area.left + half, area.right - half)
    val centreY = (area.exactCenterY() + (y - 0.5f) * height).toInt().coerceIn(area.top + half, area.bottom - half)
    return MeteringRectangle(
        Rect(centreX - half, centreY - half, centreX + half, centreY + half), MeteringRectangle.METERING_WEIGHT_MAX
    )
}
