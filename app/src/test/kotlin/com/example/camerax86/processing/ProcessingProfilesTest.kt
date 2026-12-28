package com.example.camerax86.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ProcessingProfilesTest {
    @Test
    fun idsAreUnique() = assertEquals(ProcessingProfiles.size, ProcessingProfiles.map { it.id }.toSet().size)

    @Test
    fun everyProfileIsFoundByItsId() = ProcessingProfiles.forEach { assertSame(it, profileWithId(it.id)) }

    @Test
    fun aMissingProfileLeavesThePhotoAlone() = assertNull(profileWithId("gone").process)
}
