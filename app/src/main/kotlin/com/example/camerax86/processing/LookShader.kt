package com.example.camerax86.processing

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.roundToInt

/** Where a pixel lies in the drawn area, 0 to 1, and in the texture. */
private const val VERTEX_SHADER = """#version 300 es
in vec2 position;
uniform mat4 transform;
out vec2 place;
out vec2 texel;
void main() {
    gl_Position = vec4(position, 0.0, 1.0);
    place = (position + 1.0) / 2.0;
    texel = (transform * vec4(place, 0.0, 1.0)).xy;
}"""

private const val CAMERA_PICTURE = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform mediump samplerExternalOES picture;"""

private const val PLAIN_PICTURE = """#version 300 es
precision highp float;
uniform mediump sampler2D picture;"""

private const val COMMON = """
in vec2 place;
in vec2 texel;
out vec4 result;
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

/** The slices of a table lie side by side, one for each step of blue. Goes through every colour of a LUT. */
private const val TABLE_STEPS = 2 * LUT_STEPS - 1

/** A colour's place in a table of new ones. OpenGL blends red and green by itself, blue is up to us. */
private const val LOOK_UP = """
uniform mediump sampler2D table;
vec3 lookUp(vec3 color, float steps) {
    color = clamp(color, 0.0, 1.0) * (steps - 1.0);
    float slice = min(floor(color.b), steps - 2.0);
    vec2 at = vec2((color.r + 0.5) / steps + slice, color.g + 0.5) / steps;
    vec3 low = texture(table, at).rgb;
    vec3 high = texture(table, at + vec2(1.0 / steps, 0.0)).rgb;
    return mix(low, high, color.b - slice);
}"""

/** What comes after the look: a LUT, or nothing. */
private const val WITH_LUT = "$LOOK_UP\nvec3 finish(vec3 color) { return lookUp(color, $LUT_STEPS.0); }"
private const val WITHOUT_LUT = "\nvec3 finish(vec3 color) { return color; }"

/** The whole [LOOK] and the LUT for every step of red, green and blue, so that it only has to be looked up. */
private const val TABLE_SHADER = """
void main() {
    vec2 pixel = floor(place * vec2($TABLE_STEPS.0 * $TABLE_STEPS.0, $TABLE_STEPS.0));
    float slice = floor((pixel.x + 0.5) / $TABLE_STEPS.0);
    vec3 color = vec3(pixel.x - slice * $TABLE_STEPS.0, pixel.y, slice) / ($TABLE_STEPS.0 - 1.0);
    result = vec4(finish(applyLook(color)), 1.0);
}"""

/**
 * Detail first, then the colours from the table. The medium precision is plenty for colours, and
 * much faster on phones.
 */
private const val MAIN_START = """
uniform mediump sampler2D surroundings;
uniform mat4 around; // from the drawn area to the surroundings
uniform vec2 across; // the sharpening radius, in the texture
uniform vec2 down;
uniform mediump vec2 detail; // clarity, sharpness

mediump vec3 at(vec2 offset) { return texture(picture, texel + offset).rgb; }

void main() {
    mediump vec3 color = texture(picture, texel).rgb;
    mediump float light = luma(color);
    mediump float extra = 0.0;"""

private const val SHARPEN = """
    if (detail.y != 0.0) {
        mediump vec3 sides = at(across) + at(-across) + at(down) + at(-down);
        mediump vec3 corners = at(across + down) + at(across - down) + at(down - across) + at(-across - down);
        extra += detail.y * (light - (light * 4.0 + luma(sides * 2.0 + corners)) / 16.0);
    }"""

/**
 * Halfway to the corners, where OpenGL blends the neighbours by itself. The same as [SHARPEN] up to a
 * radius of 1, and a little coarser above.
 */
private const val SHARPEN_QUICKLY = """
    if (detail.y != 0.0) {
        vec2 rising = (across + down) * 0.5;
        vec2 falling = (across - down) * 0.5;
        extra += detail.y * (light - 0.25 * luma(at(rising) + at(-rising) + at(falling) + at(-falling)));
    }"""

private const val MAIN_END = """
    if (detail.x != 0.0) {
        mediump float difference = light - texture(surroundings, (around * vec4(place, 0.0, 1.0)).xy).r;
        // Gentle at strong edges, which would get halos, and at both ends, which would clip.
        extra += detail.x * difference / (1.0 + 4.0 * abs(difference)) * 4.0 * light * (1.0 - light);
    }
    result = vec4(lookUp(color + extra, $TABLE_STEPS.0), 1.0);
}"""

/** For a neutral look: the same result without the work, which keeps the phone cooler. */
private const val COPY_SHADER = """
void main() { result = vec4(texture(picture, texel).rgb, 1.0); }"""

