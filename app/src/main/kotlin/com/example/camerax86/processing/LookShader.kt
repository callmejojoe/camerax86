package com.example.camerax86.processing

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Where a pixel lies in the drawn area, 0 to 1, and in the texture. */
private const val VERTEX_SHADER = """
attribute vec2 position;
uniform mat4 transform;
varying vec2 place;
varying vec2 texel;
void main() {
    gl_Position = vec4(position, 0.0, 1.0);
    place = (position + 1.0) / 2.0;
    texel = (transform * vec4(place, 0.0, 1.0)).xy;
}"""

private const val CAMERA_PICTURE = """
#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES picture;"""

private const val PLAIN_PICTURE = """
precision highp float;
uniform sampler2D picture;"""

private const val COMMON = """
varying vec2 place;
varying vec2 texel;
float luma(vec3 color) { return dot(color, vec3(0.213, 0.715, 0.072)); }"""

/** Tone and colour, pixel by pixel. Every step keeps the order of tones, so nothing turns negative. */
private const val LOOK = """
uniform vec3 gain;      // exposure and white balance
uniform vec4 tone;      // shadows, highlights, whites, blacks
uniform vec3 curve;     // contrast, S-curve, black lift
uniform vec2 vividness; // saturation, vibrance
uniform vec3 orange;    // hue, saturation, luminance
uniform vec3 green;
uniform vec3 blue;

float saturationOf(vec3 color) {
    float top = max(color.r, max(color.g, color.b));
    float bottom = min(color.r, min(color.g, color.b));
    return (top - bottom) / max(top, 0.0001);
}

// In degrees. Red is 0, green 120, blue 240.
float hueOf(vec3 color) {
    float top = max(color.r, max(color.g, color.b));
    float range = max(top - min(color.r, min(color.g, color.b)), 0.0001);
    if (top == color.r) return mod((color.g - color.b) / range, 6.0) * 60.0;
    if (top == color.g) return (color.b - color.r) / range * 60.0 + 120.0;
    return (color.r - color.g) / range * 60.0 + 240.0;
}

// 1 up to full degrees away from the centre, then down to 0.
float near(float hue, float centre, float full, float none) {
    return 1.0 - smoothstep(full, none, abs(mod(hue - centre + 540.0, 360.0) - 180.0));
}

vec3 applyHsl(vec3 color) {
    float hue = hueOf(color);
    vec3 change = orange * near(hue, 28.0, 10.0, 28.0)
        + green * near(hue, 110.0, 30.0, 60.0)
        + blue * near(hue, 220.0, 25.0, 55.0);
    change *= smoothstep(0.0, 0.4, saturationOf(color)); // greys have no hue to speak of
    vec3 axis = vec3(0.57735027);
    float turn = cos(change.x);
    color = color * turn + cross(axis, color) * sin(change.x) + axis * dot(axis, color) * (1.0 - turn);
    return mix(vec3(luma(color)), color, 1.0 + change.y) * (1.0 + change.z);
}

vec3 applyLook(vec3 color) {
    color = clamp(color * gain, 0.0, 1.0);

    // Shadows and highlights follow the brightness, which keeps the colours.
    float light = luma(color);
    float dark = 1.0 - light;
    float bent = light + tone.x * light * dark * dark * dark;
    dark = 1.0 - bent;
    bent = 1.0 - (dark + tone.y * dark * bent * bent * bent);
    color = min(color * bent / max(light, 0.0001), 1.0);

    // Whites move the bright end, blacks the dark end.
    color += tone.z * color * color * color;
    vec3 below = 1.0 - color;
    color = 1.0 - (below + tone.w * below * below * below);

    color = clamp((color - 0.5) * curve.x + 0.5, 0.0, 1.0);
    color = mix(color, color * color * (3.0 - 2.0 * color), curve.y);
    color = mix(color, vec3(1.0), curve.z);

    float amount = vividness.x * (1.0 + vividness.y * (1.0 - saturationOf(color)));
    color = clamp(mix(vec3(luma(color)), color, amount), 0.0, 1.0);
    if (orange != vec3(0.0) || green != vec3(0.0) || blue != vec3(0.0)) color = clamp(applyHsl(color), 0.0, 1.0);
    return color;
}"""

/** The slices of a table lie side by side, one for each step of blue. */
private const val TABLE_STEPS = LUT_STEPS

