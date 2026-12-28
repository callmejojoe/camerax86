package com.example.camerax86.video

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import com.example.camerax86.camera.mbpsLabel
import com.example.camerax86.logging.CameraLog
import com.example.camerax86.logging.LogLevel

enum class RecordState { IDLE, STARTING, RECORDING, PAUSED, SAVING }

private const val AUDIO_SAMPLE_RATE = 48_000
const val AUDIO_BITRATE = 128_000

/** One way to make a recording. */
data class RecordPlan(
    val option: VideoOption,
    val codec: VideoCodec,
    val bitrate: Int,
    val sound: Boolean,
    val path: RecordPath
) {
    fun sameSizeAs(other: RecordPlan) = option == other.option && codec == other.codec

    override fun toString() = "${option.title} (${option.key}, ${option.route}, ${path.label}) ${codec.label} " +
        "${mbpsLabel(bitrate)} ${if (sound) "with sound" else "no sound"}"
}

/**
 * A recording in progress.
 *
 * @param rotation what the file tells players, see [orientationHint]
 * @param deviceTurn how the phone was held at the start, which decides what is up for the whole video
 */
class Recording(
    val plan: RecordPlan,
    val recorder: MediaRecorder,
    val gpu: GpuPath,
    val file: VideoFile,
    /** Of the lens in use. */
    var watcher: VideoSession.Watcher,
    val rotation: Int,
    val deviceTurn: Int
) {
    /** Then it says nothing about how well a single lens records. */
    var lensChanged = false
    private var counted = 0L
    private var runningSince: Long? = SystemClock.elapsedRealtime()
    /** Without the pauses. */
    val elapsedMs get() = counted + (runningSince?.let { SystemClock.elapsedRealtime() - it } ?: 0)

    fun clock(running: Boolean) {
        counted = elapsedMs
        runningSince = if (running) SystemClock.elapsedRealtime() else null
    }
}

@Suppress("DEPRECATION") // the other constructor needs API 31
fun newRecorder(context: Context) =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()

/**
 * Sets the recorder up and prepares it. The order of these calls matters to MediaRecorder.
 *
 * @param rotation see [orientationHint]
 * @param onStopped called when the recorder can't go on, but what it has can still be saved
 */
fun MediaRecorder.prepareFor(
    plan: RecordPlan,
    file: VideoFile,
    rotation: Int,
    maxBytes: Long,
    log: CameraLog,
    onStopped: (level: LogLevel, reason: String) -> Unit
) {
    val option = plan.option
    if (plan.sound) setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
    setVideoSource(MediaRecorder.VideoSource.SURFACE)
    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
    setOutputFile(file.descriptor.fileDescriptor)
    setVideoEncoder(plan.codec.recorderId)
    setVideoSize(option.width, option.height)
    setVideoFrameRate(option.fps)
    setVideoEncodingBitRate(plan.bitrate)
    // Without this, MediaRecorder quietly shrinks anything above the phone's recording
    // profiles. At the same rate as the video it doesn't slow anything down.
    setCaptureRate(option.fps.toDouble())
    if (plan.sound) {
        setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        setAudioSamplingRate(AUDIO_SAMPLE_RATE)
        setAudioEncodingBitRate(AUDIO_BITRATE)
        setAudioChannels(1)
    }
    setOrientationHint(rotation)
    // Some phones refuse limits above 4 GB. The storage check while recording covers those.
    runCatching { setMaxFileSize(maxBytes) }
        .onFailure { log(LogLevel.INFO, "Record", "No file size limit: $it") }
    setOnInfoListener { _, what, extra ->
        if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
            onStopped(LogLevel.WARN, "Maximum file size reached, video saved")
        } else log(LogLevel.DEBUG, "Record", "Recorder info $what/$extra")
    }
    setOnErrorListener { _, what, extra ->
        log(LogLevel.ERROR, "Record", "Recorder error $what/$extra")
        onStopped(LogLevel.ERROR, "Recorder error, video saved")
    }
    prepare()
}
