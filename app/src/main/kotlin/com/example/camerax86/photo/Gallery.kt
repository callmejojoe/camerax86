package com.example.camerax86.photo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.camerax86.logging.CameraLog
import com.example.camerax86.logging.LogLevel
import java.util.concurrent.Executor

/** The last photo or video taken, for the thumbnail beside the shutter. */
class Gallery(
    private val context: Context,
    private val photos: PhotoStore,
    private val main: Executor,
    private val show: (String) -> Unit,
    private val fail: (String, Throwable) -> Unit,
    private val log: CameraLog
) {
    private var lastPhoto: SavedPhoto? = null
    var thumbnail by mutableStateOf<Bitmap?>(null)
        private set

    /** Videos count too: the thumbnail shows whatever was taken last. */
    fun refresh() = photoThread.execute {
        val photo = runCatching { photos.latest() }
            .onFailure { log(LogLevel.WARN, "Gallery", "Couldn't look up the last photo: $it") }
            .getOrNull()
        val image = photo?.let {
            runCatching { photos.thumbnail(it.uri) }
                .onFailure { e -> log(LogLevel.WARN, "Gallery", "No thumbnail: $e") }
                .getOrNull()
        }
        main.execute {
            lastPhoto = photo
            thumbnail = image
        }
    }

    fun openLast() {
        val photo = lastPhoto ?: return show("Nothing taken yet")
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(photo.uri, photo.mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            fail("No app can open this", e)
        }
    }
}
