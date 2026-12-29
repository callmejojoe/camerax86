package com.example.camerax86.processing

import com.example.camerax86.settings.FakePreferences
import com.example.camerax86.settings.putLook
import com.example.camerax86.settings.readLook
import com.example.camerax86.ui.snap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    private val prefs = FakePreferences()

    /** A different value for each, away from neutral. */
    private val everything = LookProperty.entries.fold(Look()) { look, property ->
        look.with(property, property.range.endInclusive * (0.5f + property.ordinal / 100f))
    }

    @Test
    fun keysAreUnique() = assertEquals(LookProperty.entries.size, LookProperty.entries.map { it.key }.toSet().size)

    @Test
    fun aNeutralLookLeavesTheCameraFileAlone() {
        val reset = LookProperty.entries.fold(everything) { look, property -> look.with(property, property.neutral) }
        assertEquals(Look(), reset)
        assertNull(ProcessingProfile("id", "Label", reset).process)
        // On its own the radius does nothing.
        assertTrue(Look(LookProperty.SHARPNESS_RADIUS to 2f).isNeutral)
        for (property in LookProperty.entries - LookProperty.SHARPNESS_RADIUS) {
            assertNotNull(ProcessingProfile("id", "Label", Look(property to property.range.endInclusive)).process)
        }
    }

    @Test
    fun expensiveEffectsAreGivenUpWithoutTouchingTheRest() {
        assertEquals(listOf(LookProperty.SHARPNESS, LookProperty.CLARITY), everything.expensiveEffects)
        assertEquals(emptyList<LookProperty>(), Look(LookProperty.CONTRAST to 20f).expensiveEffects)
        val less = everything.without(setOf(LookProperty.SHARPNESS))
        assertEquals(listOf(LookProperty.CLARITY), less.expensiveEffects)
        for (property in LookProperty.entries - LookProperty.SHARPNESS) {
            assertEquals(everything[property], less[property])
        }
        assertEquals(everything, everything.without(emptySet()))
    }

    @Test
    fun liteStaysLiteWhateverHappensToIt() {
        val lite = everything.lite()
        assertTrue(lite != everything)
        assertEquals(everything, lite.lite(false))
        assertTrue(lite.with(LookProperty.CONTRAST, 3f).lite)
        assertTrue(lite.without(setOf(LookProperty.CLARITY)).lite)
        assertEquals(everything.colours().mapValues { it.value.toList() }, lite.colours().mapValues { it.value.toList() })
        assertEquals(everything.detail().toList(), lite.detail().toList())
        prefs.putLook(lite)
        assertEquals(lite, prefs.readLook())
        assertEquals(XLookProfile.look, XLookLiteProfile.look?.lite(false))
        assertEquals("x-look-lite", XLookLiteProfile.id)
    }

    @Test
    fun valuesStayInRange() = assertEquals(2f, Look(LookProperty.EXPOSURE to 9f)[LookProperty.EXPOSURE])

    @Test
    fun everythingSurvivesARestart() {
        prefs.putLook(everything)
        assertEquals(everything, prefs.readLook())
    }

    @Test
    fun theThreeOldSlidersAreTakenOver() {
        prefs.values += mapOf("saturation" to 0.5f, "contrast" to 1.25f, "warmth" to -0.1f)
        val look = prefs.readLook()
        assertEquals(
            Look(LookProperty.SATURATION to -50f, LookProperty.CONTRAST to 50f, LookProperty.TEMPERATURE to -50f), look
        )
        prefs.putLook(look)
        assertFalse("warmth" in prefs.values)
        assertEquals(look, prefs.readLook())
    }

    @Test
    fun slidersSnapToNeutralAndToTheirSteps() {
        assertEquals(0f, LookProperty.CONTRAST.snap(-2f))
        assertEquals(12f, LookProperty.CONTRAST.snap(12.3f))
        assertEquals(1.3f, LookProperty.SHARPNESS_RADIUS.snap(1.32f), 0.0001f)
    }
}
