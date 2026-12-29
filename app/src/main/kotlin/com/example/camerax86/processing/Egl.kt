package com.example.camerax86.processing

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.util.Size
import android.view.Surface
import java.io.IOException

/** Not in the SDK's own constants. Asks for surfaces that a video encoder can read. */
private const val EGL_RECORDABLE_ANDROID = 0x3142

/**
 * An OpenGL ES 3 context. Belongs to the thread that creates it, so use and release it there.
 *
 * @param recordable whether some of the windows belong to a video encoder
 */
class Egl(recordable: Boolean = false) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    private val context: android.opengl.EGLContext
    /** Something to be current on while there is no window. */
    private val nowhere: EGLSurface

    init {
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw eglError("eglInitialize")
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT
        ) + (if (recordable) intArrayOf(EGL_RECORDABLE_ANDROID, 1) else intArrayOf()) + EGL14.EGL_NONE
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)) throw eglError("eglChooseConfig")
        config = configs[0] ?: throw IOException("No usable EGL config")
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
        )
        if (context == EGL14.EGL_NO_CONTEXT) throw eglError("eglCreateContext")
        nowhere = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        if (nowhere == EGL14.EGL_NO_SURFACE) throw eglError("eglCreatePbufferSurface")
        makeCurrent(nowhere)
    }

    fun createWindow(surface: Surface): EGLSurface {
        val window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (window == EGL14.EGL_NO_SURFACE) throw eglError("eglCreateWindowSurface")
        return window
    }

    fun makeCurrent(surface: EGLSurface) {
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw eglError("eglMakeCurrent")
    }

    /**
     * Shows what was drawn, without waiting for the screen. Waiting could block for good when the
     * viewfinder has just been taken away and nobody collects its frames any more.
     */
    fun show(window: EGLSurface) {
        EGL14.eglSwapInterval(display, 0)
        if (!EGL14.eglSwapBuffers(display, window)) throw eglError("eglSwapBuffers")
    }

    /** Hands what was drawn to a video encoder. Waits if it is behind, so that no frame gets replaced. */
    fun record(window: EGLSurface, timeNanos: Long) {
        EGL14.eglSwapInterval(display, 1)
        EGLExt.eglPresentationTimeANDROID(display, window, timeNanos)
        if (!EGL14.eglSwapBuffers(display, window)) throw eglError("eglSwapBuffers for the recorder")
    }

    /** Follows the view the window belongs to. */
    fun sizeOf(window: EGLSurface): Size {
        val size = IntArray(2)
        EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, size, 0)
        EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, size, 1)
        return Size(size[0], size[1])
    }

    fun destroyWindow(window: EGLSurface) {
        EGL14.eglMakeCurrent(display, nowhere, nowhere, context)
        EGL14.eglDestroySurface(display, window)
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, nowhere)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }

    private fun eglError(step: String) = IOException("$step failed, EGL error 0x%x".format(EGL14.eglGetError()))
}
