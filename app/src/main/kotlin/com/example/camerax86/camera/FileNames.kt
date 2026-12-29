package com.example.camerax86.camera

import com.example.camerax86.settings.PhotoFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Sorts by time, and the milliseconds keep quick shots apart. */
private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.ROOT)

private fun stampOf(millis: Long, zone: ZoneId) = stamp.format(Instant.ofEpochMilli(millis).atZone(zone))

fun photoName(format: PhotoFormat, millis: Long, zone: ZoneId = ZoneId.systemDefault()) =
    "IMG86-${stampOf(millis, zone)}.${format.extension}"

fun videoName(millis: Long, zone: ZoneId = ZoneId.systemDefault()) = "VID86-${stampOf(millis, zone)}.mp4"
