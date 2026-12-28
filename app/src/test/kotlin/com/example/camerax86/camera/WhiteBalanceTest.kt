package com.example.camerax86.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiteBalanceTest {
    // What both lenses of the test phone report, for D65 and for standard light A.
    private val daylight = listOf(43699, -10413, -5619, -37614, 91081, 9373, -9036, 17377, 39559).map { it / 65536f }
    private val tungsten = listOf(100366, -30776, -14094, -31210, 94721, 439, -4702, 15645, 15267).map { it / 65536f }
    private val model = modelFrom(referenceFor(21, daylight), referenceFor(17, tungsten))!!

    @Test
    fun theLensCalibrationIsMetExactly() {
        val cool = referenceFor(21, daylight)!!
        val warm = referenceFor(17, tungsten)!!
        assertEquals(6504 to 2856, cool.first to warm.first)
        for ((kelvin, gains) in listOf(cool, warm)) {
            val made = model.gainsFor(WhiteBalance.Manual(kelvin, 0))
            assertEquals(gains.red, made.red, 0.001f)
            assertEquals(gains.blue, made.blue, 0.001f)
        }
    }

    @Test
    fun gainsAndSettingsGoBothWays() {
        for (it in listOf(model, WhiteBalanceModel.Typical)) {
            for (kelvin in listOf(2000, 3200, 5500, 10_000)) for (tint in listOf(-100, 0, 35)) {
                val back = it.settingFor(it.gainsFor(WhiteBalance.Manual(kelvin, tint)))
                assertEquals(kelvin.toFloat(), back.temperature.toFloat(), 3f)
                assertEquals(tint, back.tint)
            }
        }
    }

    @Test
    fun slidersPushTheRightWay() {
        val middle = model.gainsFor(WhiteBalance.Manual(5000, 0))
        val warmer = model.gainsFor(WhiteBalance.Manual(7000, 0))
        assertTrue("more kelvin is warmer", warmer.red > middle.red && warmer.blue < middle.blue)
        val magenta = model.gainsFor(WhiteBalance.Manual(5000, 50))
        assertTrue("less green", magenta.red > middle.red && magenta.blue > middle.blue)
    }

    @Test
    fun extremeGainsStayOnTheSliders() {
        assertTrue(model.settingFor(Gains(100f, 0.01f)).temperature in TemperatureRange)
        assertTrue(model.settingFor(Gains(100f, 100f)).tint in TintRange)
    }

    @Test
    fun uselessCalibrationIsRefused() {
        assertNull("unknown light", referenceFor(99, daylight))
        assertNull(referenceFor(21, null))
        assertNull("no response to green", referenceFor(21, List(9) { 0f }))
        val cool = referenceFor(21, daylight)
        assertNull("the same light twice", modelFrom(cool, cool))
        assertNull("the wrong way round", modelFrom(referenceFor(17, daylight), 6504 to Gains(0.5f, 5f)))
        assertNotNull("any order", modelFrom(referenceFor(17, tungsten), cool))
    }
}
