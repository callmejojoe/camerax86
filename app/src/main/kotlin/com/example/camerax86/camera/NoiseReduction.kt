package com.example.camerax86.camera

import android.hardware.camera2.CameraMetadata
import kotlin.math.abs

/** From weak to strong. [mode] is Android's number for it. */
enum class NoiseReduction(val label: String, val mode: Int) {
    OFF("Off", CameraMetadata.NOISE_REDUCTION_MODE_OFF),
    FAST("Fast", CameraMetadata.NOISE_REDUCTION_MODE_FAST),
    /** The camera may lower the frame rate for it. */
    HIGH_QUALITY("High", CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY);

    /** This one if the lens has it, otherwise the most similar. Null if it has none at all. */
    fun closestIn(offered: List<NoiseReduction>) = offered.minByOrNull { abs(it.ordinal - ordinal) }
}
