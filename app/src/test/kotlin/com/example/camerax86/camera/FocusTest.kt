package com.example.camerax86.camera

import org.junit.Assert.assertEquals
import org.junit.Test

private const val NEAREST = 10f

class FocusTest {
    @Test
    fun theSliderGoesFromNearToInfinity() {
        assertEquals(NEAREST, focusAtSlider(0f, NEAREST), 0f)
        assertEquals(5f, focusAtSlider(0.5f, NEAREST), 0.001f)
        assertEquals(0f, focusAtSlider(1f, NEAREST), 0f)
        assertEquals("close to the end is infinity", 0f, focusAtSlider(0.995f, NEAREST), 0f)
        listOf(0f, 0.2f, 3f, NEAREST).forEach {
            assertEquals(it, focusAtSlider(sliderForFocus(it, NEAREST), NEAREST), 0.001f)
        }
        assertEquals("nearer than possible", 0f, sliderForFocus(12f, NEAREST), 0f)
    }

    @Test
    fun metresOnlyIfTheLensIsCalibrated() {
        assertEquals("∞", focusLabel(0f, NEAREST, inMetres = true))
        assertEquals("10 cm", focusLabel(10f, NEAREST, inMetres = true))
        assertEquals("2.0 m", focusLabel(0.5f, NEAREST, inMetres = true))
        assertEquals("1.0 m", focusLabel(1.004f, NEAREST, inMetres = true))
        assertEquals("Far", focusLabel(0f, NEAREST, inMetres = false))
        assertEquals("35", focusLabel(3.5f, NEAREST, inMetres = false))
        assertEquals("Near", focusLabel(10f, NEAREST, inMetres = false))
    }
}
