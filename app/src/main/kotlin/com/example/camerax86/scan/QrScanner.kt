package com.example.camerax86.scan

import android.os.SystemClock
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.abs

/** Large enough for a code across the room, small enough to look through quickly. */
private val WANTED = Size(1280, 960)
/** Looking at every frame would only make the phone warm. */
private const val PAUSE_MS = 250L
/** Codes are missed now and then, so it shouldn't disappear right away. */
private const val STAYS_MS = 2000L

private val scanThread: Executor = Executors.newSingleThreadExecutor()

/** Looks for QR codes in the viewfinder, on the phone itself. Main thread only, except where noted. */
class QrScanner(private val main: Executor) {
    /** The one in the picture, or just gone from it. */
    var found by mutableStateOf<QrCode?>(null)
        private set
    private var foundAt = 0L
    /** Results on their way from an earlier one no longer count. */
    private var id = 0

    // Only used on scanThread.
    private val reader = QRCodeReader()
    private var pixels = ByteArray(0)
    private var lastLook = 0L

    /** To be bound with the viewfinder. */
    fun useCase(): ImageAnalysis {
        clear()
        val current = id
        val resolution = ResolutionSelector.Builder().setResolutionFilter { sizes, _ ->
            sizes.sortedBy { abs(it.width * it.height - WANTED.width * WANTED.height) }
        }.build()
        return ImageAnalysis.Builder().setResolutionSelector(resolution).build().apply {
            setAnalyzer(scanThread) { image ->
                val now = SystemClock.elapsedRealtime()
                image.use {
                    if (now - lastLook < PAUSE_MS) return@setAnalyzer
                    lastLook = now
                    val text = read(image)
                    main.execute { if (current == id) onLooked(text) }
                }
            }
        }
    }

    fun clear() {
        id++
        found = null
    }

    private fun onLooked(text: String?) {
        val now = SystemClock.elapsedRealtime()
        if (text != null) {
            foundAt = now
            if (text != found?.text) found = readCode(text)
        } else if (now - foundAt > STAYS_MS) {
            found = null
        }
    }

    /** On scanThread. Codes can be read at any angle, so the picture doesn't have to be upright. */
    private fun read(image: ImageProxy): String? {
        val plane = image.planes[0] // only the brightness
        val buffer = plane.buffer
        if (pixels.size < buffer.remaining()) pixels = ByteArray(buffer.remaining())
        buffer.get(pixels, 0, buffer.remaining())
        // The last row can be shorter than the others.
        val source = PlanarYUVLuminanceSource(
            pixels, plane.rowStride, image.height, 0, 0, image.width, image.height, false
        )
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true))
                .text?.takeIf { it.isNotBlank() }
        } catch (_: ReaderException) {
            null
        }
    }
}
