package com.example.camerax86.photo

import android.content.Context
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import com.example.camerax86.processing.ProcessingProfile
import com.example.camerax86.settings.PhotoFormat
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** A DNG is always the sensor's own data, whatever the profile. The others are only decoded if they have to be. */
fun needsDeveloping(format: PhotoFormat, profile: ProcessingProfile) = when (format) {
    PhotoFormat.DNG -> false
    PhotoFormat.PNG -> true
    PhotoFormat.JPEG -> profile.process != null
}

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
     * @param onCaptured the camera is free for the next one
     * @param onDone always called once, after [onCaptured]
     */
    fun take(
        capture: ImageCapture, format: PhotoFormat, mirror: Boolean, profile: ProcessingProfile, takenAt: Long,
        onCaptured: () -> Unit, onDone: (Result<SavedPhoto>) -> Unit
    ) {
        fun finish(result: Result<SavedPhoto>) {
            onCaptured()
            onDone(result)
        }
        try {
            if (needsDeveloping(format, profile)) {
                captureAndDevelop(capture, format, mirror, profile.process, takenAt, onCaptured, onDone)
            } else {
                captureToFile(capture, format, mirror, takenAt, ::finish)
            }
        } catch (e: Exception) {
            finish(Result.failure(e))
        }
    }

    /** CameraX writes the camera's own file. Mirroring only sets an EXIF flag, so nothing is lost. */
    private fun captureToFile(
        capture: ImageCapture, format: PhotoFormat, mirror: Boolean, takenAt: Long, finish: (Result<SavedPhoto>) -> Unit
    ) {
        val output = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            photos.newPhotoValues(format, takenAt)
        ).setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = mirror }).build()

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
        onCaptured: () -> Unit, onDone: (Result<SavedPhoto>) -> Unit
    ) = capture.takePicture(receiver, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val rotation = image.imageInfo.rotationDegrees
            val jpeg = runCatching {
                image.use {
                    val buffer = it.planes[0].buffer
                    ByteArray(buffer.remaining()).also(buffer::get)
                }
            }
            main.execute(onCaptured)
            photoThread.execute {
                val result = jpeg.mapCatching { develop(it, format, rotation, mirror, process, takenAt) }
                main.execute { onDone(result) }
            }
        }

        override fun onError(e: ImageCaptureException) = main.execute {
            onCaptured()
            onDone(Result.failure(e))
        }
    })

    private fun develop(
        jpeg: ByteArray, format: PhotoFormat, rotation: Int, mirror: Boolean, process: ((Bitmap) -> Bitmap)?, takenAt: Long
    ): SavedPhoto {
        val notMade = "Couldn't make the $format, saved the original"
        var problem = notMade
        return try {
            val upright = decodeUpright(jpeg, rotation, mirror)
            val developed = if (process == null) upright else {
                problem = "Couldn't apply the profile, saved the original"
                process(upright).also { upright.recycle() }
            }
            problem = notMade
            // The photo matters more than its metadata.
            val exif = runCatching { developedExif(jpeg, developed.width, developed.height) }
                .onFailure { AppLog.write(LogLevel.WARN, "Metadata", "Couldn't read the camera's EXIF data: $it") }
                .getOrNull()
            SavedPhoto(photos.saveBitmap(developed, format, takenAt, exif), format.mimeType)
        } catch (e: Throwable) { // includes running out of memory: keep the shot anyway
            val uri = photos.saveJpegBytes(jpeg, takenAt, rotation, mirror)
            main.execute { onProblem(problem, e) }
            SavedPhoto(uri, PhotoFormat.JPEG.mimeType)
        }
    }
}
