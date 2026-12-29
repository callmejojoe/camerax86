package com.example.camerax86.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModeForTest {
    @Test
    fun cameraIntentsPickTheMode() {
        assertEquals(CaptureMode.PHOTO, modeFor("android.media.action.STILL_IMAGE_CAMERA"))
        assertEquals(CaptureMode.PHOTO, modeFor("android.media.action.STILL_IMAGE_CAMERA_SECURE"))
        assertEquals(CaptureMode.VIDEO, modeFor("android.media.action.VIDEO_CAMERA"))
    }

    @Test
    fun theLauncherKeepsTheMode() {
        assertNull(modeFor("android.intent.action.MAIN"))
        assertNull(modeFor(null))
    }
}
