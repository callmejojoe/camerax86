package com.example.camerax86.video

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Not in the SDK's own constants. Asks for a surface that a video encoder can read. */
private const val EGL_RECORDABLE_ANDROID = 0x3142

private const val VERTEX_SHADER = """
attribute vec2 position;
varying vec2 texel;
void main() {
    gl_Position = vec4(position, 0.0, 1.0);
    texel = vec2(position.x + 1.0, 1.0 - position.y) / 2.0;
}"""

private const val FRAGMENT_SHADER = """
#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES frame;
varying vec2 texel;
void main() { gl_FragColor = texture2D(frame, texel); }"""

/**
 * Takes camera frames as an OpenGL texture and draws them on the recorder's surface, for sizes the
 * camera can't put there itself. Scales if the two sizes differ.
 *
 * Every camera frame is drawn once, with the camera's own time. None are repeated or made up, so
 * the file never claims more frames than the camera delivered.
 *
 * The constructor and the functions block for a moment, so call them off the main thread.
 *
 * @param output the recorder's surface, after prepare()
 * @param onError called once, on the OpenGL thread
 */
class GpuPath(private val inputSize: Size, private val outputSize: Size, output: Surface, onError: () -> Unit) {
    private val thread = HandlerThread("GpuPath", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    /** What broke, if something did. */
    @Volatile var error: Throwable? = null
        private set
    /** Frames handed to the recorder. */
    @Volatile var frames = 0
        private set

    // Everything below belongs to the OpenGL thread.

    private var display = EGL14.EGL_NO_DISPLAY
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var texture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    /** Kept here because OpenGL only holds its address. */
    private var corners: FloatBuffer? = null
    private var feeding = false
    private var lastTime = Long.MIN_VALUE
    /** From the camera's clock to the one the recorder uses for sound. */
    private var clockOffset: Long? = null

    /** Where the camera draws. */
    val input: Surface

    init {
        try {
            input = onThread { setUp(output, onError) }
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    private fun setUp(output: Surface, onError: () -> Unit): Surface {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw eglError("eglInitialize")
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            throw eglError("eglChooseConfig")
        }
        eglContext = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) throw eglError("eglCreateContext")
        window = EGL14.eglCreateWindowSurface(display, configs[0], output, intArrayOf(EGL14.EGL_NONE), 0)
        if (window == EGL14.EGL_NO_SURFACE) throw eglError("eglCreateWindowSurface")
        if (!EGL14.eglMakeCurrent(display, window, window, eglContext)) throw eglError("eglMakeCurrent")

        prepareDrawing()
        val names = IntArray(1)
        GLES20.glGenTextures(1, names, 0)
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, names[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        checkGl("texture")

        val camera = SurfaceTexture(names[0]).also { texture = it }
        camera.setDefaultBufferSize(inputSize.width, inputSize.height)
        camera.setOnFrameAvailableListener({
            if (error == null) try {
                draw(it)
            } catch (e: Exception) {
                error = e
                onError()
            }
        }, handler)
        return Surface(camera).also { inputSurface = it }
    }

    /**
     * One rectangle over the whole picture. It copies the frame as it lies in memory and leaves out
     * the texture's own matrix, because that turns the frame upright for a screen. The recorder
     * marks the rotation in the file instead, exactly as when the camera draws there directly.
     */
    private fun prepareDrawing() {
        val program = GLES20.glCreateProgram()
        for ((type, source) in listOf(
            GLES20.GL_VERTEX_SHADER to VERTEX_SHADER, GLES20.GL_FRAGMENT_SHADER to FRAGMENT_SHADER
        )) {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source.trim())
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IOException("Shader refused: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glAttachShader(program, shader)
        }
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IOException("Shaders don't link: ${GLES20.glGetProgramInfoLog(program)}")
        GLES20.glUseProgram(program)

        val points = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val buffer = ByteBuffer.allocateDirect(points.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(points).position(0)
        corners = buffer
        val position = GLES20.glGetAttribLocation(program, "position")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, buffer)
        GLES20.glViewport(0, 0, outputSize.width, outputSize.height)
        checkGl("setup")
    }

    private fun draw(camera: SurfaceTexture) {
        camera.updateTexImage() // also when not feeding, or the camera would run out of buffers
        val time = camera.timestamp
        if (!feeding || time <= lastTime) return
        lastTime = time
        val offset = clockOffset ?: offsetToRecorderClock(time).also { clockOffset = it }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        checkGl("draw")
        EGLExt.eglPresentationTimeANDROID(display, window, time - offset)
        if (!EGL14.eglSwapBuffers(display, window)) throw eglError("eglSwapBuffers")
        frames++
    }

    /** Some cameras count the time the phone was asleep, which the recorder doesn't. */
    private fun offsetToRecorderClock(time: Long): Long {
        val sinceBoot = SystemClock.elapsedRealtimeNanos()
        val awake = System.nanoTime()
        return if (abs(time - sinceBoot) < abs(time - awake)) sinceBoot - awake else 0
    }

    /** Call after the recorder has started. Before that nobody would take the frames. */
    fun start() = onThread { feeding = true }

    /** Call before the recorder stops. */
    fun stop() = onThread { feeding = false }

    /** Call after the recorder has stopped. */
    fun release() {
        runCatching {
            onThread {
                texture?.setOnFrameAvailableListener(null)
                inputSurface?.release()
                texture?.release()
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(
                        display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                    )
                    if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
                    if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                    EGL14.eglReleaseThread()
                }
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
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        }
    }

    private fun eglError(step: String) = IOException("$step failed, EGL error 0x%x".format(EGL14.eglGetError()))

    private fun checkGl(step: String) {
        val code = GLES20.glGetError()
        if (code != GLES20.GL_NO_ERROR) throw IOException("OpenGL error 0x%x in $step".format(code))
    }
}
