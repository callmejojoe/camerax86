package com.example.camerax86.camera

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class BrightnessLabelTest {
    private val before = Locale.getDefault()

    @Before
    fun setUp() = Locale.setDefault(Locale.US)

    @After
    fun tearDown() = Locale.setDefault(before)

    @Test
    fun showsStopsWhateverTheStepOfTheLens() {
        assertEquals("0", brightnessLabel(0, 0.1f))
        assertEquals("+0.7", brightnessLabel(7, 0.1f))
        assertEquals("-2.0", brightnessLabel(-20, 0.1f))
        assertEquals("+0.7", brightnessLabel(2, 1 / 3f))
        assertEquals("-0.5", brightnessLabel(-1, 0.5f))
    }
}
