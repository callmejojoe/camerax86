package com.example.camerax86

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import android.widget.Toast
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner

/** Owns the CameraX controller: preview and photo saving, both in 4:3. */
class PhotoCamera(private val context: Context) {
    private val controller = LifecycleCameraController(context).apply {
        val fourByThree = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
        previewResolutionSelector = fourByThree
        imageCaptureResolutionSelector = fourByThree
    }

    fun bind(owner: LifecycleOwner) = controller.bindToLifecycle(owner)

    /** CameraX crops saved photos to what this view shows, so its shape sets the framing. */
    fun attachTo(view: PreviewView) {
        view.scaleType = PreviewView.ScaleType.FILL_CENTER
        view.controller = controller
    }

    fun takePhoto() {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "cam_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/camerax86")
        }
        val output = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()

        controller.takePicture(output, ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) = toast("Saved")
                override fun onError(e: ImageCaptureException) = toast("Failed: ${e.message}")
            })
    }

    private fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}
