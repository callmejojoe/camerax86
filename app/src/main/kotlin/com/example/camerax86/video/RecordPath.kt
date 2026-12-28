package com.example.camerax86.video

import kotlin.math.abs

/** What the camera delivers to the GPU for a size, in the order they are tried. */
enum class RecordPath(val label: String) {
    SAME_SIZE("same size"),
    /** Scaled down by the GPU. */
    LARGER("from a larger size")
}

/**
 * Every way worth trying for a size, best first.
 *
 * @param listed whether the camera says it can deliver the size itself
 */
fun pathsFor(option: VideoOption, listed: Boolean, hasLarger: Boolean): List<RecordPath> {
    // Slow motion is tied to its size, so a larger one wouldn't be fast enough.
    if (!hasLarger || option.group == VideoGroup.SLOW_MO) return listOf(RecordPath.SAME_SIZE)
    return if (listed) listOf(RecordPath.SAME_SIZE, RecordPath.LARGER)
        else listOf(RecordPath.LARGER, RecordPath.SAME_SIZE)
}

/** The smallest camera size above the option in exactly its shape, to scale down from. */
fun largerSize(sizes: List<Pair<Int, Int>>, option: VideoOption): Pair<Int, Int>? =
    sizes.filter { (w, h) -> w > option.width && abs(w.toFloat() / h / option.ratio - 1) < 0.002f }
        .minByOrNull { it.first }

/** What it says about a size if only [worked] did, or nothing at all. */
fun explainPaths(option: VideoOption, worked: RecordPath?): String {
    val size = "${option.width}x${option.height}"
    return when (worked) {
        null -> "Every way failed, so the encoder or frame rate is the limit."
        RecordPath.SAME_SIZE -> "The usual way works."
        RecordPath.LARGER -> "The camera can't deliver $size. Scaling a larger size down works." +
            if (option.height % 16 == 0) "" else
                " ${option.height} isn't a multiple of 16, which many cameras work in, so padding is a suspect."
    }
}
