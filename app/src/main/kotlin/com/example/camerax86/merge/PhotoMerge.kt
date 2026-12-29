package com.example.camerax86.merge

import kotlin.math.exp

/** What to make of several photos of the same thing. */
enum class MergeKind {
    /** Equally exposed: the average has less noise. */
    AVERAGE,
    /** Exposed differently: takes each part of the scene from where it is neither too dark nor too bright. */
    EXPOSURES
}

/**
 * Merges [photos] into [result], which has the same size. The first one decides what the result
 * shows: the others are lined up with it, and left out wherever something moved.
 *
 * The weighing happens at a quarter of the size, so that it is quick and one noisy pixel doesn't
 * decide anything. Only the last step reads every pixel. Returns a description for the log.
 */
fun merge(photos: List<Picture>, kind: MergeKind, result: Picture): String {
    require(photos.isNotEmpty() && photos.all { it.width == photos[0].width && it.height == photos[0].height })
    val first = shrink(photos[0])
    val movements = mutableListOf(Movement.none())
    val lined = mutableListOf(first)
    val trust = mutableListOf(Plane(first.width, first.height).also { it.values.fill(1f) })
    for (photo in photos.drop(1)) {
        val other = shrink(photo)
        val movement = findMovement(ToneMatch(first.luma, other.luma).apply(first.luma), other.luma)
        val moved = other.movedBy(movement)
        movements += movement
        trust += trustIn(first, moved, movement)
        // An average doesn't need them any more, and six of them would fill the app's memory.
        if (kind == MergeKind.EXPOSURES) lined += moved
    }
    val correction = when (kind) {
        MergeKind.AVERAGE -> null
        MergeKind.EXPOSURES -> {
            lined.zip(trust).forEachIndexed { i, (picture, weights) -> weights.favourWellExposed(picture, isFirst = i == 0) }
            normalise(trust)
            correctionFor(lined, trust)
        }
    }
    if (correction == null) normalise(trust)
    blend(photos, movements, trust, correction, result)
    return movements.zip(trust).drop(1).joinToString("; ") { (movement, weights) ->
        "$movement, share %.0f%%".format(weights.values.average() * 100)
    }
}

/** Lined up with the first one. */
private fun SmallPicture.movedBy(movement: Movement) =
    SmallPicture(red.movedBy(movement), green.movedBy(movement), blue.movedBy(movement))

/**
 * 1 where [other] shows the same as [first], down to 0 where it doesn't. Allows for noise, and for
 * edges, which are never lined up perfectly.
 */
private fun trustIn(first: SmallPicture, other: SmallPicture, movement: Movement): Plane {
    val tones = ToneMatch(first.luma, other.luma)
    val width = first.width
    val height = first.height
    val off = Plane(width, height)
    inParallel(height) { y ->
        val here = first.luma.values
        val there = other.luma.values
        val lowest = tones.lowest
        val highest = tones.highest
        for (i in y * width until (y + 1) * width) {
            val level = (here[i] * 255 + 0.5f).toInt()
            val value = there[i]
            off.values[i] = if (value < lowest[level]) lowest[level] - value
                else if (value > highest[level]) value - highest[level] else 0f
        }
    }
    val noise = off.values.sortedArray()[off.values.size / 2]
    val allowed = maxOf(4 * noise, 4 / 255f)
    val darkest = other.luma.lowestAround()
    val brightest = other.luma.highestAround()
    val trust = Plane(width, height)
    inParallel(height) { y ->
        var fromX = movement.dx(0f, y.toFloat())
        var fromY = y + movement.dy(0f, y.toFloat())
        val stepX = 1 + movement.dxStep
        val stepY = movement.dyStep
        for (i in y * width until (y + 1) * width) {
            // Outside of the other photo it stays 0.
            if (fromX >= 0 && fromY >= 0 && fromX <= width - 1 && fromY <= height - 1) {
                val limit = allowed + 0.4f * (brightest.values[i] - darkest.values[i])
                val share = 2 - off.values[i] / limit
                trust.values[i] = if (share < 0) 0f else if (share > 1) 1f else share
            }
            fromX += stepX
            fromY += stepY
        }
    }
    return trust.lowestAround().smooth()
}

/** What [combine] makes of each value and its eight neighbours, first within the rows and then across them. */
private inline fun Plane.around(crossinline combine: (Float, Float, Float) -> Float): Plane {
    val width = width
    val height = height
    val inRows = Plane(width, height)
    inParallel(height) { y ->
        val from = values
        val start = y * width
        val end = start + width - 1
        for (i in start..end) {
            inRows.values[i] = combine(from[if (i > start) i - 1 else i], from[i], from[if (i < end) i + 1 else i])
        }
    }
    val result = Plane(width, height)
    inParallel(height) { y ->
        val from = inRows.values
        val above = if (y > 0) -width else 0
        val below = if (y < height - 1) width else 0
        for (i in y * width until (y + 1) * width) result.values[i] = combine(from[i + above], from[i], from[i + below])
    }
    return result
}

private fun Plane.lowestAround() = around { a, b, c -> if (a < b) (if (a < c) a else c) else (if (b < c) b else c) }
private fun Plane.highestAround() = around { a, b, c -> if (a > b) (if (a > c) a else c) else (if (b > c) b else c) }
private fun Plane.smooth() = around { a, b, c -> (a + b + c) * (1 / 3f) }

