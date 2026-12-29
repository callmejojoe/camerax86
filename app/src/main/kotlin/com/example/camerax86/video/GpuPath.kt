package com.example.camerax86.video

import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import com.example.camerax86.processing.Egl
import com.example.camerax86.processing.Look
import com.example.camerax86.processing.LookShader
import com.example.camerax86.processing.UNCHANGED
import com.example.camerax86.processing.createTexture
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Every frame in video mode goes through here: the camera draws on an OpenGL texture, which is then
 * drawn on the recorder's surface and in the viewfinder, both with the same [look]. Scales if the
 * sizes differ, and crops if the shapes do.
 *
 * The three ends are independent. A recorder can come and go while the camera keeps running, and the
 * camera can change while the recorder keeps running.
 *
 * Every camera frame is recorded once, with the camera's own time. None are repeated or made up, so
 * the file never claims more frames than the camera delivered.
 *
 * The constructor and the functions block for a moment, so call them off the main thread.
 *
 * @param look what to be ready for
 * @param onError called once, on the OpenGL thread. Nothing is drawn after that, so make a new one.
 */
class GpuPath(look: Look, private val onError: () -> Unit) {
    private val thread = HandlerThread("GpuPath", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val createdAt = SystemClock.elapsedRealtime()

    /** What broke, if something did. */
    @Volatile var error: Throwable? = null
        private set
    /** Of the current recording, until [disconnect]. */
    val count get() = recording?.times?.count ?: FrameCount()
    /** Everything that came from the current camera, recorded or not. */
    @Volatile var drawn = FrameCount()
        private set
    /** Can change at any time: the next frame has it. */
    @Volatile var look = look
    /** The long side of the video in pixels, while not recording. Sharpening is measured in those. */
    @Volatile var videoLength = 1920
    val ageMs get() = SystemClock.elapsedRealtime() - createdAt

    private class Recording(val window: EGLSurface, val size: Size, var matrix: FloatArray, val times: FrameTimes)

    /** Only changed on the OpenGL thread. */
    @Volatile private var recording: Recording? = null

    // Everything below belongs to the OpenGL thread.

    private var egl: Egl? = null
    private var shader: LookShader? = null
    private var name = 0
    private var camera: SurfaceTexture? = null
    private var input: Surface? = null
    private var inputSize = Size(1, 1)
    private var viewfinder: Pair<SurfaceTexture, EGLSurface>? = null
    private var feeding = false
    private var lastTime = 0L
    private val upright = FloatArray(16)

    init {
        try {
            onThread(::setUp)
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    private fun setUp() {
        egl = Egl(recordable = true)
        shader = LookShader(GLES11Ext.GL_TEXTURE_EXTERNAL_OES).also { it.prepare(look) }
        name = createTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        val texture = SurfaceTexture(name).also { camera = it }
        texture.setOnFrameAvailableListener({
            if (error == null) try {
                draw(it)
            } catch (e: Exception) {
                error = e
                onError()
            }
        }, handler)
        input = Surface(texture)
    }

    /**
     * Where the camera draws from now on, at this [size]. It's always the same surface, so another
     * camera can only have it once the last one is closed.
     *
     * @param recordingMatrix how the current recording has to turn this camera's frames, if there is one
     */
    fun inputFor(size: Size, recordingMatrix: FloatArray? = null): Surface = onThread {
        camera?.setDefaultBufferSize(size.width, size.height)
        inputSize = size
        drawn = FrameCount()
        recording?.let {
            it.times.cameraChanged()
            if (recordingMatrix != null) it.matrix = recordingMatrix
        }
        input ?: throw IllegalStateException("Released")
    }

    /** Draws in this viewfinder from now on. Don't release it before this path is released. */
    fun showOn(texture: SurfaceTexture) = onThread {
        val egl = egl
        if (egl != null && viewfinder?.first !== texture) {
            viewfinder?.let { (_, window) -> egl.destroyWindow(window) }
            viewfinder = null
            // The window keeps the texture's end open by itself, so the surface isn't needed for long.
            val surface = Surface(texture)
            try {
                viewfinder = texture to egl.createWindow(surface)
            } finally {
                surface.release()
            }
        }
    }

    private fun draw(camera: SurfaceTexture) {
        camera.updateTexImage() // also with nowhere to draw, or the camera would run out of buffers
        val time = camera.timestamp
        if (time == lastTime) return
        lastTime = time
        drawn = FrameCount(drawn.frames + 1, time = time)
        val look = look // the same for both, even if it changes while this draws
        // Once for both, in the camera's own orientation, since they are turned differently.
        shader?.apply {
            if (needsSurroundings(look)) {
                readSurroundings(name, UNCHANGED, inputSize.width, inputSize.height, look.lite)
            }
        }
        // The recorder first, since a late frame matters less in the viewfinder.
        recording?.takeIf { feeding }?.let { record(it, time, look) }
        viewfinder?.let { (_, window) -> show(camera, window, look) }
    }

    /**
     * Leaves out the texture's own matrix, because that turns the frame upright for a screen. The
     * recorder marks the rotation in the file instead.
     */
    private fun record(to: Recording, time: Long, look: Look) {
        val egl = egl ?: return
        val recorderTime = to.times.next(time) ?: return
        egl.makeCurrent(to.window)
        val matrix = cropped(to.matrix, inputSize.ratio, to.size.ratio)
        shader?.draw(name, matrix, look, to.size.width, to.size.height, scale = 1f, around = matrix)
        egl.record(to.window, recorderTime)
    }

    private fun show(camera: SurfaceTexture, window: EGLSurface, look: Look) {
        val egl = egl ?: return
        egl.makeCurrent(window)
        val size = egl.sizeOf(window)
        camera.getTransformMatrix(upright) // also mirrors the front camera
        val length = recording?.size?.let { maxOf(it.width, it.height) } ?: videoLength
        val scale = maxOf(size.width, size.height).toFloat() / length
        val matrix = cropped(upright, inputSize.ratio, size.ratio)
        shader?.draw(name, matrix, look, size.width, size.height, scale, around = matrix)
        egl.show(window)
    }

    private val Size.ratio get() = width.toFloat() / height

    /** Some cameras count the time the phone was asleep, which the recorder doesn't. */
    private fun offsetToRecorderClock(time: Long): Long {
        val sinceBoot = SystemClock.elapsedRealtimeNanos()
        val awake = System.nanoTime()
        return if (abs(time - sinceBoot) < abs(time - awake)) sinceBoot - awake else 0
    }

    // Recording, in the order of the calls

    /**
     * @param recorder its surface, after prepare()
     * @param matrix see [recordingMatrix]
     */
    fun connect(recorder: Surface, size: Size, matrix: FloatArray, fps: Int) = onThread {
        val egl = egl ?: throw IllegalStateException("Released")
        recording = Recording(
            egl.createWindow(recorder), size, matrix, FrameTimes(fps, ::offsetToRecorderClock)
        )
    }

    /** Call after the recorder has started. Before that nobody would take the frames. */
    fun start() = onThread { feeding = true }

    /** Call before the recorder stops. */
    fun stop() = onThread { feeding = false }

    /** Call after the recorder has stopped, or it could lose the last frames. */
    fun disconnect() = onThread {
        recording?.let { egl?.destroyWindow(it.window) }
        recording = null
    }

    /** Call once the camera is closed and the recorder has stopped. */
    fun release() {
        runCatching {
            onThread {
                feeding = false
                camera?.setOnFrameAvailableListener(null)
                recording?.let { egl?.destroyWindow(it.window) }
                recording = null
                viewfinder?.let { (_, window) -> egl?.destroyWindow(window) }
                viewfinder = null
                input?.release()
                input = null
                camera?.release()
                camera = null
                shader = null
                egl?.release() // takes the texture and the shader with it
                egl = null
            }
        }
        thread.quitSafely()
    }

    /** The limit is there so a stuck driver can't freeze the recording for good. */
    private fun <T> onThread(block: () -> T): T {
        val done = CompletableFuture<T>()
        handler.post {
            try {
                done.complete(block())
            } catch (e: Throwable) {
                done.completeExceptionally(e)
            }
        }
        try {
            return done.get(3, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
}
