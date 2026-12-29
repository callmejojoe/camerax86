package com.example.camerax86.scan

import android.os.SystemClock
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.camerax86.logging.CameraLog
import com.example.camerax86.logging.LogLevel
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
class QrScanner(private val main: Executor, private val log: CameraLog) {
    /** The one in the picture, or just gone from it. */
    var found by mutableStateOf<QrCode?>(null)
        private set
    private var foundAt = 0L
    /** Results on their way from an earlier one no longer count. */
    private var id = 0

    // Only used on scanThread.
    private val reader = CodeReader()
    private var pixels = ByteArray(0)
    private var lastLook = 0L

    /**
     * To be bound with the viewfinder.
     *
     * @param ratio the shape of the sensor. In any other one, the sides of the viewfinder would be missing.
     */
    fun useCase(ratio: Float): ImageAnalysis {
        clear()
        val current = id
        var looks = 0
        val resolution = ResolutionSelector.Builder().setResolutionFilter { sizes, _ ->
            sizes.sortedWith(
                compareBy<Size> { abs(it.width.toFloat() / it.height / ratio - 1) > 0.02f }
                    .thenBy { abs(it.width * it.height - WANTED.width * WANTED.height) }
            )
        }.build()
        return ImageAnalysis.Builder().setResolutionSelector(resolution).build().apply {
            setAnalyzer(scanThread) { image ->
                val now = SystemClock.elapsedRealtime()
                image.use {
                    if (now - lastLook < PAUSE_MS) return@setAnalyzer
                    lastLook = now
                    val text = read(image)
                    looks++
                    // Once it runs at full speed. Shows that pictures arrive, and how long it takes.
                    val report = if (looks != 20) null else "Looking at ${image.width}x${image.height}, " +
                        "${SystemClock.elapsedRealtime() - now} ms each time"
                    main.execute {
                        if (report != null) log(LogLevel.INFO, "QR", report)
                        if (current == id) onLooked(text)
                    }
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
            if (text == found?.text) return
            val code = readCode(text)
            found = code
            // Not what it says, because logs get shared.
            val kind = if (code.link != null) "a link" else if (code.password != null) "a Wi-Fi network" else "text"
            log(LogLevel.INFO, "QR", "Found $kind with ${text.length} characters")
        } else if (now - foundAt > STAYS_MS) {
            found = null
        }
    }

    /** On scanThread. The picture is still turned, but that makes no difference. */
    private fun read(image: ImageProxy): String? {
        val plane = image.planes[0] // only the brightness
        val buffer = plane.buffer
        if (pixels.size < buffer.remaining()) pixels = ByteArray(buffer.remaining())
        buffer.get(pixels, 0, buffer.remaining())
        return reader.read(pixels, plane.rowStride, image.width, image.height)
    }
}
