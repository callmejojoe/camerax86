package com.example.camerax86.photo

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.os.SystemClock
import android.provider.MediaStore
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import com.example.camerax86.location.Place
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import com.example.camerax86.merge.BitmapPicture
import com.example.camerax86.merge.MergeKind
import com.example.camerax86.merge.merge
import com.example.camerax86.processing.ProcessingProfile
import com.example.camerax86.settings.PhotoFormat
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** A DNG is always the sensor's own data, whatever the profile. The others are only decoded if they have to be. */
fun needsDeveloping(format: PhotoFormat, profile: ProcessingProfile) = when (format) {
    PhotoFormat.DNG -> false
    PhotoFormat.PNG -> true
    PhotoFormat.JPEG -> profile.process != null
}

/** A picture in memory, just as the camera made it. */
class CameraJpeg(val bytes: ByteArray, val rotation: Int)

/** Free memory that has to stay, or Android starts to close apps. */
private const val SPARE_BYTES = 400_000_000L

/** Only collects pictures from the camera, so that developing one doesn't hold up the next. */
private val receiver: Executor = Executors.newSingleThreadExecutor()

/**
 * Takes a photo, develops it if needed and stores it. The callbacks run on the main thread.
 *
 * @param onProblem something went wrong, but the photo is still being saved
 */
