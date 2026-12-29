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

    @Test
    fun aPressWhileTheCameraIsBusyIsTakenLater() {
        assertTrue(shots.press())
        shots.start()
        assertFalse("remembered", shots.press())
        assertFalse("still busy", shots.next())
        shots.captured()
        shots.done()
        assertTrue(shots.next())
        shots.start()
        shots.captured()
        assertFalse("only once", shots.next())
    }

    @Test
    fun remembersNoMoreThanFit() {
        shots.start()
        shots.press()
        assertFalse(shots.acceptsPress)
        shots.press()
        shots.captured()
        assertTrue(shots.next())
        shots.start()
        shots.captured()
        shots.done()
        shots.done()
        assertFalse("the last press was too many", shots.next())
    }

    @Test
    fun forgetsPresses() {
        shots.start()
        shots.press()
        shots.forget()
        shots.captured()
        assertFalse(shots.next())
        assertEquals("but not photos", 1, shots.unsaved)
    }
}
