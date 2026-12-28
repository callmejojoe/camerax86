package com.example.camerax86.camera

import com.example.camerax86.camera.NoiseReduction.FAST
import com.example.camerax86.camera.NoiseReduction.HIGH_QUALITY
import com.example.camerax86.camera.NoiseReduction.OFF
import org.junit.Assert.assertEquals
import org.junit.Test

class NoiseReductionTest {
    @Test
    fun aLensWithoutTheModeUsesTheMostSimilar() {
        NoiseReduction.entries.forEach { assertEquals(it, it.closestIn(NoiseReduction.entries)) }
        assertEquals(FAST, HIGH_QUALITY.closestIn(listOf(OFF, FAST)))
        assertEquals(FAST, OFF.closestIn(listOf(FAST, HIGH_QUALITY)))
        assertEquals(OFF, HIGH_QUALITY.closestIn(listOf(OFF)))
        assertEquals(null, FAST.closestIn(emptyList()))
    }
}
