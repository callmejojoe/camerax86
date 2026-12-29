package com.example.camerax86.photo

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import com.example.camerax86.camera.photoName
import com.example.camerax86.location.Place
import com.example.camerax86.location.SECOND_PARTS
import com.example.camerax86.location.degreesMinutesSeconds
import com.example.camerax86.settings.PhotoFormat
import com.example.camerax86.video.VideoStore
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.update

/** Lives as long as the process, so a photo that finishes after the activity closes is still saved. */
val photoThread: ExecutorService = Executors.newSingleThreadExecutor()

class SavedPhoto(val uri: Uri, val mimeType: String)

/** Reads and writes photos in MediaStore. Everything here blocks, so call it off the main thread. */
class PhotoStore(context: Context) {
    private val resolver = context.contentResolver

    /** @param takenAt can be a while ago, if other photos had to be processed first */
    fun newPhotoValues(format: PhotoFormat, takenAt: Long) = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, photoName(format, takenAt))
        put(MediaStore.MediaColumns.MIME_TYPE, format.mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
    }

    /** @param exif see [developedExif] */
    fun saveBitmap(bitmap: Bitmap, format: PhotoFormat, takenAt: Long, exif: ByteArray?): Uri = write(format, takenAt) { file ->
        val out = if (exif == null) file else file.withExif(format, exif)
        val compress =
            if (format == PhotoFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        if (!bitmap.compress(compress, 95, out)) throw IOException("Couldn't encode $format")
    }

    /** Stores the camera's own JPEG, marking how it has to be turned to be upright. */
    fun saveJpegBytes(jpeg: ByteArray, takenAt: Long, rotation: Int, mirror: Boolean, place: Place?): Uri {
        val uri = write(PhotoFormat.JPEG, takenAt) { it.write(jpeg) }
        resolver.openFileDescriptor(uri, "rw")?.use {
            ExifInterface(it.fileDescriptor).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation(rotation, mirror).toString())
                if (place != null) setPlace(place)
                saveAttributes()
            }
        }
        return uri
    }

    private fun write(format: PhotoFormat, takenAt: Long, block: (OutputStream) -> Unit): Uri {
        val values = newPhotoValues(format, takenAt).apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore refused the photo")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Couldn't open $uri")
            // PNGs come in many tiny pieces, and each write to shared storage is slow.
            out.buffered(1 shl 16).use(block)
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null) // don't leave half a photo behind
            throw e
        }
        return uri
    }

    /** The newest photo or video taken by this app. It can see its own files without a permission. */
    fun latest(newerThan: Long = 0): SavedPhoto? = listOfNotNull(
        newestIn(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, FOLDER, newerThan),
        newestIn(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, VideoStore.FOLDER, newerThan)
    ).maxByOrNull { it.first }?.second

    /** Everything added later has a higher one, photos and videos alike. 0 if there is nothing yet. */
    fun newestId(): Long = listOf(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    ).maxOf { collection ->
        val id = MediaStore.MediaColumns._ID
        val cursor = resolver.query(collection, arrayOf(id), null, null, "$id DESC")
            ?: throw IOException("MediaStore didn't answer")
        cursor.use { if (it.moveToFirst()) it.getLong(0) else 0 }
    }

    private fun newestIn(collection: Uri, folder: String, newerThan: Long): Pair<Long, SavedPhoto>? = resolver.query(
        collection,
        arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED
        ),
        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND " +
            "${MediaStore.MediaColumns._ID} > ?",
        arrayOf("$folder/", "$newerThan"),
        "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC"
    )?.use { c ->
        if (!c.moveToFirst()) return null
        c.getLong(2) to SavedPhoto(ContentUris.withAppendedId(collection, c.getLong(0)), c.getString(1) ?: "*/*")
    }

    /** What a file that the user picked is called, or nothing if that isn't known. */
    fun nameOf(uri: Uri): String =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }.orEmpty()

    fun thumbnail(uri: Uri): Bitmap = resolver.loadThumbnail(uri, Size(256, 256), null)

    /** The stored pixel size, before any EXIF rotation. */
    fun sizeOf(uri: Uri): Size? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        return if (bounds.outWidth > 0) Size(bounds.outWidth, bounds.outHeight) else null
    }

    /** The most useful metadata that is really in the file, for the log. */
    fun metadataOf(uri: Uri): String = resolver.openFileDescriptor(uri, "r")?.use { file ->
        val exif = ExifInterface(file.fileDescriptor)
        listOf(
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_ISO_SPEED_RATINGS,
            ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH,
            ExifInterface.TAG_ORIENTATION
        ).joinToString { "$it=${exif.getAttribute(it) ?: "missing"}" } +
            // Not where, because logs get shared.
            ", Location=" + if (exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null) "yes" else "no"
    } ?: "no file"

    private companion object {
        const val FOLDER = "DCIM/camerax86"
    }
}

private fun ExifInterface.setPlace(place: Place) {
    fun angle(degrees: Double) = degreesMinutesSeconds(degrees).let { (d, m, s) -> "$d/1,$m/1,$s/$SECOND_PARTS" }
    setAttribute(ExifInterface.TAG_GPS_LATITUDE, angle(place.latitude))
    setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, place.latitudeRef)
    setAttribute(ExifInterface.TAG_GPS_LONGITUDE, angle(place.longitude))
    setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, place.longitudeRef)
}

/** Decodes a camera JPEG and bakes rotation and mirroring into the pixels. */
fun decodeUpright(jpeg: ByteArray, rotation: Int, mirror: Boolean): Bitmap {
    val source = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        ?: throw IOException("Couldn't decode the photo")
    return upright(source, rotation, mirror)
}

/** Recycles [source] unless it can stay as it is. */
fun upright(source: Bitmap, rotation: Int, mirror: Boolean): Bitmap {
    if (rotation == 0 && !mirror) return source
    val matrix = Matrix().apply {
        postRotate(rotation.toFloat())
        if (mirror) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, false)
        .also { if (it !== source) source.recycle() }
}

/** EXIF orientation for "rotate clockwise, then flip left to right". */
fun exifOrientation(rotation: Int, mirror: Boolean): Int = when (rotation) {
    90 -> if (mirror) ExifInterface.ORIENTATION_TRANSPOSE else ExifInterface.ORIENTATION_ROTATE_90
    180 -> if (mirror) ExifInterface.ORIENTATION_FLIP_VERTICAL else ExifInterface.ORIENTATION_ROTATE_180
    270 -> if (mirror) ExifInterface.ORIENTATION_TRANSVERSE else ExifInterface.ORIENTATION_ROTATE_270
    else -> if (mirror) ExifInterface.ORIENTATION_FLIP_HORIZONTAL else ExifInterface.ORIENTATION_NORMAL
}
