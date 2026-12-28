package com.example.camerax86.processing

import android.graphics.Bitmap

/** Our own processing, used instead of the phone's when stock processing is off. */
class ProcessingProfile(
    /** Saved in preferences, so don't change it once released. */
    val id: String,
    val label: String,
    /** Shown in the viewfinder and put on the photo. Null or neutral saves the camera's file untouched. */
    val look: Look? = null
) {
    /** Gets the upright photo off the main thread. Null if there is nothing to change. */
    val process: ((Bitmap) -> Bitmap)? get() = look?.takeUnless { it.isNeutral }?.let { it::apply }

    /** Nearly the same picture, but fast enough to record. */
    fun lite() = ProcessingProfile("$id-lite", "$label-lite", look?.lite())
}
