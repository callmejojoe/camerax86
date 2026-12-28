package com.example.camerax86.video

import kotlin.math.log10
import kotlin.math.min

// Orientation, focus, sound and shutter maths, free of Android calls so it can be unit tested.

/** Clockwise turn a player has to apply. [device] is how far the phone is turned clockwise. */
fun orientationHint(sensor: Int, device: Int, front: Boolean): Int =
    (sensor + (if (front) -device else device) + 360) % 360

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