/** A picture's colour in a table of new ones, blending between the steps. */
private const val LOOK_UP = """
uniform sampler2D table;
vec3 lookUp(vec3 color) {
    color = clamp(color, 0.0, 1.0) * ($TABLE_STEPS.0 - 1.0);
    float slice = min(floor(color.b), $TABLE_STEPS.0 - 2.0);
    vec2 at = vec2((color.r + 0.5) / $TABLE_STEPS.0 + slice, color.g + 0.5) / $TABLE_STEPS.0;
    vec3 low = texture2D(table, at).rgb;
    vec3 high = texture2D(table, at + vec2(1.0 / $TABLE_STEPS.0, 0.0)).rgb;
    return mix(low, high, color.b - slice);
}"""

/** What comes after the look: a LUT, or nothing. */
private const val WITH_LUT = "$LOOK_UP\nvec3 finish(vec3 color) { return lookUp(color); }"
private const val WITHOUT_LUT = "\nvec3 finish(vec3 color) { return color; }"

private const val FRAGMENT_SHADER = """
uniform sampler2D surroundings;
uniform mat4 around; // from the drawn area to the surroundings
uniform vec2 across; // the sharpening radius, in the texture
uniform vec2 down;
uniform vec2 detail; // clarity, sharpness

float lightAt(vec2 offset) { return luma(texture2D(picture, texel + offset).rgb); }

void main() {
    vec3 color = texture2D(picture, texel).rgb;
    float light = luma(color);
    float extra = 0.0;
    if (detail.y != 0.0) {
        float sides = lightAt(across) + lightAt(-across) + lightAt(down) + lightAt(-down);
        float corners = lightAt(across + down) + lightAt(across - down)
            + lightAt(down - across) + lightAt(-across - down);
        extra += detail.y * (light - (light * 4.0 + sides * 2.0 + corners) / 16.0);
    }
    if (detail.x != 0.0) {
        float difference = light - texture2D(surroundings, (around * vec4(place, 0.0, 1.0)).xy).r;
        // Gentle at strong edges, which would get halos, and at both ends, which would clip.
        extra += detail.x * difference / (1.0 + 4.0 * abs(difference)) * 4.0 * light * (1.0 - light);
    }
    gl_FragColor = vec4(finish(applyLook(max(color + extra, 0.0))), 1.0);
}"""

/** For a neutral look: the same result without the work, which keeps the phone cooler. */
private const val COPY_SHADER = """
void main() { gl_FragColor = vec4(texture2D(picture, texel).rgb, 1.0); }"""

/** Shrinks the picture to its brightness. Averages, because skipping pixels would flicker. */
private const val SHRINK_SHADER = """
uniform vec2 across; // one drawn pixel, in the texture
uniform vec2 down;
void main() {
    float sum = 0.0;
    for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) {
        vec2 offset = (vec2(float(x), float(y)) - 1.5) / 4.0;
        sum += luma(texture2D(picture, texel + across * offset.x + down * offset.y).rgb);
    }
    gl_FragColor = vec4(vec3(sum / 16.0), 1.0);
}"""

/** The whole [LOOK] and the LUT for every step of red, green and blue, so that it only has to be looked up. */
private const val TABLE_SHADER = """
void main() {
    vec2 pixel = floor(place * vec2($TABLE_STEPS.0 * $TABLE_STEPS.0, $TABLE_STEPS.0));
    float slice = floor(pixel.x / $TABLE_STEPS.0);
    vec3 color = vec3(pixel.x - slice * $TABLE_STEPS.0, pixel.y, slice) / ($TABLE_STEPS.0 - 1.0);
    gl_FragColor = vec4(finish(applyLook(color)), 1.0);
}"""

/** What [FRAGMENT_SHADER] does, with a table for the colours and half the neighbours for sharpness. */
private const val LITE_SHADER = """
uniform sampler2D surroundings;
uniform mat4 around;
uniform vec2 across;
uniform vec2 down;
uniform vec2 detail;

float lightAt(vec2 offset) { return luma(texture2D(picture, texel + offset).rgb); }

void main() {
    vec3 color = texture2D(picture, texel).rgb;
    float light = luma(color);
    float extra = 0.0;
    // Halfway to the corners, where OpenGL blends the neighbours by itself. The same at a radius of 1.
    if (detail.y != 0.0) extra += detail.y * (light - 0.25 * (
        lightAt((across + down) * 0.5) + lightAt((across - down) * 0.5)
        + lightAt((down - across) * 0.5) + lightAt((across + down) * -0.5)));
    if (detail.x != 0.0) {
        float difference = light - texture2D(surroundings, (around * vec4(place, 0.0, 1.0)).xy).r;
        extra += detail.x * difference / (1.0 + 4.0 * abs(difference)) * 4.0 * light * (1.0 - light);
    }
    gl_FragColor = vec4(lookUp(color + extra), 1.0);
}"""

