package com.example.camerax86.processing

val NoProfile = ProcessingProfile(id = "none", label = "None")

val WarmProfile = ProcessingProfile("warm", "Warm", Look(1.1f, 1.05f, 0.08f)::apply)
val CustomProfile = ProcessingProfile("custom", "Custom")

val ProcessingProfiles = listOf(NoProfile, WarmProfile, CustomProfile)

/**
 * Every profile in the picker, in this order. To add one, create it in its own file next to this
 * one and append it here. Nothing else needs to change: the settings show it, remember it and hand
 * it to the photo capture.
 */
// val ProcessingProfiles = listOf(NoProfile)

/** [NoProfile] if the saved one is gone. */
fun profileWithId(id: String) = ProcessingProfiles.find { it.id == id } ?: NoProfile