private const val STEPS = 1023
/** How much a colour counts, from black to white. */
private val WellExposed = FloatArray(STEPS + 1) { exp(-12.5f * (it / STEPS.toFloat() - 0.5f).let { off -> off * off }) }

/** Colours in the middle of the range count most. The [isFirst] one steps in where no other is trusted. */
private fun Plane.favourWellExposed(picture: SmallPicture, isFirst: Boolean) = inParallel(height) { y ->
    val red = picture.red.values
    val green = picture.green.values
    val blue = picture.blue.values
    val table = WellExposed
    val always = if (isFirst) 1e-3f else 0f
    for (i in y * width until (y + 1) * width) {
        values[i] = values[i] * table[(red[i] * STEPS).toInt()] * table[(green[i] * STEPS).toInt()] *
            table[(blue[i] * STEPS).toInt()] + always
    }
}

private fun normalise(weights: List<Plane>) = inParallel(weights[0].height) { y ->
    val width = weights[0].width
    val all = Array(weights.size) { weights[it].values }
    for (i in y * width until (y + 1) * width) {
        var sum = 0f
        for (values in all) sum += values[i]
        for (values in all) values[i] /= sum
    }
}

/**
 * Just adding up differently exposed photos leaves visible borders where one takes over from another.
 * Exposure fusion (Mertens, Kautz, Van Reeth) hides them by blending coarse structures over a wide
 * area and fine ones over a narrow one. This is the difference between the two, for each colour.
 */
private fun correctionFor(pictures: List<SmallPicture>, weights: List<Plane>): List<Plane> {
    val softened = weights.map(::gaussians)
    return (0..2).map { c ->
        val layers = pictures.map { gaussians(it.colours[c]) }
        var blended: Plane? = null
        for (level in layers[0].indices.reversed()) {
            val size = layers[0][level]
            val sum = blended?.let { doubled(it, size.width, size.height) } ?: Plane(size.width, size.height)
            for (i in pictures.indices) {
                val coarser = layers[i].getOrNull(level + 1)?.let { doubled(it, size.width, size.height) }
                    ?: Plane(size.width, size.height)
                sum.addDetails(layers[i][level].values, coarser.values, softened[i][level].values)
            }
            blended = sum
        }
        val fused = blended!!
        val nothing = Plane(fused.width, fused.height)
        for (i in pictures.indices) fused.addDetails(nothing.values, pictures[i].colours[c].values, weights[i].values)
        fused
    }
}

/** What [layer] has and [coarser] doesn't, by its [share]. */
private fun Plane.addDetails(layer: FloatArray, coarser: FloatArray, share: FloatArray) = inParallel(height) { y ->
    val sum = values
    for (i in y * width until (y + 1) * width) sum[i] += share[i] * (layer[i] - coarser[i])
}

/** Each one half as large as the one before. */
private fun gaussians(plane: Plane): List<Plane> =
    generateSequence(plane) { it.blurredAndHalved() }.takeWhile { minOf(it.width, it.height) >= 8 }.toList()
        .ifEmpty { listOf(plane) }

/** Weighs five values in a row by 1, 4, 6, 4 and 1. Beyond the edge, the last one repeats. */
private fun Plane.blurredAndHalved(): Plane {
    val width = width
    val height = height
    val narrow = Plane((width + 1) / 2, height)
    inParallel(height) { y ->
        val from = values
        val start = y * width
        val end = start + width - 1
        var to = y * narrow.width
        for (i in start..end step 2) {
            val a = from[if (i - 2 >= start) i - 2 else start]
            val b = from[if (i - 1 >= start) i - 1 else start]
            val d = from[if (i + 1 <= end) i + 1 else end]
            val e = from[if (i + 2 <= end) i + 2 else end]
            narrow.values[to++] = (a + e + 4 * (b + d) + 6 * from[i]) * (1 / 16f)
        }
    }
    val half = Plane(narrow.width, (height + 1) / 2)
    inParallel(half.height) { y ->
        val from = narrow.values
        val size = narrow.width
        val row = 2 * y
        val a = maxOf(row - 2, 0) * size
        val b = maxOf(row - 1, 0) * size
        val c = row * size
        val d = minOf(row + 1, height - 1) * size
        val e = minOf(row + 2, height - 1) * size
        for (x in 0 until size) {
            half.values[y * size + x] = (from[a + x] + from[e + x] + 4 * (from[b + x] + from[d + x]) + 6 * from[c + x]) * (1 / 16f)
        }
    }
    return half
}

private fun doubled(plane: Plane, width: Int, height: Int): Plane {
    val result = Plane(width, height)
    inParallel(height) { y ->
        val from = plane.values
        val top = minOf(y / 2, plane.height - 1)
        val above = top * plane.width
        val below = (if (y % 2 == 0) top else minOf(top + 1, plane.height - 1)) * plane.width
        val last = plane.width - 1
        for (x in 0 until width) {
            val left = if (x shr 1 < last) x shr 1 else last
            val right = if (x and 1 == 0 || left == last) left else left + 1
            result.values[y * width + x] = (from[above + left] + from[above + right] + from[below + left] + from[below + right]) * 0.25f
        }
    }
    return result
}
