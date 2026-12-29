package com.example.camerax86.merge

import java.util.stream.IntStream

/** Rows of ARGB pixels. Can be read and written from several threads at once. */
interface Picture {
    val width: Int
    val height: Int
    fun read(y: Int, rows: Int, into: IntArray)
    fun write(y: Int, rows: Int, from: IntArray)
}

/** Numbers for every pixel of a small picture. */
class Plane(val width: Int, val height: Int, val values: FloatArray = FloatArray(width * height)) {
    operator fun get(x: Int, y: Int) = values[y * width + x]

    /** Half as large. An odd last row or column is left out. */
    fun halved(): Plane {
        val half = Plane(width / 2, height / 2)
        for (y in 0 until half.height) for (x in 0 until half.width) {
            val at = 2 * y * width + 2 * x
            half.values[y * half.width + x] =
                (values[at] + values[at + 1] + values[at + width] + values[at + width + 1]) / 4
        }
        return half
    }
}

/** How many pixels of the photo, in both directions, become one of the [SmallPicture]. */
const val SHRINK = 4

/** A photo at a quarter of its size, which is enough to line photos up and to weigh them. 0 to 1. */
class SmallPicture(val red: Plane, val green: Plane, val blue: Plane) {
    val width get() = red.width
    val height get() = red.height
    val colours get() = listOf(red, green, blue)
    val luma = Plane(width, height).also {
        for (i in it.values.indices) {
            it.values[i] = 0.299f * red.values[i] + 0.587f * green.values[i] + 0.114f * blue.values[i]
        }
    }
}

fun shrink(picture: Picture): SmallPicture {
    val width = picture.width / SHRINK
    val height = picture.height / SHRINK
    val (red, green, blue) = List(3) { Plane(width, height) }
    inParallel(height) { y ->
        val rows = IntArray(picture.width * SHRINK)
        picture.read(y * SHRINK, SHRINK, rows)
        for (x in 0 until width) {
            var r = 0
            var g = 0
            var b = 0
            for (row in 0 until SHRINK) for (column in 0 until SHRINK) {
                val pixel = rows[row * picture.width + x * SHRINK + column]
                r += pixel shr 16 and 0xFF
                g += pixel shr 8 and 0xFF
                b += pixel and 0xFF
            }
            val at = y * width + x
            red.values[at] = r * AVERAGE
            green.values[at] = g * AVERAGE
            blue.values[at] = b * AVERAGE
        }
    }
    return SmallPicture(red, green, blue)
}

private const val AVERAGE = 1f / (SHRINK * SHRINK * 255)

/** Uses all processor cores and returns once everything is done. */
inline fun inParallel(count: Int, crossinline block: (Int) -> Unit) =
    IntStream.range(0, count).parallel().forEach { block(it) }
