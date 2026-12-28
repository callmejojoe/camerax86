package com.example.camerax86.processing

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val VERTEX_SHADER = """
attribute vec2 position;
uniform mat4 transform;
varying vec2 texel;
void main() {
    gl_Position = vec4(position, 0.0, 1.0);
    texel = (transform * vec4((position + 1.0) / 2.0, 0.0, 1.0)).xy;
}"""

/** The look itself, on its own so that everything that draws a picture can share it. */
private const val LOOK = """
uniform float saturation;
uniform float contrast;
uniform float warmth;
vec3 applyLook(vec3 color) {
    float grey = dot(color, vec3(0.213, 0.715, 0.072));
    color = mix(vec3(grey), color, saturation);
    color *= contrast * vec3(1.0 + warmth, 1.0, 1.0 - warmth);
    return clamp(color + (1.0 - contrast) * 128.0 / 255.0, 0.0, 1.0);
}"""

private const val CAMERA_PICTURE = """
#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES picture;"""

private const val PLAIN_PICTURE = """
precision highp float;
uniform sampler2D picture;"""

private const val FRAGMENT_SHADER = """
varying vec2 texel;
$LOOK
void main() { gl_FragColor = vec4(applyLook(texture2D(picture, texel).rgb), 1.0); }"""

/**
 * Draws a texture with a [Look], for the viewfinder and for photos. Needs a current OpenGL context,
 * and stays with it.
 *
 * @param target GL_TEXTURE_EXTERNAL_OES for frames straight from the camera, or GL_TEXTURE_2D
 */
class LookShader(private val target: Int) {
    private val program = GLES20.glCreateProgram()
    /** Kept here because OpenGL only holds its address. */
    private val corners = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
    }
    private val transform: Int
    private val saturation: Int
    private val contrast: Int
    private val warmth: Int

    init {
        attach(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val picture = if (target == GLES11Ext.GL_TEXTURE_EXTERNAL_OES) CAMERA_PICTURE else PLAIN_PICTURE
        attach(GLES20.GL_FRAGMENT_SHADER, picture + FRAGMENT_SHADER)
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IOException("Shaders don't link: ${GLES20.glGetProgramInfoLog(program)}")
        GLES20.glUseProgram(program)
        GLES20.glDisable(GLES20.GL_DITHER) // on by default, and could change neutral pixels
        transform = GLES20.glGetUniformLocation(program, "transform")
        saturation = GLES20.glGetUniformLocation(program, "saturation")
        contrast = GLES20.glGetUniformLocation(program, "contrast")
        warmth = GLES20.glGetUniformLocation(program, "warmth")
        val position = GLES20.glGetAttribLocation(program, "position")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, corners)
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

    /** @param matrix from the corners of the output to those of the texture */
    fun draw(texture: Int, matrix: FloatArray, look: Look, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0)
        GLES20.glUniform1f(saturation, look.saturation)
        GLES20.glUniform1f(contrast, look.contrast)
        GLES20.glUniform1f(warmth, look.warmth)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        checkGl("draw")
    }
}
