package com.example.camerax86.video

/** How a saved file compares with what was asked for. */
class VideoCheck(
    /** For the log. */
    val report: String,
    /** Something is off, though not always wrong. */
    val suspicious: Boolean,
    /** What makes this recording a failure, or null if it's fine. */
    val problem: String?,
    /** False if it was too short to judge the frame rate. */
    val conclusive: Boolean
)

/**
 * @param drawn what the GPU handed to the recorder
 * @param heavyLook whether it had expensive effects to draw, which can be what made it slow
 */
fun checkVideo(
    plan: RecordPlan, info: VideoInfo, sensorFps: Double, drawn: FrameCount, gpuError: Throwable?, cameraBroke: Boolean,
    heavyLook: Boolean = false
): VideoCheck {
    val option = plan.option
    val sizeFits = maxOf(info.width, info.height) == maxOf(option.width, option.height) &&
        minOf(info.width, info.height) == minOf(option.width, option.height)
    val longEnough = info.durationMs >= 2000
    // With a range such as 5 to 30, slowing down in the dark is normal.
    // While the lens is changed the picture stands still, which isn't a fault either.
    val movingMs = info.durationMs - drawn.frozen / 1e6
    val fps = if (movingMs > 0) info.fps * info.durationMs / movingMs else info.fps
    val slow = longEnough && option.minFps == option.fps && fps < option.fps * 0.9
    val repeated = longEnough && !slow && sensorFps > 0 && sensorFps < info.fps * 0.8
    val gaps = drawn.missed > drawn.frames / 100
    val bitrateOff = info.bitrate !in (plan.bitrate * 0.6).toInt()..(plan.bitrate * 1.4).toInt()
    return VideoCheck(
        report = "Saved ${info.width}x${info.height}, %.2f fps, ${info.mimeType}\n".format(info.fps) +
            "Asked for $plan\nGot $info\nThe camera reported %.1f fps".format(sensorFps) +
            ", the GPU drew ${drawn.frames} frames and missed ${drawn.missed}" +
            (if (drawn.frozen > 0) ", frozen for %.1f s to change the lens".format(drawn.frozen / 1e9) else "") +
            (if (repeated) "\nThe file has more frames than the camera reported, so some may be repeated" else "") +
            (if (bitrateOff) "\nBitrate is far off, which is normal for very still scenes" else "") +
            if (!longEnough) "\nToo short to judge the frame rate" else "",
        suspicious = !sizeFits || slow || bitrateOff || repeated || gaps,
        problem = when {
            gpuError != null -> "the GPU failed: $gpuError"
            cameraBroke -> "the camera failed while recording"
            !sizeFits -> "saved ${info.width}x${info.height}"
            !info.mimeType.equals(plan.codec.mimeType, ignoreCase = true) -> "saved ${info.mimeType}"
            slow && !heavyLook -> "only %.1f fps".format(fps)
            else -> null
        },
        conclusive = longEnough && !slow
    )
}
