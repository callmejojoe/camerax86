package com.example.camerax86.video

import kotlin.math.abs

/** The ways to get a size into a file, in the order they are tried. */
enum class RecordPath(val label: String) {
    /** The camera draws on the recorder's surface, and the recorder is set up the usual way. */
    PLAIN("direct"),
    /** The same, but with a capture rate, which 2K and 720p120 have always used. */
    RATED("direct with capture rate"),
    /** The camera draws on an OpenGL texture, which is then drawn on the recorder's surface. */
    GPU("GPU"),
    /** The same, from a larger camera size that is scaled down. */
    GPU_LARGER("GPU from a larger size")
}

/** Every way worth trying for a size, best first. */
fun pathsFor(option: VideoOption, hasLarger: Boolean): List<RecordPath> = buildList {
    if (option.standard) add(RecordPath.PLAIN)
    add(RecordPath.RATED)
    // High speed sessions only take a viewfinder and an encoder, so no OpenGL texture.
    if (option.route != FpsRoute.HIGH_SPEED) add(RecordPath.GPU)
    // Slow motion is tied to its size, so a larger one wouldn't be fast enough.
    if (hasLarger && option.group != VideoGroup.SLOW_MO) add(RecordPath.GPU_LARGER)
}

/** The smallest camera size above the option in exactly its shape, to scale down from. */
fun largerSize(sizes: List<Pair<Int, Int>>, option: VideoOption): Pair<Int, Int>? =
    sizes.filter { (w, h) -> w > option.width && abs(w.toFloat() / h / option.ratio - 1) < 0.002f }
        .minByOrNull { it.first }

/**
 * What it says about a size that [failed] in some ways and [worked] in another. Each way differs
 * from the one before in a single thing, so the first one that works points at the culprit.
 */
fun explainPaths(option: VideoOption, failed: Set<RecordPath>, worked: RecordPath?): String {
    val size = "${option.width}x${option.height}"
    val padding = if (option.height % 16 == 0) "" else
        " ${option.height} isn't a multiple of 16, which many encoders work in, so padding is a suspect."
    return when (worked) {
        null -> "Every way failed, with and without the GPU, so the encoder or frame rate is the limit."
        RecordPath.PLAIN -> "The usual way works."
        RecordPath.RATED ->
            if (RecordPath.PLAIN !in failed) "The usual way works."
            else "The camera and encoder can do $size. The recorder's default setup was the problem: it applies " +
                "the limits of the phone's recording profiles. A capture rate skips those, and 2K30 always had one."
        RecordPath.GPU -> "The camera delivers $size, but not straight into the recorder.$padding"
        RecordPath.GPU_LARGER -> "The camera can't deliver $size beside the viewfinder, not even to the GPU. " +
            "Scaling a larger size down works.$padding"
    }
}