/** @param reach how many pixels it looks to either side. A smaller picture needs fewer for the same blur. */
private fun blurShader(reach: Int, spread: String) = """
uniform vec2 across; // to the next pixel in the direction of the blur
void main() {
    float sum = 0.0;
    float weights = 0.0;
    for (int i = -$reach; i <= $reach; i++) {
        float weight = exp(-float(i * i) / $spread);
        sum += weight * texture2D(picture, texel + across * float(i)).r;
        weights += weight;
    }
    gl_FragColor = vec4(vec3(sum / weights), 1.0);
}"""

/**
 * The size at which clarity looks at the surroundings. The same for the viewfinder and the photo,
 * so both get the same result, whatever their own sizes are.
 */
private const val SURROUNDINGS_LONG_SIDE = 256
private const val LITE_SURROUNDINGS_LONG_SIDE = 128

/** The most a [LookProperty.SHARPNESS_RADIUS] can reach, in pixels, with one more to blend with. */
const val SHARPNESS_REACH = 4

/**
 * Draws a texture with a [Look], for the viewfinder, photos and videos. Needs a current OpenGL context,
 * and stays with it. If [needsSurroundings], call [readSurroundings] before [draw].
 *
 * A lite look takes its colours from a table, which makes the number of colour properties irrelevant,
 * and is a little coarser about sharpness and clarity. A LUT is a table to begin with, so on its own it
 * loses nothing that way.
 *
 * @param target GL_TEXTURE_EXTERNAL_OES for frames straight from the camera, or GL_TEXTURE_2D
 */
class LookShader(private val target: Int) {
    private val picture = if (target == GLES11Ext.GL_TEXTURE_EXTERNAL_OES) CAMERA_PICTURE else PLAIN_PICTURE
    private val main = GlProgram(VERTEX_SHADER, picture + COMMON + LOOK + WITHOUT_LUT + FRAGMENT_SHADER)
    private val copy by lazy { GlProgram(VERTEX_SHADER, picture + COMMON + COPY_SHADER) }
    private val shrink by lazy { GlProgram(VERTEX_SHADER, picture + COMMON + SHRINK_SHADER) }
    private val blur by lazy { GlProgram(VERTEX_SHADER, PLAIN_PICTURE + COMMON + blurShader(12, "40.0")) }
    private val liteBlur by lazy { GlProgram(VERTEX_SHADER, PLAIN_PICTURE + COMMON + blurShader(6, "10.0")) }
    private val liteMain by lazy { GlProgram(VERTEX_SHADER, picture + COMMON + LOOK_UP + LITE_SHADER) }
    private val lutMain by lazy { GlProgram(VERTEX_SHADER, picture + COMMON + LOOK + WITH_LUT + FRAGMENT_SHADER) }
    private val tableMaker by lazy { GlProgram(VERTEX_SHADER, PLAIN_PICTURE + COMMON + LOOK + WITHOUT_LUT + TABLE_SHADER) }
    private val lutTableMaker by lazy { GlProgram(VERTEX_SHADER, PLAIN_PICTURE + COMMON + LOOK + WITH_LUT + TABLE_SHADER) }
    private val table by lazy { GlCanvas(TABLE_STEPS * TABLE_STEPS, TABLE_STEPS) }

    private var surroundings: Canvases? = null
    private var shownLook: Look? = null
    /** The one in the [table]. */
    private var tableLook: Look? = null
    private val lutTexture by lazy { createTexture(GLES20.GL_TEXTURE_2D) }
    /** The one in the [lutTexture]. */
    private var shownLut: Lut? = null

    /** Two, because OpenGL can't draw into the texture it is reading. */
    private class Canvases(val width: Int, val height: Int) {
        val result = GlCanvas(width, height)
        val spare = GlCanvas(width, height)
    }

