package com.example.camerax86.processing

import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.util.concurrent.Executor

/**
 * Puts a [Look] on the viewfinder. The same effect can be bound again and again, and [look] can
 * change at any time: the next camera frame has it.
 *
 * @param onError called once, on the OpenGL thread. The viewfinder stays frozen until the camera is
 * bound without this effect.
 */
class PreviewEffect private constructor(
    private val processor: LookProcessor, onError: (Throwable) -> Unit
) : CameraEffect(PREVIEW, processor.executor, processor, { onError(it) }) {
    constructor(onError: (Throwable) -> Unit) : this(LookProcessor(onError), onError)

    var look by processor::look
    /** The long side of the photo in pixels. Sharpening is measured in those. */
    var photoLength by processor::photoLength

    /** Builds what the current [look] needs, so that the first frame doesn't have to wait for it. */
    fun prepare() = processor.prepare()

    /** Call when it won't be bound any more. It cleans up once the camera has let go of it. */
    fun release() = processor.release()
}

private class LookProcessor(private val onError: (Throwable) -> Unit) : SurfaceProcessor {
    private val thread = HandlerThread("PreviewEffect", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    val executor = Executor { handler.post(it) }

    @Volatile var look = Look()
    @Volatile var photoLength = 4000

    // Everything below belongs to the OpenGL thread.

    private class Output(val target: SurfaceOutput, val window: EGLSurface)

    private var egl: Egl? = null
    private var shader: LookShader? = null
    /** Rebinding overlaps: the new surfaces can come before the old ones are closed. The newest counts. */
    private var output: Output? = null
    private var input: SurfaceTexture? = null
    private var openInputs = 0
    private var openOutputs = 0
    private var broken = false
    private var released = false
    private val cameraMatrix = FloatArray(16)
    private val matrix = FloatArray(16)

    fun prepare() = executor.execute {
        if (broken || released) return@execute
        try {
            openGl()
            openShader().prepare(look)
        } catch (e: Exception) {
            fail(e)
        }
    }

    /** The camera wants somewhere to draw. */
    override fun onInputSurface(request: SurfaceRequest) {
        if (broken || released) {
            request.willNotProvideSurface()
            return
        }
        try {
            openGl()
            openShader()
            val name = createTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            val texture = SurfaceTexture(name)
            texture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            texture.setOnFrameAvailableListener({ onFrame(it, name) }, handler)
            val surface = Surface(texture)
            input = texture
            openInputs++
            request.provideSurface(surface, executor) {
                if (input === texture) input = null
                texture.setOnFrameAvailableListener(null)
                surface.release()
                texture.release()
                GLES20.glDeleteTextures(1, intArrayOf(name), 0)
                openInputs--
                tearDownIfDone()
            }
        } catch (e: Exception) {
            fail(e)
            request.willNotProvideSurface()
        }
    }

    /** The viewfinder offers somewhere to draw. */
    override fun onOutputSurface(target: SurfaceOutput) {
        if (broken || released) return target.close()
        var mine: Output? = null
        val surface = target.getSurface(executor) {
            mine?.let {
                if (output === it) output = null
                egl?.destroyWindow(it.window)
                mine = null
                openOutputs--
            }
            target.close()
            tearDownIfDone()
        }
        try {
            mine = Output(target, openGl().createWindow(surface))
            openOutputs++
            output = mine
        } catch (e: Exception) {
            target.close()
            fail(e)
        }
    }

    private fun onFrame(texture: SurfaceTexture, name: Int) {
        if (broken || texture.isReleased) return // was already on its way when the camera let go
        try {
            val before = texture.timestamp
            texture.updateTexImage() // also without an output, or the camera would run out of buffers
            // If drawing fell behind, this one already showed the newest frame.
            if (texture.timestamp == before || texture !== input) return
            val output = output ?: return
            texture.getTransformMatrix(cameraMatrix)
            output.target.updateTransformMatrix(matrix, cameraMatrix) // turns, crops and mirrors
            egl?.makeCurrent(output.window)
            val look = look // it can change while this draws
            val width = output.target.size.width
            val height = output.target.size.height
            shader?.apply {
                if (needsSurroundings(look)) readSurroundings(name, matrix, width, height, look.lite)
                draw(name, matrix, look, width, height, scale = maxOf(width, height).toFloat() / photoLength)
            }
            egl?.show(output.window)
        } catch (e: Exception) {
            fail(e)
        }
    }

    private fun openGl() = egl ?: Egl().also { egl = it }

    private fun openShader() = shader ?: LookShader(GLES11Ext.GL_TEXTURE_EXTERNAL_OES).also { shader = it }

    private fun fail(error: Throwable) {
        if (broken) return
        broken = true
        if (!released) onError(error)
    }

    fun release() = executor.execute {
        released = true
        tearDownIfDone()
    }

    private fun tearDownIfDone() {
        if (!released || openInputs > 0 || openOutputs > 0) return
        egl?.release()
        egl = null
        shader = null
        thread.quitSafely()
    }
}
