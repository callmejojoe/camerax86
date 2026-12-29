package com.example.camerax86.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlaceTest {
    @Test fun videosStoreItLikeAndroid() {
        assertEquals("+37.4219-122.0840/", Place(37.42194, -122.08398).iso6709())
        assertEquals("-03.0000+007.5000/", Place(-3.0, 7.5).iso6709())
    }

    @Test fun degrees() {
        assertEquals(listOf(0L, 0L, 0L), degreesMinutesSeconds(0.0))
        assertEquals(listOf(33L, 51L, 244800L), degreesMinutesSeconds(-33.8568))
        assertEquals("never 60 seconds", listOf(10L, 0L, 0L), degreesMinutesSeconds(9.99999999999))
    }

    @Test fun staysOutOfTheLog() = assertFalse("${Place(37.4, -122.0)}".contains("37"))
}
