package com.example.camerax86.camera

import com.example.camerax86.settings.PhotoFormat
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class FileNamesTest {
    private val time = 1_798_565_592_007 // 2026-12-29 17:33:12.007 UTC

    @Test
    fun photosAreNamedAfterTheirTimeAndFormat() {
        assertEquals("IMG86-20261229_173312_007.jpg", photoName(PhotoFormat.JPEG, time, ZoneOffset.UTC))
        assertEquals("IMG86-20261229_173312_007.png", photoName(PhotoFormat.PNG, time, ZoneOffset.UTC))
        assertEquals("IMG86-20261229_173312_007.dng", photoName(PhotoFormat.DNG, time, ZoneOffset.UTC))
    }

    @Test
    fun videosUseTheLocalTime() {
        assertEquals("VID86-20261229_183312_007.mp4", videoName(time, ZoneOffset.ofHours(1)))
    }
}
