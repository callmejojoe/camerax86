package com.example.camerax86.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TilesTest {
    @Test
    fun aSmallPhotoIsOneTile() = assertEquals(listOf(Tile(0, 0, 30, 40)), tilesOf(30, 40, 64))

    @Test
    fun anExactFitHasNoEmptyTiles() = assertEquals(
        listOf(Tile(0, 0, 64, 64), Tile(64, 0, 64, 64)), tilesOf(128, 64, 64)
    )

    @Test
    fun everyPixelIsCoveredOnce() {
        val covered = Array(75) { IntArray(100) }
        for (tile in tilesOf(100, 75, 32)) {
            assertTrue(tile.width in 1..32 && tile.height in 1..32)
            for (y in tile.y until tile.y + tile.height) for (x in tile.x until tile.x + tile.width) covered[y][x]++
        }
        assertTrue(covered.all { row -> row.all { it == 1 } })
    }

    /** The buffers are made for the first one and reused. */
    @Test
    fun theFirstTileIsTheLargest() {
        val tiles = tilesOf(100, 75, 32)
        assertEquals(tiles.maxOf { it.width }, tiles.first().width)
        assertEquals(tiles.maxOf { it.height }, tiles.first().height)
    }

    @Test
    fun theMarginStopsAtTheEdgeOfThePicture() {
        assertEquals(Tile(0, 0, 36, 36), Tile(0, 0, 32, 32).grownBy(4, 100, 75))
        assertEquals(Tile(28, 28, 40, 40), Tile(32, 32, 32, 32).grownBy(4, 100, 75))
        assertEquals(Tile(92, 60, 8, 15), Tile(96, 64, 4, 11).grownBy(4, 100, 75))
    }
}
