package com.example.camerax86.processing

val NoProfile = ProcessingProfile(id = "none", label = "None")

val WarmProfile = ProcessingProfile(
    "warm", "Warm",
    Look(LookProperty.SATURATION to 10f, LookProperty.CONTRAST to 10f, LookProperty.TEMPERATURE to 40f)
)
val WarmLiteProfile = WarmProfile.lite()
val CustomProfile = ProcessingProfile("custom", "Custom")

val ProcessingProfiles = 
    listOf(NoProfile, XLookProfile, XLookLiteProfile, WarmProfile, WarmLiteProfile, CustomProfile)

/**
 * Every profile in the picker, in this order. To add one, create it in its own file next to this
 * one and append it here. Nothing else needs to change: the settings show it, remember it and hand
 * it to the photo capture.
 */
// val ProcessingProfiles = listOf(NoProfile)

/** [NoProfile] if the saved one is gone. */
fun profileWithId(id: String, profiles: List<ProcessingProfile> = ProcessingProfiles) =
    profiles.find { it.id == id } ?: NoProfile

