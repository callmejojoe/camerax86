package com.example.camerax86.photo

import android.media.ExifInterface
import com.example.camerax86.camera.NoiseReduction
import com.example.camerax86.camera.megapixelLabel
import com.example.camerax86.camera.ratioLabel
import com.example.camerax86.settings.CameraSettings
import com.example.camerax86.settings.CapturePriority
import com.example.camerax86.settings.FlashMode
import com.example.camerax86.settings.PhotoFormat
import com.example.camerax86.settings.ShutterTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoLabelsTest {
    @Test
    fun ratios() {
        assertEquals("4:3", ratioLabel(4064, 3048))
        assertEquals("20:9", ratioLabel(3840, 1728))
        assertEquals("1:1", ratioLabel(2944, 2944))
        assertEquals("16:9", ratioLabel(1920, 1080))
        assertEquals("~16:9", ratioLabel(1920, 1088))
        assertEquals("~16:9", ratioLabel(1532, 864))
        assertEquals("11:9", ratioLabel(352, 288))
        assertEquals("5:3", ratioLabel(800, 480))
        assertEquals("portrait sizes read the same", "4:3", ratioLabel(3048, 4064))
    }

    @Test
    fun megapixels() {
        assertEquals("12.4 MP", megapixelLabel(4064, 3048))
        assertEquals("0.03 MP", megapixelLabel(176, 144))
    }

    @Test
    fun mirroringAlwaysChangesTheExifOrientation() {
        val all = listOf(0, 90, 180, 270).flatMap {
            listOf(exifOrientation(it, false), exifOrientation(it, true))
        }
        assertEquals("all eight orientations are used once", 8, all.toSet().size)
        assertTrue(ExifInterface.ORIENTATION_UNDEFINED !in all)
    }

    @Test
    fun onlyCameraChangesNeedARebind() {
        val base = CameraSettings()
        assertEquals(false, base.copy(grid = true, timer = ShutterTimer.TEN).needsRebind(base))
        assertEquals(false, base.copy(flash = FlashMode.ON, mirrorSelfie = true).needsRebind(base))
        assertEquals(true, base.copy(format = PhotoFormat.PNG).needsRebind(base))
        assertEquals(true, base.copy(stockProcessing = false).needsRebind(base))
        assertEquals(true, base.copy(capturePriority = CapturePriority.QUALITY).needsRebind(base))
        val quiet = base.copy(noiseReduction = NoiseReduction.OFF, grid = true)
        assertEquals(true, quiet.needsRebind(base))
        assertEquals("going back after a failure", base.copy(grid = true), quiet.withCameraSetupOf(base))
    }
}
