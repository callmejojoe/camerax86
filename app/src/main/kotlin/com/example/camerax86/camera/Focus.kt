package com.example.camerax86.camera

import kotlin.math.roundToInt

/** Distances are in dioptres, as in Android: 1 / metres, so 0 is infinity and more is nearer. */
sealed interface Focus {
    data object Auto : Focus

    /** Doesn't move anymore, whatever comes into view. */
    sealed interface Held : Focus { val distance: Float }

    /** Where automatic focus was at that moment. */
    data class Locked(override val distance: Float) : Held {
        override fun toString() = "Locked at %.2f".format(distance)
    }

    data class Manual(override val distance: Float) : Held {
        override fun toString() = "%.2f".format(distance)
    }
}

/** From the nearest point on the left of the slider to infinity on the right, which is easy to hit. */
fun focusAtSlider(position: Float, nearest: Float): Float =
    ((1 - position) * nearest).let { if (it < nearest * 0.01f) 0f else it.coerceAtMost(nearest) }

fun sliderForFocus(distance: Float, nearest: Float): Float = (1 - distance / nearest).coerceIn(0f, 1f)

/** @param inMetres false if the lens says that its numbers aren't real distances. Then it's 0 to 100. */
fun focusLabel(distance: Float, nearest: Float, inMetres: Boolean): String {
    if (distance <= 0) return if (inMetres) "∞" else "Far"
    if (!inMetres) {
        val near = (distance / nearest * 100).roundToInt()
        return if (near >= 100) "Near" else "$near"
    }
    val centimetres = 100 / distance
    return if (centimetres < 99.5f) "${centimetres.roundToInt()} cm" else "%.1f m".format(centimetres / 100)
}
