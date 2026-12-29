package com.example.camerax86.photo

import com.example.camerax86.processing.Look
import com.example.camerax86.processing.LookProperty
import com.example.camerax86.processing.NoProfile
import com.example.camerax86.processing.ProcessingProfile
import com.example.camerax86.processing.ProcessingProfiles
import com.example.camerax86.settings.PhotoFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoCaptureTest {
    private val custom = ProcessingProfile("custom", "Custom", Look(LookProperty.CONTRAST to 50f))

    @Test
    fun dngIsNeverProcessed() {
        for (profile in ProcessingProfiles + custom) {
            assertFalse(profile.label, needsDeveloping(PhotoFormat.DNG, profile))
        }
    }

    @Test
    fun othersAreOnlyDecodedIfTheyHaveToBe() {
        assertTrue(needsDeveloping(PhotoFormat.JPEG, custom))
        assertFalse("the camera's own file is kept", needsDeveloping(PhotoFormat.JPEG, NoProfile))
        assertTrue("made from the camera's JPEG", needsDeveloping(PhotoFormat.PNG, NoProfile))
    }

    @Test
    fun formatsMatchTheirFiles() {
        assertEquals(listOf("jpg", "png", "dng"), PhotoFormat.entries.map { it.extension })
    }
}
