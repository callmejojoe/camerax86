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

/** A DNG is always the sensor's own data, whatever the profile. The others are only decoded if they have to be. */
fun needsDeveloping(format: PhotoFormat, profile: ProcessingProfile) = when (format) {
    PhotoFormat.DNG -> false
    PhotoFormat.PNG -> true
    PhotoFormat.JPEG -> profile.process != null
}

/**
 * Takes a photo, develops it if needed and stores it. The callbacks run on the main thread, and
 * every [take] ends in either [onSaved] or [onFailed].
 *
 * @param onProblem something went wrong, but the photo is still being saved
 */
class PhotoCapture(
    private val context: Context,
    private val photos: PhotoStore,
    private val main: Executor,
    private val onSaved: (SavedPhoto) -> Unit,
    private val onFailed: (Throwable) -> Unit,
    private val onProblem: (String, Throwable) -> Unit
) {
    fun take(capture: ImageCapture, format: PhotoFormat, mirror: Boolean, profile: ProcessingProfile) {
        try {
            if (needsDeveloping(format, profile)) {
                captureAndDevelop(capture, format, mirror, profile.process)
            } else {
                captureToFile(capture, format, mirror)
            }
        } catch (e: Exception) {
            onFailed(e)
        }
    }

    /** CameraX writes the camera's own file. Mirroring only sets an EXIF flag, so nothing is lost. */
    private fun captureToFile(capture: ImageCapture, format: PhotoFormat, mirror: Boolean) {
        val output = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            photos.newPhotoValues(format)
        ).setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = mirror }).build()

        capture.takePicture(output, main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val uri = result.savedUri
                if (uri == null) onFailed(IllegalStateException("No file was saved"))
                else onSaved(SavedPhoto(uri, format.mimeType))
            }

            override fun onError(e: ImageCaptureException) = onFailed(e)
        })
    }

    /** For PNG and profiles: works on the decoded pixels, off the main thread. */
    private fun captureAndDevelop(
        capture: ImageCapture,
        format: PhotoFormat,
        mirror: Boolean,
        process: ((Bitmap) -> Bitmap)?
    ) = capture.takePicture(photoThread, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val rotation = image.imageInfo.rotationDegrees
            val result = runCatching {
                val jpeg = image.use {
                    val buffer = it.planes[0].buffer
                    ByteArray(buffer.remaining()).also(buffer::get)
                }
                val notMade = "Couldn't make the $format, saved the original"
                var problem = notMade
                try {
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
                    SavedPhoto(photos.saveBitmap(developed, format, exif), format.mimeType)
                } catch (e: Throwable) { // includes running out of memory: keep the shot anyway
                    val uri = photos.saveJpegBytes(jpeg, rotation, mirror)
                    main.execute { onProblem(problem, e) }
                    SavedPhoto(uri, PhotoFormat.JPEG.mimeType)
                }
            }
            main.execute { result.fold(onSaved, onFailed) }
        }

        override fun onError(e: ImageCaptureException) = main.execute { onFailed(e) }
    })
}
