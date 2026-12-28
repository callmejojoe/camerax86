package com.example.camerax86.video

import com.example.camerax86.video.Stabilisation.ELECTRONIC
import com.example.camerax86.video.Stabilisation.OFF
import com.example.camerax86.video.Stabilisation.OPTICAL
import org.junit.Assert.assertEquals
import org.junit.Test

class StabilisationTest {
    @Test
    fun onlyWhatTheLensHasIsOffered() {
        assertEquals(emptyList<Stabilisation>(), stabilisationsFor(optical = false, electronic = false))
        assertEquals(listOf(OFF, OPTICAL), stabilisationsFor(optical = true, electronic = false))
        assertEquals(listOf(OFF, ELECTRONIC), stabilisationsFor(optical = false, electronic = true))
        assertEquals(listOf(OFF, OPTICAL, ELECTRONIC), stabilisationsFor(optical = true, electronic = true))
    }
}
