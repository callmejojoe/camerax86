package com.example.camerax86.merge

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Where to find each spot of the first photo in another one, because hands never hold still. Counts
 * in pixels of the [SmallPicture], from its centre. The three numbers are for x, y and everywhere,
 * so it covers turning and slight zooming too.
 */
class Movement(private val dx: FloatArray, private val dy: FloatArray, val centreX: Float, val centreY: Float) {
    fun dx(x: Float, y: Float) = dx[0] * (x - centreX) + dx[1] * (y - centreY) + dx[2]
    fun dy(x: Float, y: Float) = dy[0] * (x - centreX) + dy[1] * (y - centreY) + dy[2]
    /** Per pixel to the right. */
    val dxStep get() = dx[0]
    val dyStep get() = dy[0]

    /** In pixels of the photo. */
    override fun toString() = "%.1f,%.1f px, turned %.2f°".format(
        dx[2] * SHRINK, dy[2] * SHRINK, Math.toDegrees((dy[0] - dx[1]) / 2.0)
    )

    companion object {
        fun none() = Movement(FloatArray(3), FloatArray(3), 0f, 0f)
    }
}

/** How far a whole photo can be off, in steps of the smallest version that is compared. */
private const val SEARCH = 6
private const val SMALLEST = 48
/** How much further a corner can be off than the middle. */
private const val TILE_SEARCH = 4
private const val TILE = 64
/** One bad spot, like something that moved, shouldn't outweigh the rest. */
private const val MOST_DIFFERENT = 0.01f

/** @param like the first photo as bright as [other], see [ToneMatch] */
fun findMovement(like: Plane, other: Plane): Movement {
    val pairs = generateSequence(like to other) { (a, b) -> a.halved() to b.halved() }
        .takeWhile { (a, _) -> minOf(a.width, a.height) >= SMALLEST }.toList()
    if (pairs.isEmpty()) return Movement.none()
    var x = 0
    var y = 0
    for ((level, pair) in pairs.withIndex().reversed()) {
        val (a, b) = pair
        val reach = if (level == pairs.lastIndex) SEARCH else 1
        val everything = Area(0, 0, a.width, a.height)
        val tried = grid(x, y, reach)
        val differences = FloatArray(tried.size)
        inParallel(tried.size) { differences[it] = difference(a, b, everything, tried[it].first, tried[it].second) }
        val best = tried[differences.indices.minBy { differences[it] }]
        x = best.first
        y = best.second
        if (level > 0) {
            x *= 2
            y *= 2
        }
    }

    val columns = like.width / TILE
    val rows = like.height / TILE
    val tiles = List(columns * rows) {
        Area(it % columns * TILE + like.width % TILE / 2, it / columns * TILE + like.height % TILE / 2, TILE, TILE)
    }
    fun findTiles(other: Plane, x: Int, y: Int, reach: Int): List<Spot> {
        val found = arrayOfNulls<Spot>(tiles.size)
        inParallel(tiles.size) { found[it] = findTile(like, other, tiles[it], x, y, reach) }
        return found.filterNotNull()
    }
    var movement = Movement(floatArrayOf(0f, 0f, x.toFloat()), floatArrayOf(0f, 0f, y.toFloat()), like.width / 2f, like.height / 2f)
        .fitTo(findTiles(other, x, y, TILE_SEARCH))
    // Places between two pixels are only a guess, which gets better the less is left to find.
    repeat(2) {
        val spots = findTiles(other.movedBy(movement), 0, 0, reach = 1)
        movement = movement.fitTo(spots.map { it.movedBy(movement.dx(it.x, it.y), movement.dy(it.x, it.y)) })
    }
    return movement
}

/** What this one shows, but where the first photo has it. */
fun Plane.movedBy(movement: Movement) = Plane(width, height).also { moved ->
    inParallel(height) { y ->
        val from = values
        val width = width
        val mostX = width - 1.001f
        val mostY = height - 1.001f
        var fromX = movement.dx(0f, y.toFloat())
        var fromY = y + movement.dy(0f, y.toFloat())
        val stepX = 1 + movement.dxStep
        val stepY = movement.dyStep
        for (to in y * width until (y + 1) * width) {
            val x = if (fromX < 0) 0f else if (fromX > mostX) mostX else fromX
            val row = if (fromY < 0) 0f else if (fromY > mostY) mostY else fromY
            val left = x.toInt()
            val top = row.toInt()
            val at = top * width + left
            val above = from[at] + (from[at + 1] - from[at]) * (x - left)
            val below = from[at + width] + (from[at + width + 1] - from[at + width]) * (x - left)
            moved.values[to] = above + (below - above) * (row - top)
            fromX += stepX
            fromY += stepY
        }
    }
}

