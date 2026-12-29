package com.example.camerax86.merge

import kotlin.math.roundToInt

// Debug builds run every function call as it is written, and there are 12 million pixels in each photo.
// So the loops over them do everything themselves, even where that repeats a line.

/** Few enough to keep the memory for each thread small. */
private const val ROWS = 32

/**
 * Adds up all pixels of the photos by their [weights], which are as large as the [SmallPicture] and
 * add up to 1. [correction] comes on top, one for each colour.
 */
fun blend(
    photos: List<Picture>, movements: List<Movement>, weights: List<Plane>, correction: List<Plane>?, result: Picture
) {
    val width = result.width
    val height = result.height
    val columns = Between(width, weights[0].width)
    inParallel((height + ROWS - 1) / ROWS) { strip ->
        val top = strip * ROWS
        val rows = minOf(ROWS, height - top)
        val sums = FloatArray(rows * width * 3)
        for (i in photos.indices) {
            if (i == 0) addFirst(photos[0], weights[0], columns, top, rows, sums)
            else add(photos[i], movements[i], weights[i], columns, top, rows, sums)
        }
        if (correction != null) correct(correction, columns, top, rows, width, height, sums)
        val pixels = IntArray(rows * width)
        var at = 0
        for (i in pixels.indices) {
            var red = (sums[at] + 0.5f).toInt()
            var green = (sums[at + 1] + 0.5f).toInt()
            var blue = (sums[at + 2] + 0.5f).toInt()
            if (red < 0) red = 0 else if (red > 255) red = 255
            if (green < 0) green = 0 else if (green > 255) green = 255
            if (blue < 0) blue = 0 else if (blue > 255) blue = 255
            pixels[i] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
            at += 3
        }
        result.write(top, rows, pixels)
    }
}

/** For each pixel of the photo, the two of the small picture around it. */
private class Between(size: Int, smallSize: Int) {
    val left = IntArray(size)
    val rightShare = FloatArray(size)

    init {
        for (i in 0 until size) {
            val at = ((i + 0.5f) / SHRINK - 0.5f).coerceIn(0f, smallSize - 1.001f)
            left[i] = at.toInt()
            rightShare[i] = at - left[i]
        }
    }
}

/** The row at [y] of the photo. */
private fun Plane.readRow(y: Int, photoHeight: Int, into: FloatArray) {
    val at = ((y + 0.5f) / SHRINK - 0.5f).coerceIn(0f, minOf(height, photoHeight / SHRINK) - 1.001f)
    val above = at.toInt() * width
    val below = above + width
    val belowShare = at - at.toInt()
    val values = values
    for (x in 0 until width) into[x] = values[above + x] + (values[below + x] - values[above + x]) * belowShare
}

private fun correct(
    correction: List<Plane>, columns: Between, top: Int, rows: Int, width: Int, height: Int, sums: FloatArray
) {
    val row = FloatArray(correction[0].width)
    val left = columns.left
    val rightShare = columns.rightShare
    for (y in 0 until rows) for (c in 0..2) {
        correction[c].readRow(top + y, height, row)
        var at = y * width * 3 + c
        for (x in 0 until width) {
            val value = row[left[x]]
            sums[at] += (value + (row[left[x] + 1] - value) * rightShare[x]) * 255
            at += 3
        }
    }
}

private fun addFirst(photo: Picture, weights: Plane, columns: Between, top: Int, rows: Int, sums: FloatArray) {
    val width = photo.width
    val pixels = IntArray(rows * width)
    photo.read(top, rows, pixels)
    val weightRow = FloatArray(weights.width)
    val left = columns.left
    val rightShare = columns.rightShare
    var at = 0
    for (y in 0 until rows) {
        weights.readRow(top + y, photo.height, weightRow)
        for (x in 0 until width) {
            val value = weightRow[left[x]]
            val weight = value + (weightRow[left[x] + 1] - value) * rightShare[x]
            val pixel = pixels[y * width + x]
            sums[at] += (pixel shr 16 and 0xFF) * weight
            sums[at + 1] += (pixel shr 8 and 0xFF) * weight
            sums[at + 2] += (pixel and 0xFF) * weight
            at += 3
        }
    }
}

/** Positions count in 65536ths of a pixel, which is much faster than fractions. */
private const val PIXEL = 1 shl 16

private fun add(
    photo: Picture, movement: Movement, weights: Plane, columns: Between, top: Int, rows: Int, sums: FloatArray
) {
    val width = photo.width
    val height = photo.height
    fun smallX(x: Int) = (x + 0.5f) / SHRINK - 0.5f
    // It moves evenly, so the corners say which rows are needed.
    val corners = listOf(0, width - 1).flatMap { x -> listOf(top, top + rows - 1).map { y -> y + SHRINK * movement.dy(smallX(x), smallX(y)) } }
    val firstRow = (corners.min().toInt() - 1).coerceIn(0, height - 2)
    val lastRow = (corners.max().toInt() + 2).coerceIn(firstRow + 1, height - 1)
    val pixels = IntArray((lastRow - firstRow + 1) * width)
    photo.read(firstRow, lastRow - firstRow + 1, pixels)
    val weightRow = FloatArray(weights.width)
    val left = columns.left
    val rightShare = columns.rightShare
    val stepX = ((1 + movement.dxStep) * PIXEL).roundToInt()
    val stepY = (movement.dyStep * PIXEL).roundToInt()
    val lastX = (width - 1) * PIXEL - 1
    val lastY = (lastRow - firstRow) * PIXEL - 1

    for (y in 0 until rows) {
        weights.readRow(top + y, height, weightRow)
        var positionX = (SHRINK * movement.dx(smallX(0), smallX(top + y)) * PIXEL).roundToInt()
        var positionY = ((top + y - firstRow + SHRINK * movement.dy(smallX(0), smallX(top + y))) * PIXEL).roundToInt()
        var to = y * width * 3
        for (x in 0 until width) {
            val value = weightRow[left[x]]
            val weight = value + (weightRow[left[x] + 1] - value) * rightShare[x]
            if (weight > 0f) {
                val fromX = if (positionX < 0) 0 else if (positionX > lastX) lastX else positionX
                val fromY = if (positionY < 0) 0 else if (positionY > lastY) lastY else positionY
                val at = (fromY shr 16) * width + (fromX shr 16)
                val a = pixels[at]
                val b = pixels[at + 1]
                val c = pixels[at + width]
                val d = pixels[at + width + 1]
                // How much each of the four counts, in 256ths. Together exactly 256.
                val right = fromX shr 8 and 0xFF
                val below = fromY shr 8 and 0xFF
                val shareD = right * below + 128 shr 8
                val shareC = below - shareD
                val shareB = right - shareD
                val shareA = 256 - right - below + shareD
                // Red and blue at once, then green.
                val redBlue = (a and 0xFF00FF) * shareA + (b and 0xFF00FF) * shareB +
                    (c and 0xFF00FF) * shareC + (d and 0xFF00FF) * shareD + 0x800080
                val green = (a shr 8 and 0xFF) * shareA + (b shr 8 and 0xFF) * shareB +
                    (c shr 8 and 0xFF) * shareC + (d shr 8 and 0xFF) * shareD + 0x80
                sums[to] += (redBlue ushr 24) * weight
                sums[to + 1] += (green shr 8) * weight
                sums[to + 2] += (redBlue shr 8 and 0xFF) * weight
            }
            positionX += stepX
            positionY += stepY
            to += 3
        }
    }
}
