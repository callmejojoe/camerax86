package com.example.camerax86.photo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Counts the photos on their way. The camera takes one at a time, but the next one doesn't have to
 * wait until the last one is processed and stored. Main thread only.
 *
 * @param limit how many can wait at most, because each takes memory
 */
class ShotQueue(private val limit: Int = 3) {
    /** From the shutter press until the camera has delivered the picture. It can't be set up again meanwhile. */
    var capturing by mutableStateOf(false)
        private set
    /** Including the one being captured. */
    var unsaved by mutableIntStateOf(0)
        private set
    val canStart get() = !capturing && unsaved < limit

    fun start() {
        check(canStart)
        capturing = true
        unsaved++
    }

    fun captured() {
        capturing = false
    }

    /** Stored or failed. */
    fun done() {
        unsaved--
    }
}
