package com.example.camerax86.logging

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult

/** The processing the camera says it really applied to a frame. */
fun describeModes(r: CaptureResult) =
    "noise reduction=${noiseReductionName(r.get(CaptureResult.NOISE_REDUCTION_MODE))}, " +
        "edge=${edgeName(r.get(CaptureResult.EDGE_MODE))}, " +
        "AE state=${r.get(CaptureResult.CONTROL_AE_STATE)}, " +
        "AF mode=${r.get(CaptureResult.CONTROL_AF_MODE)} state=${r.get(CaptureResult.CONTROL_AF_STATE)} " +
        "at ${r.get(CaptureResult.LENS_FOCUS_DISTANCE)}, " +
        "ISO=${r.get(CaptureResult.SENSOR_SENSITIVITY)}, " +
        "exposure=${r.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { it / 1000 }}us, " +
        "AWB mode=${r.get(CaptureResult.CONTROL_AWB_MODE)} state=${r.get(CaptureResult.CONTROL_AWB_STATE)}, " +
        "gains=${r.get(CaptureResult.COLOR_CORRECTION_GAINS)}"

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

/** Like [describeModes], with what only matters for video. */
fun describeVideoModes(r: CaptureResult) = describeModes(r) +
    ", video stabilisation=${r.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)}" +
    ", optical=${r.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)}" +
    ", flash=${r.get(CaptureResult.FLASH_MODE)}" +
    ", FPS range=${r.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)}" +
    ", frame=${r.get(CaptureResult.SENSOR_FRAME_DURATION)?.let { it / 1000 }}us"
