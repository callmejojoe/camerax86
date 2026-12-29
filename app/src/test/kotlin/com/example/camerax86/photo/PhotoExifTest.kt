package com.example.camerax86.photo

import com.example.camerax86.settings.PhotoFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PhotoExifTest {
    /** Orientation, a pointer to the details and a thumbnail. The details are ISO, width and height. */
    private fun exif(order: ByteOrder) = ByteBuffer.allocate(100).order(order).apply {
        put((if (order == ByteOrder.BIG_ENDIAN) "MM" else "II").toByteArray()).putShort(42).putInt(8)
        putShort(2)
        entry(0x0112, 3) { putShort(6).putShort(0) }
        entry(0x8769, 4) { putInt(50) }
        putInt(38) // the thumbnail's directory
        position(50)
        putShort(3)
        entry(0x8827, 3) { putShort(800).putShort(0) }
        entry(0xA002, 4) { putInt(4000) }
        entry(0xA003, 3) { putShort(3000).putShort(0) }
        putInt(0)
    }.array()

    private fun ByteBuffer.entry(tag: Int, type: Int, value: ByteBuffer.() -> Unit) {
        putShort(tag.toShort()).putShort(type.toShort()).putInt(1)
        value()
    }

    private fun segment(marker: Int, content: ByteArray) =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((content.size + 2) shr 8).toByte(), (content.size + 2).toByte()) + content

    private val start = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val picture = segment(0xDA, byteArrayOf(1, 2, 3))
    private fun jpeg(exif: ByteArray) =
        start + segment(0xE0, "JFIF".toByteArray()) + segment(0xE1, "Exif\u0000\u0000".toByteArray() + exif) + picture

    @Test
    fun describesTheDevelopedPhoto() {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val developed = developedExif(jpeg(exif(order)), 3000, 4000)
            val expected = ByteBuffer.wrap(exif(order)).order(order)
                .putShort(18, 1) // upright
                .putInt(34, 0) // no thumbnail
                .putInt(72, 3000)
                .putShort(84, 4000)
                .array()
            assertArrayEquals("$order, and everything else as it was", expected, developed)
        }
    }

    @Test
    fun photosWithoutExif() {
        assertNull(developedExif(start + picture, 1, 1))
        assertNull(developedExif(start, 1, 1))
        assertNull(developedExif(ByteArray(0), 1, 1))
        assertNull("other data in the same kind of segment",
            developedExif(start + segment(0xE1, "http://ns.adobe.com/xap/1.0/".toByteArray()) + picture, 1, 1))
    }

    @Test
    fun jpegsGetItFirst() {
        val exif = exif(ByteOrder.BIG_ENDIAN)
        val out = ByteArrayOutputStream()
        val file = start + segment(0xE0, "JFIF".toByteArray()) + picture
        out.withExif(PhotoFormat.JPEG, exif).write(file)
        assertArrayEquals(
            start + segment(0xE1, "Exif\u0000\u0000".toByteArray() + exif) + file.drop(2).toByteArray(),
            out.toByteArray()
        )
        assertNotNull(developedExif(out.toByteArray(), 1, 1))
    }

    @Test
    fun theSizeOfTheWritesDoesNotMatter() {
        val file = ByteArray(200) { it.toByte() }
        val results = listOf(1, 2, 5, 33, 50, 200).map { size ->
            ByteArrayOutputStream().also { out ->
                val png = out.withExif(PhotoFormat.PNG, byteArrayOf(7, 8, 9))
                for (at in file.indices step size) png.write(file, at, minOf(size, file.size - at))
            }.toByteArray()
        }
        results.forEach { assertArrayEquals(results.first(), it) }
        assertEquals("length, type, content and checksum", 200 + 4 + 4 + 3 + 4, results.first().size)
        assertArrayEquals(file.copyOf(33), results.first().copyOf(33))
        assertEquals("eXIf", String(results.first(), 37, 4))
        assertArrayEquals(file.copyOfRange(33, 200), results.first().copyOfRange(48, 215))
    }

    @Test
    fun dngsAreRefused() {
        assertThrows(IllegalArgumentException::class.java) {
            ByteArrayOutputStream().withExif(PhotoFormat.DNG, ByteArray(10))
        }
    }
}
