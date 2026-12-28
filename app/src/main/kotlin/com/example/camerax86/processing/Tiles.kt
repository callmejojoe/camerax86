package com.example.camerax86.processing

data class Tile(val x: Int, val y: Int, val width: Int, val height: Int)

/** Splits a picture into pieces of at most [limit] by [limit] pixels. */
fun tilesOf(width: Int, height: Int, limit: Int): List<Tile> =
    (0 until height step limit).flatMap { y ->
        (0 until width step limit).map { x ->
            Tile(x, y, minOf(limit, width - x), minOf(limit, height - y))
        }
    }
