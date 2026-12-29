package com.example.camerax86.processing

import kotlin.math.PI
import kotlin.math.pow

enum class LookGroup(val label: String) { TONE("Tone"), COLOUR("Colour"), HSL("HSL"), DETAIL("Detail") }

/** Everything a [Look] can change, in the order of the editor. */
enum class LookProperty(
    /** Saved in preferences, so don't change it once released. */
    val key: String,
    val label: String,
    val group: LookGroup,
    val range: ClosedFloatingPointRange<Float> = -100f..100f,
    /** Leaves the picture alone. */
    val neutral: Float = 0f,
    val step: Float = 1f
) {
    EXPOSURE("exposure", "Exposure", LookGroup.TONE, -2f..2f, step = 0.05f), // in EV
    CONTRAST("contrast", "Contrast", LookGroup.TONE),
    HIGHLIGHTS("highlights", "Highlights", LookGroup.TONE),
    SHADOWS("shadows", "Shadows", LookGroup.TONE),
    WHITES("whites", "Whites", LookGroup.TONE),
    BLACKS("blacks", "Blacks", LookGroup.TONE),
    BLACK_LIFT("black_lift", "Black lift", LookGroup.TONE, 0f..100f),
    S_CURVE("s_curve", "S-curve", LookGroup.TONE, 0f..100f),

    TEMPERATURE("temperature", "Temperature", LookGroup.COLOUR), // up is warmer
    TINT("tint", "Tint", LookGroup.COLOUR), // up is magenta, down is green
    VIBRANCE("vibrance", "Vibrance", LookGroup.COLOUR),
    SATURATION("saturation", "Saturation", LookGroup.COLOUR),

    // Hues turn the way of the rainbow: red, orange, yellow, green, cyan, blue, purple.
    ORANGE_HUE("orange_hue", "Orange hue", LookGroup.HSL),
    ORANGE_SATURATION("orange_saturation", "Orange sat.", LookGroup.HSL),
    ORANGE_LUMINANCE("orange_luminance", "Orange lum.", LookGroup.HSL),
    BLUE_HUE("blue_hue", "Blue hue", LookGroup.HSL),
    BLUE_SATURATION("blue_saturation", "Blue sat.", LookGroup.HSL),
    BLUE_LUMINANCE("blue_luminance", "Blue lum.", LookGroup.HSL),
    GREEN_HUE("green_hue", "Green hue", LookGroup.HSL),
    GREEN_SATURATION("green_saturation", "Green sat.", LookGroup.HSL),
    GREEN_LUMINANCE("green_luminance", "Green lum.", LookGroup.HSL),

    CLARITY("clarity", "Clarity", LookGroup.DETAIL),
    SHARPNESS("sharpness", "Sharpness", LookGroup.DETAIL, 0f..100f),
    /** In pixels of the photo. Does nothing without [SHARPNESS]. */
    SHARPNESS_RADIUS("sharpness_radius", "Radius", LookGroup.DETAIL, 0.5f..3f, neutral = 1f, step = 0.1f)
}

/**
 * What our processing does to a picture. Whatever isn't given stays neutral. Can't be changed.
 *
 * @param lite trades a little precision in every property for speed, see [LookShader]
 * @param lut comes after everything else. It is chosen separately, so it isn't saved with presets.
 */
class Look private constructor(
    private val changed: Map<LookProperty, Float>, val lite: Boolean, val lut: Lut?
) {
    constructor(vararg values: Pair<LookProperty, Float>) : this(clean(values.toMap()), false, null)

    operator fun get(property: LookProperty): Float = changed[property] ?: property.neutral

    fun with(property: LookProperty, value: Float) = Look(clean(changed + (property to value)), lite, lut)

    fun lite(lite: Boolean = true) = Look(changed, lite, lut)

    fun withLut(lut: Lut?) = Look(changed, lite, lut)

    /** True if nothing but the [lut] changes the picture. */
    val isOnlyLut get() = changed.keys.all { it == LookProperty.SHARPNESS_RADIUS }
    /** True if it leaves every picture as it is. */
    val isNeutral get() = lut == null && isOnlyLut

    override fun equals(other: Any?) =
        other is Look && other.changed == changed && other.lite == lite && other.lut == lut
    override fun hashCode() = (changed.hashCode() * 31 + lite.hashCode()) * 31 + lut.hashCode()
    override fun toString() = changed.entries.joinToString(
        prefix = if (lite) "Look(lite, " else "Look(", postfix = if (lut == null) ")" else ", LUT $lut)"
    ) { "${it.key.key}=${it.value}" }

    private companion object {
        fun clean(values: Map<LookProperty, Float>) = values
            .mapValues { (property, value) -> value.coerceIn(property.range) }
            .filter { (property, value) -> value != property.neutral }
    }
}

/** What costs the graphics chip the most, the worst first: these look at many pixels to draw one. */
private val ExpensiveEffects = listOf(LookProperty.SHARPNESS, LookProperty.CLARITY)

/** The expensive effects this look uses, in the order to give them up. */
val Look.expensiveEffects get() = ExpensiveEffects.filter { this[it] != it.neutral }

fun Look.without(effects: Set<LookProperty>) = effects.fold(this) { look, it -> look.with(it, it.neutral) }

/** Clarity and sharpness in the shader's own terms. */
fun Look.detail() = floatArrayOf(this[LookProperty.CLARITY] / 100, this[LookProperty.SHARPNESS] / 100 * 1.5f)

/** Tone and colour in the shader's own terms, by the name of each uniform. */
fun Look.colours(): Map<String, FloatArray> {
    fun part(property: LookProperty) = this[property] / 100

    // Multiplying light by a factor multiplies the stored value by a power of it.
    val exposure = 2f.pow(this[LookProperty.EXPOSURE] / 2.2f)
    val warmth = part(LookProperty.TEMPERATURE) * 0.2f
    val tint = part(LookProperty.TINT) * 0.1f
    val red = (1 + warmth) * (1 + tint / 2)
    val green = 1 - tint
    val blue = (1 - warmth) * (1 + tint / 2)

    // Pushing away from the middle has to be gentler, or the curve would turn back on itself.
    fun bend(amount: Float) = amount * if (amount > 0) 1.5f else 0.9f

    fun colour(hue: LookProperty, saturation: LookProperty, luminance: LookProperty) = floatArrayOf(
        part(hue) * (PI / 6).toFloat(), part(saturation), part(luminance) * 0.4f
    )
    return mapOf(
        "gain" to floatArrayOf(exposure * red, exposure * green, exposure * blue),
        "tone" to floatArrayOf(
            bend(part(LookProperty.SHADOWS)), bend(-part(LookProperty.HIGHLIGHTS)),
            part(LookProperty.WHITES) * 0.2f, part(LookProperty.BLACKS) * -0.2f
        ),
        "curve" to floatArrayOf(
            1 + part(LookProperty.CONTRAST) / 2, part(LookProperty.S_CURVE), part(LookProperty.BLACK_LIFT) * 0.2f
        ),
        "vividness" to floatArrayOf(1 + part(LookProperty.SATURATION), part(LookProperty.VIBRANCE)),
        "orange" to colour(
            LookProperty.ORANGE_HUE, LookProperty.ORANGE_SATURATION, LookProperty.ORANGE_LUMINANCE
        ),
        "green" to colour(LookProperty.GREEN_HUE, LookProperty.GREEN_SATURATION, LookProperty.GREEN_LUMINANCE),
        "blue" to colour(LookProperty.BLUE_HUE, LookProperty.BLUE_SATURATION, LookProperty.BLUE_LUMINANCE)
    )
}
