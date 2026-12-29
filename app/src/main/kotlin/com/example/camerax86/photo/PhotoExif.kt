package com.example.camerax86.photo

import com.example.camerax86.settings.PhotoFormat
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

// Encoding a bitmap loses the camera's EXIF data. This carries it over as it is, so nothing is
// rounded or left out, not even the parts that only the phone's maker understands.

private val EXIF_HEADER = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII)

private const val TAG_WIDTH = 0x0100
private const val TAG_HEIGHT = 0x0101
private const val TAG_ORIENTATION = 0x0112
private const val TAG_EXIF_IFD = 0x8769
private const val TAG_PIXEL_WIDTH = 0xA002
private const val TAG_PIXEL_HEIGHT = 0xA003
private const val TYPE_SHORT = 3

/**
 * The EXIF data of a camera JPEG, for a developed version of it that is already upright and has the
 * given size. Leaves out the embedded thumbnail, which would show the photo without its profile.
 * Null if there is none.
 */
fun developedExif(jpeg: ByteArray, width: Int, height: Int): ByteArray? {
    val exif = findExif(jpeg) ?: return null
    val order = when (String(exif, 0, 2, Charsets.US_ASCII)) {
        "II" -> ByteOrder.LITTLE_ENDIAN
        "MM" -> ByteOrder.BIG_ENDIAN
        else -> return null
    }
    val data = ByteBuffer.wrap(exif).order(order)
    var details = 0
    val end = data.forEachTag(data.getInt(4)) { tag, at ->
        when (tag) {
            TAG_WIDTH -> data.putNumber(at, width)
            TAG_HEIGHT -> data.putNumber(at, height)
            TAG_ORIENTATION -> data.putNumber(at, 1)
            TAG_EXIF_IFD -> details = data.getInt(at + 8)
        }
    }
    data.putInt(end, 0) // the thumbnail would be next
    if (details != 0) data.forEachTag(details) { tag, at ->
        when (tag) {
            TAG_PIXEL_WIDTH -> data.putNumber(at, width)
            TAG_PIXEL_HEIGHT -> data.putNumber(at, height)
        }
    }
    return exif
}

/** Without the header, so it starts with the byte order. */
private fun findExif(jpeg: ByteArray): ByteArray? {
    val data = ByteBuffer.wrap(jpeg) // JPEG itself is always big endian
    var at = 2
    while (at + 4 <= jpeg.size && jpeg[at] == 0xFF.toByte()) {
        val marker = jpeg[at + 1].toInt() and 0xFF
        if (marker == 0xFF) { // padding
            at++
            continue
        }
        if (marker == 0xDA) return null // the picture starts, so no more metadata
        val end = at + 2 + (data.getShort(at + 2).toInt() and 0xFFFF)
        val start = at + 4 + EXIF_HEADER.size
        if (marker == 0xE1 && start <= end && end <= jpeg.size &&
            jpeg.copyOfRange(at + 4, start).contentEquals(EXIF_HEADER)
        ) return jpeg.copyOfRange(start, end)
        at = end
    }
    return null
}

/** Calls [block] with every tag and where its entry starts. Returns where the entries end. */
private inline fun ByteBuffer.forEachTag(directory: Int, block: (tag: Int, at: Int) -> Unit): Int {
    val count = getShort(directory).toInt() and 0xFFFF
    for (i in 0 until count) {
        val at = directory + 2 + i * 12
        block(getShort(at).toInt() and 0xFFFF, at)
    }
    return directory + 2 + count * 12
}

private fun ByteBuffer.putNumber(at: Int, value: Int) {
    if (getShort(at + 2).toInt() == TYPE_SHORT) putShort(at + 8, value.toShort()) else putInt(at + 8, value)
}

/** Adds [exif] to the JPEG or PNG that is written to the result. */
fun OutputStream.withExif(format: PhotoFormat, exif: ByteArray): OutputStream = when (format) {
    PhotoFormat.JPEG -> Inserting(this, 2, jpegSegment(exif)) // right after the start marker
    PhotoFormat.PNG -> Inserting(this, 33, pngChunk(exif)) // after the signature and the header chunk
    PhotoFormat.DNG -> throw IllegalArgumentException("DNG files are never changed")
}

private fun jpegSegment(exif: ByteArray): ByteArray {
    val size = 2 + EXIF_HEADER.size + exif.size
    require(size <= 0xFFFF) { "Too much EXIF data for a JPEG" }
    return ByteBuffer.allocate(2 + size).putShort(0xFFE1.toShort()).putShort(size.toShort())
        .put(EXIF_HEADER).put(exif).array()
}

private fun pngChunk(exif: ByteArray): ByteArray {
    val type = "eXIf".toByteArray(Charsets.US_ASCII)
    val crc = CRC32().apply {
        update(type)
        update(exif)
    }
    return ByteBuffer.allocate(12 + exif.size).putInt(exif.size).put(type).put(exif).putInt(crc.value.toInt()).array()
}

/** Puts [extra] after the first [position] bytes. Doesn't hold the file in memory, which can be 30 MB. */
private class Inserting(out: OutputStream, private val position: Int, private val extra: ByteArray) :
    FilterOutputStream(out) {
    private var written = 0

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        val before = minOf(len, position - written)
        if (before > 0) {
            out.write(b, off, before)
            written += before
            if (written == position) out.write(extra)
        }
        val rest = len - maxOf(before, 0)
        if (rest > 0) out.write(b, off + len - rest, rest)
    }
}
