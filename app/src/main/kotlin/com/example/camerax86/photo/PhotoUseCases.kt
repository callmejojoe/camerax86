package com.example.camerax86.photo

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.util.DisplayMetrics
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.ExtendableBuilder
import androidx.camera.core.resolutionselector.ResolutionSelector
import com.example.camerax86.camera.NoiseReduction
import com.example.camerax86.capabilities.LensCaps
import com.example.camerax86.capabilities.previewOrder

// How the CameraX streams are configured.

/**
 * Every stream is centre-cropped from the sensor, so a preview in the sensor's own shape always
 * contains the photo's framing. The viewfinder then only has to crop it to the photo's ratio.
 */
fun previewResolution(lens: LensCaps, screen: DisplayMetrics): ResolutionSelector {
    val order = previewOrder(lens.sensorRatio, screen)
    return ResolutionSelector.Builder()
        .setResolutionFilter { sizes, _ -> sizes.sortedWith(order) }
        .build()
}

fun exactResolution(size: Size?) = ResolutionSelector.Builder()
    .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
    .setResolutionFilter { sizes, _ -> sizes.sortedByDescending { it == size } }
    .build()

/**
 * CameraX uses one value for viewfinder and photo, whichever of them asks. By itself the phone gives
 * photos its high quality mode and the viewfinder the fast one, so high quality is left to the phone:
 * asking for it would slow down the viewfinder too.
 */
@OptIn(ExperimentalCamera2Interop::class)
fun <T> setNoiseReduction(builder: ExtendableBuilder<T>, wanted: NoiseReduction?) {
    if (wanted == null || wanted == NoiseReduction.HIGH_QUALITY) return
    Camera2Interop.Extender(builder).setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, wanted.mode)
}

/** Turns off what the lens allows to be turned off, except for noise reduction, which has its own setting. */
@OptIn(ExperimentalCamera2Interop::class)
fun <T> turnOffProcessing(builder: ExtendableBuilder<T>, lens: LensCaps) {
    if (lens.canTurnOffEdge) Camera2Interop.Extender(builder)
        .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
}
