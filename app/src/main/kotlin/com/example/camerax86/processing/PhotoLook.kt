package com.example.camerax86.processing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.SystemClock
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Every phone can do this much, and the pieces stay small in graphics memory. */
private const val TILE_LIMIT = 2048
private const val SMALL_LONG_SIDE = 1024

/**
 * Draws the photo with the same shader as the viewfinder. Blocks, so call it off the main thread.
 * Throws if the graphics chip can't do it.
 */
fun Look.apply(photo: Bitmap): Bitmap {
    val start = SystemClock.elapsedRealtime()
    val egl = Egl()
    try {
        val limit = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, limit, 0)
        val tiles = tilesOf(photo.width, photo.height, minOf(limit[0], TILE_LIMIT) - 2 * SHARPNESS_REACH)
        val result = draw(photo, tiles)
        AppLog.write(
            LogLevel.INFO, "Processing", "Drew $this on ${photo.width}x${photo.height} in " +
                "${SystemClock.elapsedRealtime() - start} ms, ${tiles.size} tiles"
        )
        return result
    } finally {
        egl.release() // takes the textures and the shader with it
    }
}

private fun Look.draw(photo: Bitmap, tiles: List<Tile>): Bitmap {
    // The same colour space everywhere, or copying between the bitmaps would convert the colours.
    val colors = photo.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
    val result = Bitmap.createBitmap(photo.width, photo.height, Bitmap.Config.ARGB_8888, false, colors)
    val canvas = Canvas(result)
    val shader = LookShader(GLES20.GL_TEXTURE_2D)
    val source = createTexture(GLES20.GL_TEXTURE_2D)
    if (shader.needsSurroundings(this)) {
        val small = shrink(photo)
        upload(small, source)
        if (small !== photo) small.recycle()
        shader.readSurroundings(source, UNCHANGED, photo.width, photo.height)
    }
    // The first tile is the largest.
    val output = GlCanvas(tiles.first().width, tiles.first().height)
    val pixels = ByteBuffer.allocateDirect(tiles.first().width * tiles.first().height * 4)
        .order(ByteOrder.nativeOrder())

    for (tile in tiles) {
        // Sharpening looks at the neighbours, so without them the tiles would have visible borders.
        val around = tile.grownBy(SHARPNESS_REACH, photo.width, photo.height)
        val piece = Bitmap.createBitmap(around.width, around.height, Bitmap.Config.ARGB_8888, true, colors)
        Canvas(piece).drawBitmap(photo, -around.x.toFloat(), -around.y.toFloat(), null)
        upload(piece, source)
        piece.recycle()
        // Bitmaps and OpenGL count rows from opposite ends, but that cancels out on the way back.
        shader.draw(
            source, tile.within(around), this, tile.width, tile.height, scale = 1f,
            area = floatArrayOf(
                tile.x.toFloat() / photo.width, tile.y.toFloat() / photo.height,
                tile.width.toFloat() / photo.width, tile.height.toFloat() / photo.height
            ),
            framebuffer = output.framebuffer
        )
        pixels.clear()
        GLES20.glReadPixels(
            0, 0, tile.width, tile.height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels
        )
        checkGl("read back")
        val drawn = Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888, true, colors)
        drawn.copyPixelsFromBuffer(pixels)
        canvas.drawBitmap(drawn, tile.x.toFloat(), tile.y.toFloat(), null)
        drawn.recycle()
    }
    return result
}

private fun upload(bitmap: Bitmap, texture: Int) {
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    checkGl("upload")
}

/** Halves it until it is about as large as the viewfinder. Halving uses every pixel. */
private fun shrink(photo: Bitmap): Bitmap {
    var small = photo
    while (maxOf(small.width, small.height) > SMALL_LONG_SIDE) {
        val half = Bitmap.createScaledBitmap(small, maxOf(small.width / 2, 1), maxOf(small.height / 2, 1), true)
        if (small !== photo) small.recycle()
        small = half
    }
    return small
}

/** From the corners of the tile to those of the [outer] one that has been uploaded. */
private fun Tile.within(outer: Tile) = UNCHANGED.copyOf().also {
    it[0] = width.toFloat() / outer.width
    it[5] = height.toFloat() / outer.height
    it[12] = (x - outer.x).toFloat() / outer.width
    it[13] = (y - outer.y).toFloat() / outer.height
}
