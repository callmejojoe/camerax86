package com.example.camerax86.processing

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LutTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val table = ByteArray(32 * 32 * 32 * 4) { it.toByte() }

    @Test
    fun storesLuts() {
        val folder = File(temporary.root, "luts")
        val store = LutStore(folder)
        assertEquals("nothing yet", emptyList<Lut>(), store.load())
        val warm = store.add("Wärme", table)
        val again = store.add("Wärme", table)
        store.add("Cold", table)
        assertEquals(listOf("Cold", "Wärme", "Wärme 2"), LutStore(folder).load().map { it.name })
        assertArrayEquals(table, LutStore(folder).load().first { it == warm }.table)
        store.delete(warm.id)
        assertEquals(listOf("Cold", again.name), store.load().map { it.name })
    }

    @Test
    fun aBrokenFileDoesNotTakeTheOthersWithIt() {
        val problems = mutableListOf<Throwable>()
        val store = LutStore(temporary.root, problems::add)
        store.add("Good", table)
        File(temporary.root, "bad.lut").writeBytes(ByteArray(9))
        assertEquals(listOf("Good"), store.load().map { it.name })
        assertEquals(1, problems.size)
    }

    @Test
    fun staysWithTheLook() {
        val lut = Lut("id", "Name", table)
        val plain = Look(LookProperty.SHARPNESS to 20f)
        val look = plain.withLut(lut)
        assertTrue(look != plain)
        assertEquals(plain, look.withLut(null))
        for (other in listOf(look.lite(), look.with(LookProperty.CONTRAST, 3f), look.without(setOf(LookProperty.SHARPNESS)))) {
            assertEquals(lut, other.lut)
        }
        assertFalse(look.isOnlyLut)
    }

    @Test
    fun aLutAloneIsAppliedToo() {
        val look = Look().withLut(Lut("id", "Name", table))
        assertTrue(look.isOnlyLut)
        assertFalse(look.isNeutral)
        assertNotNull(ProcessingProfile("none", "None", look).process)
    }
}
