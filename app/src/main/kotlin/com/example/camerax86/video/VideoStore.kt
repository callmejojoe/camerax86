package com.example.camerax86.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import com.example.camerax86.camera.videoName
import com.example.camerax86.location.Place
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.flow.update

/** A video being written. It stays invisible to other apps until it is published. */
class VideoFile(val uri: Uri, val descriptor: ParcelFileDescriptor, val createdAt: Long)

/** What a saved file really contains, as opposed to what was asked for. */
data class VideoInfo(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val mimeType: String,
    val durationMs: Long,
    val fps: Double,
    /** Average of the whole file, sound included. */
    val bitrate: Int,
    val hasAudio: Boolean,
    val bytes: Long
) {
    override fun toString() = "${width}x$height rotated $rotation, %.2f fps, $mimeType, %.1f Mbps, %.1f s, %.1f MB, %s"
        .format(fps, bitrate / 1e6, durationMs / 1e3, bytes / 1e6, if (hasAudio) "with sound" else "no sound")
}

/** Videos in MediaStore. Everything here blocks, so call it off the main thread. */
class VideoStore(private val context: Context) {
    private val resolver = context.contentResolver

    fun create(): VideoFile {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, videoName(now))
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore refused the video")
        try {
            val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Couldn't open $uri")
            return VideoFile(uri, descriptor, now)
        } catch (e: Exception) {
            delete(uri)
            throw e
        }
    }

    /** Adds what MediaRecorder leaves out, once it is done with the file. Returns the size, for [removeTags]. */
    fun addTags(file: VideoFile, place: Place?): Int {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        return taggerFor(file.descriptor).add(
            listOfNotNull(
                VideoTag.MAKE to Build.MANUFACTURER,
                VideoTag.MODEL to Build.MODEL,
                VideoTag.SOFTWARE to "Camerax86 $version",
                VideoTag.DATE to SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(file.createdAt),
                place?.let { VideoTag.LOCATION to it.iso6709() }
            ).toMap()
        )
    }

    fun removeTags(uri: Uri, size: Int) {
        resolver.openFileDescriptor(uri, "rw")?.use { taggerFor(it).remove(size) }
    }

    /** The streams don't own the descriptor, so they need no closing. */
    private fun taggerFor(file: ParcelFileDescriptor) = VideoTagger(
        FileInputStream(file.fileDescriptor).channel, FileOutputStream(file.fileDescriptor).channel
    )

    fun publish(uri: Uri) {
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
    }

    fun delete(uri: Uri) {
        runCatching { resolver.delete(uri, null, null) }
    }

    /** Throws if the file isn't a playable video. */
    fun inspect(uri: Uri): VideoInfo {
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            extractor.setDataSource(context, uri, null)
            retriever.setDataSource(context, uri)
            val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            fun MediaFormat.mime() = getString(MediaFormat.KEY_MIME).orEmpty()
            fun number(key: Int) = retriever.extractMetadata(key)?.toLongOrNull()

            val video = tracks.find { it.mime().startsWith("video/") } ?: throw IOException("No video track")
            val durationMs = number(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: 0
            if (durationMs <= 0) throw IOException("The video is empty")
            // The sound can run slightly longer, which would make the frame rate look too low.
            val videoMs = if (video.containsKey(MediaFormat.KEY_DURATION)) {
                video.getLong(MediaFormat.KEY_DURATION) / 1000.0
            } else durationMs.toDouble()
            val frames = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT) ?: 0
            val bytes = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0
            return VideoInfo(
                width = video.getInteger(MediaFormat.KEY_WIDTH),
                height = video.getInteger(MediaFormat.KEY_HEIGHT),
                rotation = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0,
                mimeType = video.mime(),
                durationMs = durationMs,
                fps = if (videoMs > 0) frames * 1000.0 / videoMs else 0.0,
                bitrate = (bytes * 8 * 1000 / durationMs).toInt(),
                hasAudio = tracks.any { it.mime().startsWith("audio/") },
                bytes = bytes
            )
        } finally {
            extractor.release()
            retriever.release()
        }
    }

    fun freeBytes(): Long {
        val folder = context.getExternalFilesDir(null) ?: context.filesDir
        return runCatching { StatFs(folder.path).availableBytes }.getOrDefault(0)
    }

    companion object {
        /** The same as for photos. DCIM takes both, also on Android 10. */
        const val FOLDER = "DCIM/camerax86"
    }
}
