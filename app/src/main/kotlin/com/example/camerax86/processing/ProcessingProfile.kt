package com.example.camerax86.processing

import android.graphics.Bitmap

/** Our own processing, used instead of the phone's when stock processing is off. */
class ProcessingProfile(
    /** Saved in preferences, so don't change it once released. */
    val id: String,
    val label: String,
    /** Gets the upright photo off the main thread. Null saves the camera's file untouched. */
    val process: ((Bitmap) -> Bitmap)? = null
)
