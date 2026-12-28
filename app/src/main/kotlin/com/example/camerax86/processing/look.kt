package com.example.camerax86.processing

import android.graphics.*

data class Look(val saturation: Float = 1f, val contrast: Float = 1f, val warmth: Float = 0f)

fun Look.apply(src: Bitmap): Bitmap {
    val c = contrast
    val t = 128f * (1 - c)
    val matrix = ColorMatrix().apply { setSaturation(saturation) }
    matrix.postConcat(ColorMatrix(floatArrayOf(
        c * (1 + warmth), 0f, 0f, 0f, t,
        0f, c, 0f, 0f, t,
        0f, 0f, c * (1 - warmth), 0f, t,
        0f, 0f, 0f, 1f, 0f
    )))
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
    Canvas(out).drawBitmap(src, 0f, 0f, paint)
    return out
}