    init {
        GLES20.glDisable(GLES20.GL_DITHER) // on by default, and could change neutral pixels
    }

    fun needsSurroundings(look: Look) = look[LookProperty.CLARITY] != 0f

    /**
     * @param texture the whole picture, not just a piece
     * @param matrix from the corners of the output to those of the texture
     * @param width of the output, only for its shape
     * @param lite the same as that of the look
     */
    fun readSurroundings(texture: Int, matrix: FloatArray, width: Int, height: Int, lite: Boolean) {
        val blur = if (lite) liteBlur else blur
        val longSide = if (lite) LITE_SURROUNDINGS_LONG_SIDE else SURROUNDINGS_LONG_SIDE
        val scale = longSide / maxOf(width, height).toFloat()
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        val canvases = surroundings?.takeIf { it.width == w && it.height == h } ?: run {
            surroundings?.apply { result.release(); spare.release() }
            Canvases(w, h).also { surroundings = it }
        }
        shrink.use()
        shrink.set("transform", *matrix)
        shrink.set("across", matrix[0] / w, matrix[1] / w)
        shrink.set("down", matrix[4] / h, matrix[5] / h)
        GLES20.glBindTexture(target, texture)
        shrink.drawInto(canvases.result.framebuffer, w, h)

        blur.use()
        blur.set("transform", *UNCHANGED)
        blur.set("across", 1f / w, 0f)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, canvases.result.texture)
        blur.drawInto(canvases.spare.framebuffer, w, h)
        blur.set("across", 0f, 1f / h)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, canvases.spare.texture)
        blur.drawInto(canvases.result.framebuffer, w, h)
        checkGl("surroundings")
    }

    /**
     * @param matrix from the corners of the output to those of the texture
     * @param scale how large a pixel of the photo is in the output, below 1 for the viewfinder
     * @param around from the corners of the output to those of what [readSurroundings] drew
     * @param framebuffer where to draw, 0 for the current window
     */
    fun draw(
        texture: Int, matrix: FloatArray, look: Look, width: Int, height: Int, scale: Float,
        around: FloatArray = UNCHANGED, framebuffer: Int = 0
    ) {
        if (look.isNeutral) {
            copy.use()
            copy.set("transform", *matrix)
            GLES20.glBindTexture(target, texture)
            copy.drawInto(framebuffer, width, height)
            return checkGl("copy")
        }
        val fromTable = look.lite || look.isOnlyLut
        if (fromTable && look != tableLook) fillTable(look)
        val lut = look.lut
        val main = if (fromTable) liteMain else if (lut != null) lutMain else main
        main.use()
        if (look != shownLook) {
            look.uniforms().forEach { (name, values) -> main.set(name, *values) }
            main.setTextureUnit("surroundings", 1)
            main.setTextureUnit("table", 2)
            shownLook = look
        }
        if (fromTable) bindTable(table.texture) else if (lut != null) bindTable(textureOf(lut))
        val radius = look[LookProperty.SHARPNESS_RADIUS] * scale
        main.set("transform", *matrix)
        main.set("around", *around)
        main.set("across", matrix[0] / width * radius, matrix[1] / width * radius)
        main.set("down", matrix[4] / height * radius, matrix[5] / height * radius)
        if (needsSurroundings(look)) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, surroundings?.result?.texture ?: 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        }
        GLES20.glBindTexture(target, texture)
        main.drawInto(framebuffer, width, height)
        checkGl("draw")
    }

    private fun fillTable(look: Look) {
        val lut = look.lut
        val maker = if (lut == null) tableMaker else lutTableMaker
        maker.use()
        maker.set("transform", *UNCHANGED)
        look.uniforms().forEach { (name, values) -> maker.set(name, *values) }
        if (lut != null) {
            maker.setTextureUnit("table", 2)
            bindTable(textureOf(lut))
        }
        maker.drawInto(table.framebuffer, TABLE_STEPS * TABLE_STEPS, TABLE_STEPS)
        checkGl("table")
        tableLook = look
    }

    private fun bindTable(texture: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun textureOf(lut: Lut): Int {
        if (lut == shownLut) return lutTexture
        val pixels = ByteBuffer.allocateDirect(lut.table.size).put(lut.table).apply { flip() }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexture)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, TABLE_STEPS * TABLE_STEPS, TABLE_STEPS, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels
        )
        checkGl("LUT")
        shownLut = lut
        return lutTexture
    }
}
