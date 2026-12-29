package com.example.camerax86.photo

import com.example.camerax86.camera.ManualExposure
import com.example.camerax86.settings.CameraSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MS = 1_000_000L

class ShotModeTest {
    private val isos = 100..19200
    private val shutters = 100_000L..30_000 * MS

    private fun ShotMode.of(iso: Int, shutter: Long) = exposures(ManualExposure(iso, shutter), isos, shutters)
    private val ManualExposure.light get() = iso * (shutter / 1e9)

    @Test fun normalIsWhatWasMetered() = assertEquals(listOf(ManualExposure(250, 30 * MS)), ShotMode.NORMAL.of(250, 30 * MS))

    @Test fun hdrIsTwoStopsDarkerAndBrighter() {
        for (metered in listOf(ManualExposure(100, 2 * MS), ManualExposure(250, 30 * MS), ManualExposure(1700, 50 * MS))) {
            val (first, dark, bright) = ShotMode.HDR.of(metered.iso, metered.shutter)
            assertEquals(metered, first)
            assertEquals(metered.light / 4, dark.light, metered.light * 0.01)
            assertEquals(metered.light * 4, bright.light, metered.light * 0.04)
        }
    }

    @Test fun hdrChangesWhatDoesTheLeastHarm() {
        assertEquals("a lower ISO", ManualExposure(200, 30 * MS), ShotMode.HDR.of(800, 30 * MS)[1])
        assertEquals("no longer than hands can hold", ManualExposure(1600, 100 * MS), ShotMode.HDR.of(800, 50 * MS)[2])
    }

    @Test fun staysWithinTheLens() {
        val (_, dark, bright) = ShotMode.HDR.exposures(ManualExposure(16000, 100_000), 100..16000, 100_000L..400 * MS)
        assertEquals(100_000L, dark.shutter)
        assertTrue(bright.iso <= 16000)
        val brightest = ShotMode.HDR.of(19200, 200 * MS)[2]
        assertEquals(ManualExposure(19200, 200 * MS), brightest)
    }

    @Test fun nightExposesLongerAndBrighter() {
        val exposures = ShotMode.NIGHT.of(1000, 50 * MS)
        assertEquals("all the same", List(6) { ManualExposure(1000, 100 * MS) }, exposures)
        assertEquals("a long exposure stays", 200 * MS, ShotMode.NIGHT.of(6400, 200 * MS)[0].shutter)
    }

    @Test fun nightDoesNotOverexposeTheDay() {
        val metered = ManualExposure(100, 5 * MS)
        assertEquals(metered, ShotMode.NIGHT.of(metered.iso, metered.shutter)[0])
    }

    @Test fun onlyWhatChangesTheCameraSetsItUpAgain() {
        val settings = CameraSettings()
        assertTrue(settings.needsRebind(settings.copy(shotMode = ShotMode.HDR)))
        assertTrue(settings.needsRebind(settings.copy(scanCodes = true)))
        assertFalse(settings.needsRebind(settings.copy(saveLocation = true)))
    }
}
