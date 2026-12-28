package com.example.camerax86.processing

import android.opengl.GLES20
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Small helpers around OpenGL. All of them need a current context, and stay with it.

/** Leaves positions as they are. */
val UNCHANGED = floatArrayOf(
    1f, 0f, 0f, 0f,
    0f, 1f, 0f, 0f,
    0f, 0f, 1f, 0f,
    0f, 0f, 0f, 1f
)

/** Turns the picture upside down. OpenGL counts rows from the bottom, pictures in memory from the top. */
val FLIPPED = floatArrayOf(
    1f, 0f, 0f, 0f,
    0f, -1f, 0f, 0f,
    0f, 0f, 1f, 0f,
    0f, 1f, 0f, 1f
)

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

/** Draws one rectangle over the whole output. The vertex shader gets its corners as "position". */
class GlProgram(vertexShader: String, fragmentShader: String) {
    private val program = GLES20.glCreateProgram()
    /** Kept here because OpenGL only holds its address. */
    private val corners = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
    }
    private val position: Int
    private val places = mutableMapOf<String, Int>()

    init {
        attach(GLES20.GL_VERTEX_SHADER, vertexShader)
        attach(GLES20.GL_FRAGMENT_SHADER, fragmentShader)
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IOException("Shaders don't link: ${GLES20.glGetProgramInfoLog(program)}")
        position = GLES20.glGetAttribLocation(program, "position")
        checkGl("shader setup")
    }

    private fun attach(type: Int, source: String) {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source.trim())
        GLES20.glCompileShader(shader)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw IOException("Shader refused: ${GLES20.glGetShaderInfoLog(shader)}")
        GLES20.glAttachShader(program, shader)
        GLES20.glDeleteShader(shader) // goes away together with the program
    }

    /** Call before setting anything. */
    fun use() = GLES20.glUseProgram(program)

    /** Two to four numbers, or a matrix of sixteen. */
    fun set(name: String, vararg values: Float) {
        val place = placeOf(name)
        when (values.size) {
            2 -> GLES20.glUniform2fv(place, 1, values, 0)
            3 -> GLES20.glUniform3fv(place, 1, values, 0)
            4 -> GLES20.glUniform4fv(place, 1, values, 0)
            16 -> GLES20.glUniformMatrix4fv(place, 1, false, values, 0)
            else -> throw IllegalArgumentException("$name has ${values.size} values")
        }
    }

    fun setTextureUnit(name: String, unit: Int) = GLES20.glUniform1i(placeOf(name), unit)

    private fun placeOf(name: String) = places.getOrPut(name) { GLES20.glGetUniformLocation(program, name) }

    /** @param framebuffer 0 for the current window */
    fun drawInto(framebuffer: Int, width: Int, height: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, corners)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
}

/** A texture to draw into. */
class GlCanvas(width: Int, height: Int) {
    val texture = createTexture(GLES20.GL_TEXTURE_2D)
    val framebuffer: Int

    init {
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        val names = IntArray(1)
        GLES20.glGenFramebuffers(1, names, 0)
        framebuffer = names[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            throw IOException("Can't draw offscreen, status 0x%x".format(status))
        }
        checkGl("offscreen setup")
    }

    fun release() {
        GLES20.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
        GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
    }
}
