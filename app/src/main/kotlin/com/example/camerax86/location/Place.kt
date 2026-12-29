package com.example.camerax86.location

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** Where a photo or video was taken. In degrees, north and east positive, and metres above the sea. */
data class Place(val latitude: Double, val longitude: Double, val altitude: Double? = null) {
    val latitudeRef get() = if (latitude < 0) "S" else "N"
    val longitudeRef get() = if (longitude < 0) "W" else "E"

    /** The way videos store it, as precise as Android's own recorder: about 10 metres. */
    fun iso6709(): String = "%+08.4f%+09.4f/".format(Locale.US, latitude, longitude)

    // It would end up in the log, which people paste into public issues.
    override fun toString() = "a place"
}

/** The way photos store it: degrees, minutes and ten-thousandths of a second, without the sign. */
fun degreesMinutesSeconds(degrees: Double): List<Long> {
    val all = (abs(degrees) * 3600 * SECOND_PARTS).roundToLong()
    return listOf(all / (3600 * SECOND_PARTS), all / (60 * SECOND_PARTS) % 60, all % (60 * SECOND_PARTS))
}

const val SECOND_PARTS = 10_000L
