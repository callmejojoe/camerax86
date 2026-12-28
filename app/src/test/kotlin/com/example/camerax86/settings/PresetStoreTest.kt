package com.example.camerax86.settings

import com.example.camerax86.processing.Look
import com.example.camerax86.processing.LookProperty
import com.example.camerax86.processing.NoProfile
import com.example.camerax86.processing.ProcessingProfiles
import com.example.camerax86.processing.XLookProfile
import com.example.camerax86.processing.profileWithId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetStoreTest {
    private val prefs = FakePreferences()
    /** A new one each time, like after a restart. */
    private fun store() = PresetStore(prefs) { problems += it }
    private val problems = mutableListOf<Throwable>()

    /** A different value for each, away from neutral. */
    private val everything = Look(*LookProperty.entries.map {
        it to it.range.endInclusive * (0.5f + it.ordinal / 100f)
    }.toTypedArray())

    @Test
    fun litePresetsStayLiteAndOlderOnesStayFull() {
        val prefs = FakePreferences()
        val look = Look(LookProperty.SATURATION to 20f).lite()
        PresetStore(prefs).add("Fast", look)
        assertEquals(look, PresetStore(prefs).load().single().look)
        prefs.values["presets"] = """[{"id": "preset_1", "name": "Old", "look": {"saturation": 20.0}}]"""
        assertEquals(look.lite(false), PresetStore(prefs).load().single().look)
    }

    @Test
    fun nothingSavedMeansNoPresets() = assertTrue(store().load().isEmpty())

    @Test
    fun everythingSurvivesARestart() {
        val first = store().add("Evening", everything)
        val second = store().add("  Tom's \"x\\y\" 🌅 ", XLookProfile.look!!)
        val loaded = store().load()
        assertEquals(listOf("Evening", "Tom's \"x\\y\" 🌅"), loaded.map { it.label })
        assertEquals(listOf(first.id, second.id), loaded.map { it.id })
        assertEquals(listOf(everything, XLookProfile.look), loaded.map { it.look })
    }

    @Test
    fun idsAreUniqueEvenForTheSameLook() {
        val ids = List(50) { store().add("Same", everything).id }
        assertEquals(50, (ids - ProcessingProfiles.map { it.id }.toSet()).toSet().size)
    }

    @Test
    fun renamingKeepsTheIdTheLookAndTheOrder() {
        val first = store().add("One", everything)
        store().add("Two", Look(LookProperty.TINT to 3f))
        store().rename(first.id, " Uno ")
        val loaded = store().load()
        assertEquals(listOf("Uno", "Two"), loaded.map { it.label })
        assertEquals(first.id, loaded.first().id)
        assertEquals(everything, loaded.first().look)
    }

    @Test
    fun deletingLeavesTheOthersAndDeselectsIt() {
        val first = store().add("One", everything)
        val second = store().add("Two", everything)
        store().delete(first.id)
        val profiles = ProcessingProfiles + store().load()
        assertEquals(listOf(second.id), store().load().map { it.id })
        assertSame(NoProfile, profileWithId(first.id, profiles))
        assertEquals("Two", profileWithId(second.id, profiles).label)
    }

    @Test
    fun builtInProfilesCantBeRenamedOrDeleted() {
        val preset = store().add("Mine", everything)
        for (profile in ProcessingProfiles) {
            store().rename(profile.id, "Changed")
            store().delete(profile.id)
        }
        assertEquals(listOf(preset.id), store().load().map { it.id })
        assertEquals("Mine", store().load().single().label)
        assertNotEquals("Changed", XLookProfile.label)
    }

    @Test
    fun aBrokenPresetDoesntTakeTheOthersWithIt() {
        prefs.values["presets"] = """[{"id": "a"}, 5, {"id": "b", "name": "Good", "look": {"tint": 3, "from_the_future": 1}}]"""
        val preset = store().load().single()
        assertEquals("Good", preset.label)
        assertEquals(Look(LookProperty.TINT to 3f), preset.look)
        assertEquals(2, problems.size)
        prefs.values["presets"] = "not json"
        assertTrue(store().load().isEmpty())
        assertEquals(3, problems.size)
    }

    @Test
    fun namesHaveToBeUsable() {
        assertNull(presetNameProblem("Evening", ProcessingProfiles))
        assertNotNull(presetNameProblem("  ", ProcessingProfiles))
        assertNotNull(presetNameProblem(" X-LOOK ", ProcessingProfiles))
        assertNotNull(presetNameProblem("x".repeat(PRESET_NAME_LIMIT + 1), ProcessingProfiles))
    }
}
