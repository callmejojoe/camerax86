package com.example.camerax86.processing

data class Tile(val x: Int, val y: Int, val width: Int, val height: Int) {
    /** With its surroundings, as far as the picture goes. */
    fun grownBy(margin: Int, pictureWidth: Int, pictureHeight: Int): Tile {
        val left = maxOf(x - margin, 0)
        val top = maxOf(y - margin, 0)
        return Tile(
            left, top,
            minOf(x + width + margin, pictureWidth) - left, minOf(y + height + margin, pictureHeight) - top
        )
    }
}

/** Splits a picture into pieces of at most [limit] by [limit] pixels. */
fun tilesOf(width: Int, height: Int, limit: Int): List<Tile> =
    (0 until height step limit).flatMap { y ->
        (0 until width step limit).map { x ->
            Tile(x, y, minOf(limit, width - x), minOf(limit, height - y))
        }
    }