private class Area(val x: Int, val y: Int, val width: Int, val height: Int)

/** @param sureness how much worse it gets right beside the best place */
private class Spot(val x: Float, val y: Float, val dx: Float, val dy: Float, val sureness: Float) {
    fun movedBy(x: Float, y: Float) = Spot(this.x, this.y, dx + x, dy + y, sureness)
}

private fun grid(x: Int, y: Int, reach: Int) =
    (-reach..reach).flatMap { dy -> (-reach..reach).map { dx -> x + dx to y + dy } }

/** Per pixel, and only where they overlap. */
private fun difference(a: Plane, b: Plane, area: Area, dx: Int, dy: Int): Float {
    val left = maxOf(area.x, -dx)
    val right = minOf(area.x + area.width, b.width - dx)
    val top = maxOf(area.y, -dy)
    val bottom = minOf(area.y + area.height, b.height - dy)
    val count = (right - left) * (bottom - top)
    if (right <= left || count < area.width * area.height / 2) return Float.MAX_VALUE
    var sum = 0f
    val from = a.values
    val to = b.values
    for (y in top until bottom) {
        val at = y * a.width
        val there = (y + dy) * b.width + dx
        for (x in left until right) {
            val difference = from[at + x] - to[there + x]
            val square = difference * difference
            sum += if (square < MOST_DIFFERENT) square else MOST_DIFFERENT
        }
    }
    return sum / count
}

private fun findTile(like: Plane, other: Plane, tile: Area, x: Int, y: Int, reach: Int): Spot? {
    val side = 2 * reach + 1
    val differences = grid(x, y, reach).map { difference(like, other, tile, it.first, it.second) }
    val best = differences.indices.minBy { differences[it] }
    val column = best % side
    val row = best / side
    // At the edge, the real place is probably further away.
    if (column == 0 || row == 0 || column == side - 1 || row == side - 1) return null
    val (left, right) = differences[best - 1] to differences[best + 1]
    val (above, below) = differences[best - side] to differences[best + side]
    if (maxOf(left, right, above, below) == Float.MAX_VALUE) return null
    val middle = differences[best]
    val acrossX = left + right - 2 * middle
    val acrossY = above + below - 2 * middle
    val sureness = minOf(acrossX, acrossY)
    if (sureness < 1e-6f) return null // nothing to see there, like in a clear sky
    return Spot(
        tile.x + tile.width / 2f, tile.y + tile.height / 2f,
        x + column - reach + (left - right) / (2 * acrossX),
        y + row - reach + (above - below) / (2 * acrossY),
        sqrt(sureness)
    )
}

/** Leaves out the spots that went another way than the rest, because something moved there. */
private fun Movement.fitTo(spots: List<Spot>): Movement {
    if (spots.isEmpty()) return this
    val middleX = spots.map { it.dx }.sorted()[spots.size / 2]
    val middleY = spots.map { it.dy }.sorted()[spots.size / 2]
    var movement = Movement(floatArrayOf(0f, 0f, middleX), floatArrayOf(0f, 0f, middleY), centreX, centreY)
    // First generous, because the corners move differently when the phone turns.
    for (allowed in listOf(3f, 1f, 0.4f)) {
        val good = spots.filter { abs(it.dx - movement.dx(it.x, it.y)) < allowed && abs(it.dy - movement.dy(it.x, it.y)) < allowed }
        // Too few could all be on the same thing.
        if (good.size < 6 || good.size < spots.size / 3) return movement
        movement = Movement(
            solve(good, centreX, centreY) { it.dx } ?: return movement,
            solve(good, centreX, centreY) { it.dy } ?: return movement, centreX, centreY
        )
    }
    return movement
}

/** Weighted least squares for a·x + b·y + c. Null if the spots are all in one line. */
private fun solve(spots: List<Spot>, centreX: Float, centreY: Float, value: (Spot) -> Float): FloatArray? {
    val m = Array(3) { DoubleArray(4) }
    for (spot in spots) {
        val row = doubleArrayOf((spot.x - centreX).toDouble(), (spot.y - centreY).toDouble(), 1.0, value(spot).toDouble())
        for (i in 0..2) for (j in 0..3) m[i][j] += spot.sureness * row[i] * row[j]
    }
    for (i in 0..2) {
        val pivot = (i..2).maxBy { abs(m[it][i]) }
        m[i] = m[pivot].also { m[pivot] = m[i] }
        if (abs(m[i][i]) < 1e-9) return null
        for (other in 0..2) if (other != i) {
            val factor = m[other][i] / m[i][i]
            for (j in i..3) m[other][j] -= factor * m[i][j]
        }
    }
    return FloatArray(3) { (m[it][3] / m[it][it]).toFloat() }
}
