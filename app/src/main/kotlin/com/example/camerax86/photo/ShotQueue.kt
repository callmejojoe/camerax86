package com.example.camerax86.photo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Counts the photos on their way. The camera takes one at a time, but the next one doesn't have to
 * wait until the last one is processed and stored. Main thread only.
 */
class ShotQueue(limit: Int = 3) {
    /** How many can wait at most, because each takes memory. */
    var limit by mutableIntStateOf(limit)
    /** From the shutter press until the camera has delivered the picture. It can't be set up again meanwhile. */
    var capturing by mutableStateOf(false)
        private set
    /** Including the one being captured. */
    var unsaved by mutableIntStateOf(0)
        private set
    val canStart get() = !capturing && unsaved < limit
    /** Presses while the camera was busy, to be taken as soon as it is free. */
    private var waiting by mutableIntStateOf(0)
    /** Whether a press does anything, now or later. */
    val acceptsPress get() = unsaved + waiting < limit

    /** True if the photo can be taken now. Otherwise it is remembered, if there is room. */
    fun press(): Boolean {
        if (canStart) return true
        if (acceptsPress) waiting++
        return false
    }

    /** Whether to take another one that was pressed for earlier. */
    fun next(): Boolean {
        if (waiting == 0 || !canStart) return false
        waiting--
        return true
    }

    /** Forgets the presses, not the photos. */
    fun forget() {
        waiting = 0
    }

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
