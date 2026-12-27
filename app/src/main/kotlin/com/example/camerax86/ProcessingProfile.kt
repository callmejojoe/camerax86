package com.example.camerax86

import android.graphics.Bitmap

/**
 * Our own processing, used instead of the phone's when stock processing is off.
 * To add one, append it to [ProcessingProfiles]; the picker and the save path need no changes.
 */
class ProcessingProfile(
    /** Saved in preferences, so don't change it once released. */
    val id: String,
    val label: String,
    /** Gets the upright photo off the main thread. Null saves the camera's file untouched. */
    val process: ((Bitmap) -> Bitmap)? = null
)

val NoProfile = ProcessingProfile(id = "none", label = "None")

val ProcessingProfiles = listOf(NoProfile)
