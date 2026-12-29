package com.example.camerax86.photo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShotQueueTest {
    private val shots = ShotQueue(limit = 2)

    @Test
    fun theNextShotOnlyWaitsForTheCamera() {
        shots.start()
        assertFalse("the camera is busy", shots.canStart)
        shots.captured()
        assertTrue("the first one is still being processed", shots.canStart)
        assertEquals(1, shots.unsaved)
    }

    @Test
    fun onlySoManyCanWait() {
        repeat(2) {
            shots.start()
            shots.captured()
        }
        assertFalse(shots.canStart)
        assertThrows(IllegalStateException::class.java) { shots.start() }
        shots.done()
        assertTrue(shots.canStart)
    }

    @Test
    fun savingAnOlderOneDoesNotFreeTheCamera() {
        shots.start()
        shots.captured()
        shots.start()
        shots.done()
        assertTrue(shots.capturing)
        assertFalse(shots.canStart)
    }
}
