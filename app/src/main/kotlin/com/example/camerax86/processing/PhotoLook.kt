package com.example.camerax86.processing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.SystemClock
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Every phone can do this much, and the pieces stay small in graphics memory. */
private const val TILE_LIMIT = 2048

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
        val tiles = tilesOf(photo.width, photo.height, minOf(limit[0], TILE_LIMIT))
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
    // Pixels map one to one, so never mix neighbours.
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
    // The first tile is the largest.
    val width = tiles.first().width
    val height = tiles.first().height
    drawInto(createTexture(GLES20.GL_TEXTURE_2D), width, height)
    val pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())

    for (tile in tiles) {
        val piece = Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888, true, colors)
        Canvas(piece).drawBitmap(photo, -tile.x.toFloat(), -tile.y.toFloat(), null)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, source)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, piece, 0)
        checkGl("upload")
        // Bitmaps and OpenGL count rows from opposite ends, but that cancels out on the way back.
        shader.draw(source, UNCHANGED, this, tile.width, tile.height)
        pixels.clear()
        GLES20.glReadPixels(
            0, 0, tile.width, tile.height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels
        )
        checkGl("read back")
        piece.copyPixelsFromBuffer(pixels)
        canvas.drawBitmap(piece, tile.x.toFloat(), tile.y.toFloat(), null)
        piece.recycle()
    }
    return result
}

/** From here on, everything is drawn into [texture] instead of on a surface. */
private fun drawInto(texture: Int, width: Int, height: Int) {
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
    GLES20.glTexImage2D(
        GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
    )
    val names = IntArray(1)
    GLES20.glGenFramebuffers(1, names, 0)
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, names[0])
    GLES20.glFramebufferTexture2D(
        GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0
    )
    val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
    if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) throw IOException("Can't draw offscreen, status 0x%x".format(status))
    checkGl("offscreen setup")
}

private val UNCHANGED = floatArrayOf(
    1f, 0f, 0f, 0f,
    0f, 1f, 0f, 0f,
    0f, 0f, 1f, 0f,
    0f, 0f, 0f, 1f
)
