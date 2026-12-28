package com.example.camerax86.video

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min

// Orientation, focus, sound and shutter maths, free of Android calls so it can be unit tested.

/** Clockwise turn a player has to apply. [device] is how far the phone is turned clockwise. */
fun orientationHint(sensor: Int, device: Int, front: Boolean): Int =
    (sensor + (if (front) -device else device) + 360) % 360

/**
 * From the corners of the recorded frame to those of the camera's texture.
 *
 * @param output the clockwise turn that the file tells players to apply, fixed when it is started
 * @param camera the one this camera's frames need. The same as [output], unless the lens was changed
 * @param mirrored left to right, as seen by the viewer
 */
fun recordingMatrix(output: Int, camera: Int, mirrored: Boolean): FloatArray {
    // OpenGL counts the rows of the output from the bottom.
    fun source(x: Float, y: Float): Pair<Float, Float> {
        val (seenX, seenY) = viewToSensor(x, 1 - y, (360 - output) % 360, mirrored = false)
        return viewToSensor(seenX, seenY, camera, mirrored)
    }
    val (x, y) = source(0f, 0f)
    val right = source(1f, 0f)
    val up = source(0f, 1f)
    return floatArrayOf(
        right.first - x, right.second - y, 0f, 0f,
        up.first - x, up.second - y, 0f, 0f,
        0f, 0f, 1f, 0f,
        x, y, 0f, 1f
    )
}

/**
 * The same [matrix], but only reaching the centred part of the texture that has the output's shape, so
 * nothing gets stretched. Ratios are width to height.
 */
fun cropped(matrix: FloatArray, textureRatio: Float, outputRatio: Float): FloatArray {
    val sideways = abs(matrix[1]) > abs(matrix[0])
    val ratio = if (sideways) 1 / textureRatio else textureRatio
    val width = min(1f, outputRatio / ratio)
    val height = min(1f, ratio / outputRatio)
    val result = matrix.copyOf()
    for (i in 0..1) {
        result[i] = matrix[i] * width
        result[4 + i] = matrix[4 + i] * height
        result[12 + i] = matrix[12 + i] + matrix[i] * (1 - width) / 2 + matrix[4 + i] * (1 - height) / 2
    }
    return result
}

/** What to ask another lens for in the middle of a video: the same size, or else one that covers it. */
fun sizeToContinue(sizes: List<Pair<Int, Int>>, width: Int, height: Int): Pair<Int, Int> {
    fun area(size: Pair<Int, Int>) = size.first.toLong() * size.second
    return (width to height).takeIf { it in sizes }
        ?: sizes.filter { (w, h) -> w >= width && h >= height }.minByOrNull(::area)
        ?: sizes.maxByOrNull(::area)
        ?: (width to height)
}

/** Nearest quarter turn for a reading from the orientation sensor. */
fun quarterTurn(degrees: Int): Int = (degrees + 45) / 90 * 90 % 360

/** Where a point in the upright viewfinder lies on the sensor. Everything is 0..1. */
fun viewToSensor(x: Float, y: Float, sensorOrientation: Int, mirrored: Boolean): Pair<Float, Float> {
    val u = if (mirrored) 1 - x else x
    return when (sensorOrientation) {
        90 -> y to 1 - u
        180 -> 1 - u to 1 - y
        270 -> 1 - y to u
        else -> u to y
    }
}

/** 0..1 for the level meter, from MediaRecorder's 16 bit peak. Shows the top 50 dB. */
fun audioLevel(amplitude: Int): Float {
    if (amplitude <= 0) return 0f
    val decibels = 20 * log10(min(amplitude, 32767) / 32767f)
    return ((decibels + 50) / 50).coerceIn(0f, 1f)
}

/** The shutter can't stay open for longer than one frame lasts. */
fun shutterRangeAt(range: LongRange, fps: Int): LongRange =
    range.first..minOf(range.last, 1_000_000_000L / fps).coerceAtLeast(range.first)