/** Shrinks the picture to its brightness. Averages, because skipping pixels would flicker. */
private const val SHRINK_SHADER = """
uniform vec2 across; // one drawn pixel, in the texture
uniform vec2 down;
void main() {
    float sum = 0.0;
    for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) {
        vec2 offset = (vec2(float(x), float(y)) - 1.5) / 4.0;
        sum += luma(texture(picture, texel + across * offset.x + down * offset.y).rgb);
    }
    result = vec4(vec3(sum / 16.0), 1.0);
}"""

/**
 * Two neighbours at a time: OpenGL blends them if it looks between them, so half the steps are enough.
 *
 * @param reach how many pixels it looks to either side, an even number. A smaller picture needs fewer
 * for the same blur.
 */
private fun blurShader(reach: Int, spread: Float): String {
    fun weight(distance: Int) = exp(-distance * distance / spread)
    val total = weight(0) + 2 * (1..reach).sumOf { weight(it).toDouble() }.toFloat()
    val pairs = (1..reach step 2).joinToString("\n") { near ->
        val both = weight(near) + weight(near + 1)
        val distance = near + weight(near + 1) / both
        "    sum += ${both / total} * (texture(picture, texel + across * $distance).r" +
            " + texture(picture, texel - across * $distance).r);"
    }
    return """
uniform vec2 across; // to the next pixel in the direction of the blur
void main() {
    float sum = ${weight(0) / total} * texture(picture, texel).r;
$pairs
    result = vec4(vec3(sum), 1.0);
}"""
}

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
 * The colours come from a table, which makes the number of colour properties irrelevant. A lite look is
 * a little coarser about sharpness and clarity.
 *
 * @param target GL_TEXTURE_EXTERNAL_OES for frames straight from the camera, or GL_TEXTURE_2D
 */
class LookShader(private val target: Int) {
    private val picture = if (target == GLES11Ext.GL_TEXTURE_EXTERNAL_OES) CAMERA_PICTURE else PLAIN_PICTURE
    // Building one takes a while, so only those that are used.
    private val main by lazy { program(LOOK_UP + MAIN_START + SHARPEN + MAIN_END) }
    private val quickMain by lazy { program(LOOK_UP + MAIN_START + SHARPEN_QUICKLY + MAIN_END) }
    private val copy by lazy { program(COPY_SHADER) }
    private val shrink by lazy { program(SHRINK_SHADER) }
    private val blur by lazy { program(blurShader(12, 40f), PLAIN_PICTURE) }
    private val liteBlur by lazy { program(blurShader(6, 10f), PLAIN_PICTURE) }
    private val tableMaker by lazy { program(LOOK + WITHOUT_LUT + TABLE_SHADER, PLAIN_PICTURE) }
    private val lutTableMaker by lazy { program(LOOK + WITH_LUT + TABLE_SHADER, PLAIN_PICTURE) }
    private val table by lazy { GlCanvas(TABLE_STEPS * TABLE_STEPS, TABLE_STEPS, fine = true) }

    private var surroundings: Canvases? = null
    /** The one in the [table]. */
    private var tableLook: Look? = null
    private val lutTexture by lazy { createTexture(GLES20.GL_TEXTURE_2D) }
    /** The one in the [lutTexture]. */
    private var shownLut: Lut? = null

    private fun program(shader: String, picture: String = this.picture) =
        GlProgram(VERTEX_SHADER, picture + COMMON + shader)

    /** Two, because OpenGL can't draw into the texture it is reading. */
    private class Canvases(val width: Int, val height: Int) {
        val result = GlCanvas(width, height)
        val spare = GlCanvas(width, height)
    }

    init {
        GLES20.glDisable(GLES20.GL_DITHER) // on by default, and could change neutral pixels
    }

    /** Builds what this look needs for the viewfinder, which takes longer than drawing it. */
    fun prepare(look: Look) {
        if (look.isNeutral) {
            copy
            return
        }
        fillTable(look)
        quickMain
        if (needsSurroundings(look)) {
            shrink
            if (look.lite) liteBlur else blur
        }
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
        if (look != tableLook) fillTable(look)
        val radius = look[LookProperty.SHARPNESS_RADIUS] * scale
        val quick = look.lite || radius <= 1 || look[LookProperty.SHARPNESS] == 0f
        val main = if (quick) quickMain else main
        main.use()
        main.set("detail", *look.detail())
        main.setTextureUnit("surroundings", 1)
        main.setTextureUnit("table", 2)
        main.set("transform", *matrix)
        main.set("around", *around)
        main.set("across", matrix[0] / width * radius, matrix[1] / width * radius)
        main.set("down", matrix[4] / height * radius, matrix[5] / height * radius)
        bindTable(table.texture)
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
        look.colours().forEach { (name, values) -> maker.set(name, *values) }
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
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, LUT_STEPS * LUT_STEPS, LUT_STEPS, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels
        )
        checkGl("LUT")
        shownLut = lut
        return lutTexture
    }
}