class PhotoCapture(
    private val context: Context,
    private val photos: PhotoStore,
    private val main: Executor,
    private val onProblem: (String, Throwable) -> Unit
) {
    /**
     * @param place where it is taken, if the photo should say so
     * @param onCaptured the camera is free for the next one
     * @param onDone always called once, after [onCaptured]
     */
    fun take(
        capture: ImageCapture, format: PhotoFormat, mirror: Boolean, profile: ProcessingProfile, takenAt: Long,
        place: Place?, onCaptured: () -> Unit, onDone: (Result<SavedPhoto>) -> Unit
    ) {
        fun finish(result: Result<SavedPhoto>) {
            onCaptured()
            onDone(result)
        }
        try {
            if (needsDeveloping(format, profile)) {
                captureAndDevelop(capture, format, mirror, profile.process, takenAt, place, onCaptured, onDone)
            } else {
                captureToFile(capture, format, mirror, takenAt, place, ::finish)
            }
        } catch (e: Exception) {
            finish(Result.failure(e))
        }
    }

    /** CameraX writes the camera's own file. Mirroring only sets an EXIF flag, so nothing is lost. */
    private fun captureToFile(
        capture: ImageCapture, format: PhotoFormat, mirror: Boolean, takenAt: Long, place: Place?,
        finish: (Result<SavedPhoto>) -> Unit
    ) {
        val output = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            photos.newPhotoValues(format, takenAt)
        ).setMetadata(ImageCapture.Metadata().apply {
            isReversedHorizontal = mirror
            location = place?.toLocation()
        }).build()

        capture.takePicture(output, main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val uri = result.savedUri
                finish(
                    if (uri == null) Result.failure(IllegalStateException("No file was saved"))
                    else Result.success(SavedPhoto(uri, format.mimeType))
                )
            }

            override fun onError(e: ImageCaptureException) = finish(Result.failure(e))
        })
    }

    /** For PNG and profiles: works on the decoded pixels, off the main thread. */
    private fun captureAndDevelop(
        capture: ImageCapture, format: PhotoFormat, mirror: Boolean, process: ((Bitmap) -> Bitmap)?, takenAt: Long,
        place: Place?, onCaptured: () -> Unit, onDone: (Result<SavedPhoto>) -> Unit
    ) = capture.takePicture(receiver, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val jpeg = runCatching { image.toJpeg() }
            main.execute(onCaptured)
            photoThread.execute {
                val result = jpeg.mapCatching {
                    develop(it, format, mirror, process, takenAt, place) { decodeUpright(it.bytes, it.rotation, mirror) }
                }
                main.execute { onDone(result) }
            }
        }

        override fun onError(e: ImageCaptureException) = main.execute {
            onCaptured()
            onDone(Result.failure(e))
        }
    })

    /** Makes one photo of several from [takeJpeg] and stores it, like [take] does. */
    fun mergeAndDevelop(
        jpegs: List<CameraJpeg>, kind: MergeKind, format: PhotoFormat, mirror: Boolean, profile: ProcessingProfile,
        takenAt: Long, place: Place?, onDone: (Result<SavedPhoto>) -> Unit
    ) = photoThread.execute {
        val result = runCatching {
            val first = jpegs.first()
            develop(first, format, mirror, profile.process, takenAt, place) {
                upright(mergeJpegs(jpegs, kind), first.rotation, mirror)
            }
        }
        main.execute { onDone(result) }
    }

    private fun mergeJpegs(jpegs: List<CameraJpeg>, kind: MergeKind): Bitmap {
        val start = SystemClock.elapsedRealtime()
        val first = decode(jpegs[0])
        val memory = ActivityManager.MemoryInfo()
            .also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
        // The merged one needs room too. Without the darker or the brighter one, HDR makes no sense.
        val room = ((memory.availMem - SPARE_BYTES) / first.byteCount - 1).toInt()
        val others = if (kind == MergeKind.AVERAGE) jpegs.drop(1).take(maxOf(room, 1)) else jpegs.drop(1)
        val photos = mutableListOf(first)
        try {
            others.forEach { photos += decode(it) }
            val decoded = SystemClock.elapsedRealtime()
            val merged = Bitmap.createBitmap(first.width, first.height, Bitmap.Config.ARGB_8888, false)
            val report = merge(photos.map(::BitmapPicture), kind, BitmapPicture(merged))
            AppLog.write(
                LogLevel.INFO, "Merge", "$kind of ${photos.size} in ${SystemClock.elapsedRealtime() - decoded} ms, " +
                    "decoded in ${decoded - start} ms, ${memory.availMem / 1_000_000} MB free: $report"
            )
            return merged
        } finally {
            photos.forEach(Bitmap::recycle)
        }
    }

    private fun decode(jpeg: CameraJpeg) = BitmapFactory.decodeByteArray(jpeg.bytes, 0, jpeg.bytes.size)
        ?: throw IOException("Couldn't decode the photo")

    /** @param decode has to give an upright picture. If anything goes wrong, [original] is saved instead. */
    private fun develop(
        original: CameraJpeg, format: PhotoFormat, mirror: Boolean, process: ((Bitmap) -> Bitmap)?, takenAt: Long,
        place: Place?, decode: () -> Bitmap
    ): SavedPhoto {
        val notMade = "Couldn't make the $format, saved the original"
        var problem = notMade
        return try {
            val upright = decode()
            val developed = if (process == null) upright else {
                problem = "Couldn't apply the profile, saved the original"
                process(upright).also { upright.recycle() }
            }
            problem = notMade
            // The photo matters more than its metadata.
            val exif = runCatching { developedExif(original.bytes, developed.width, developed.height, place) }
                .onFailure { AppLog.write(LogLevel.WARN, "Metadata", "Couldn't read the camera's EXIF data: $it") }
                .getOrNull()
            SavedPhoto(photos.saveBitmap(developed, format, takenAt, exif), format.mimeType)
        } catch (e: Throwable) { // includes running out of memory: keep the shot anyway
            val uri = photos.saveJpegBytes(original.bytes, takenAt, original.rotation, mirror, place)
            main.execute { onProblem(problem, e) }
            SavedPhoto(uri, PhotoFormat.JPEG.mimeType)
        }
    }
}

/** Takes a photo without storing it. */
suspend fun ImageCapture.takeJpeg(): CameraJpeg = suspendCancellableCoroutine { waiting ->
    takePicture(receiver, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            runCatching { image.toJpeg() }.fold(waiting::resume, waiting::resumeWithException)
        }

        override fun onError(e: ImageCaptureException) = waiting.resumeWithException(e)
    })
}

/** Closes it, so that the camera can use its memory again. */
private fun ImageProxy.toJpeg() = use {
    val buffer = it.planes[0].buffer
    CameraJpeg(ByteArray(buffer.remaining()).also(buffer::get), it.imageInfo.rotationDegrees)
}

private fun Place.toLocation() = Location("").also {
    it.latitude = latitude
    it.longitude = longitude
    if (altitude != null) it.altitude = altitude
}
