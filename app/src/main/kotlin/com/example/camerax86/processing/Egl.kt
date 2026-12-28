package com.example.camerax86.processing

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.view.Surface
import java.io.IOException

/** An OpenGL ES 2 context. Belongs to the thread that creates it, so use and release it there. */
class Egl {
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
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)) throw eglError("eglChooseConfig")
        config = configs[0] ?: throw IOException("No usable EGL config")
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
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

fun checkGl(step: String) {
    val code = GLES20.glGetError()
    if (code != GLES20.GL_NO_ERROR) throw IOException("OpenGL error 0x%x in $step".format(code))
}

/** @param target the kind of texture, see [LookShader] */
fun createTexture(target: Int): Int {
    val names = IntArray(1)
    GLES20.glGenTextures(1, names, 0)
    GLES20.glBindTexture(target, names[0])
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    checkGl("texture")
    return names[0]
}
