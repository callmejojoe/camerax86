package com.example.camerax86.merge

import android.graphics.Bitmap

/** The pixels of a bitmap stay outside the memory limit for apps, unlike arrays of the same size. */
class BitmapPicture(private val bitmap: Bitmap) : Picture {
    override val width = bitmap.width
    override val height = bitmap.height

    override fun read(y: Int, rows: Int, into: IntArray) = bitmap.getPixels(into, 0, width, 0, y, width, rows)
    override fun write(y: Int, rows: Int, from: IntArray) = bitmap.setPixels(from, 0, width, 0, y, width, rows)
}
