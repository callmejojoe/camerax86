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

/** Turns off what the lens allows to be turned off. */
@OptIn(ExperimentalCamera2Interop::class)
fun <T> turnOffProcessing(builder: ExtendableBuilder<T>, lens: LensCaps) {
    Camera2Interop.Extender(builder).apply {
        if (lens.canTurnOffNoiseReduction) setCaptureRequestOption(
            CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF
        )
        if (lens.canTurnOffEdge) setCaptureRequestOption(
            CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF
        )
    }
}
