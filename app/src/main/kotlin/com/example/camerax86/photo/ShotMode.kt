package com.example.camerax86.photo

import com.example.camerax86.camera.ManualExposure
import com.example.camerax86.merge.MergeKind

/** How many photos go into one. [merge] is null if it's just one. */
enum class ShotMode(val label: String, val merge: MergeKind?) {
    NORMAL("Normal", null),
    HDR("HDR", MergeKind.EXPOSURES),
    NIGHT("Night", MergeKind.AVERAGE)
}

/** Hands shake too much for longer ones. Also a whole number of flickers of any lamp, so no stripes. */
private const val STEADY = 100_000_000L
/** How much darker and brighter the other two photos are. Two stops. */
private const val HDR_FACTOR = 4.0
private const val NIGHT_PHOTOS = 6
/** ISO times seconds. From here on it is dim enough to brighten the picture, at most to double. */
private const val DIM = 13.0

/**
 * What to expose each photo with. The first one is what the others are lined up with, and the
 * closest to when the shutter was pressed.
 *
 * @param metered what a single photo would use
 */
fun ShotMode.exposures(metered: ManualExposure, isos: IntRange, shutters: LongRange): List<ManualExposure> = when (this) {
    ShotMode.NORMAL -> listOf(metered)
    ShotMode.HDR -> listOf(metered, metered.darker(HDR_FACTOR, isos, shutters), metered.brighter(HDR_FACTOR, isos, shutters))
    ShotMode.NIGHT -> {
        val light = metered.iso * (metered.shutter / 1e9)
        val exposure = steady(light * (light / DIM).coerceIn(1.0, 2.0), metered.shutter, isos, shutters)
        List(NIGHT_PHOTOS) { exposure }
    }
}

/** Lowers the ISO first: short exposures get stripes from lamps, and a low ISO has less noise. */
private fun ManualExposure.darker(factor: Double, isos: IntRange, shutters: LongRange): ManualExposure {
    val newIso = (iso / factor).toInt().coerceIn(isos)
    val rest = factor * newIso / iso
    return ManualExposure(newIso, (shutter / rest).toLong().coerceIn(shutters))
}

/** Exposes longer first, for as long as hands can hold still. */
private fun ManualExposure.brighter(factor: Double, isos: IntRange, shutters: LongRange): ManualExposure {
    val newShutter = (shutter * factor).toLong().coerceAtMost(maxOf(STEADY, shutter)).coerceIn(shutters)
    val rest = factor * shutter / newShutter
    return ManualExposure((iso * rest).toInt().coerceIn(isos), newShutter)
}

/** The lowest ISO that [light] (ISO times seconds) allows. */
private fun steady(light: Double, metered: Long, isos: IntRange, shutters: LongRange): ManualExposure {
    val shutter = (light / isos.first * 1e9).toLong().coerceAtMost(maxOf(STEADY, metered)).coerceIn(shutters)
    return ManualExposure((light / (shutter / 1e9)).toInt().coerceIn(isos), shutter)
}
