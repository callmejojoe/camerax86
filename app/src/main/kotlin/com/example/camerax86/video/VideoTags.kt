package com.example.camerax86.video

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** The usual tags of phone cameras. MediaRecorder can't write any of them. */
enum class VideoTag(val type: String) {
    MAKE("\u00A9mak"),
    MODEL("\u00A9mod"),
    SOFTWARE("\u00A9swr"),
    /** With the time zone, which the file's own date doesn't have. */
    DATE("\u00A9day"),
    LOCATION("\u00A9xyz")
}

/** One char per byte, which the copyright sign needs. */
private val TYPES = Charsets.ISO_8859_1
private const val HEADER = 8L
private const val NO_LANGUAGE: Short = 0x55C4

private class Box(val type: String, val start: Long, val size: Long) {
    val end get() = start + size
}

/**
 * Adds tags to a finished MP4 file without touching the video in it. The last step is a single
 * number, and the file is playable before and after it.
 */
class VideoTagger(private val input: FileChannel, private val output: FileChannel) {
    /** Returns how many bytes that took, for [remove]. Throws without a change if there is no room. */
    fun add(tags: Map<VideoTag, String>): Int {
        val files = boxes(0, input.size())
        val index = files.find { it.type == "moov" } ?: throw IOException("No index in the video")
        if (boxes(index.start + HEADER, index.end).any { it.type == "udta" }) throw IOException("Already has tags")
        val added = tagBox(tags)
        val size = added.remaining()

        // It has to follow the index directly: either that is the last thing, or there is unused space.
        val next = files.find { it.start == index.end }
        if (next != null) {
            val left = next.size - size
            if (next.type != "free" || left != 0L && left < HEADER) throw IOException("No room for tags before ${next.type}")
            if (left > 0) write(header("free", left.toInt()), index.end + size)
        }
        write(added, index.end)
        writeSize(index, index.size + size)
        return size
    }

    /** Takes back what [add] did. The bytes stay in the file, but nothing reads them. */
    fun remove(size: Int) {
        val index = boxes(0, input.size()).find { it.type == "moov" } ?: throw IOException("No index in the video")
        writeSize(index, index.size - size)
    }

    private fun writeSize(box: Box, size: Long) =
        write(ByteBuffer.allocate(4).putInt(size.toInt()).apply { flip() }, box.start)

    private fun boxes(from: Long, to: Long): List<Box> = buildList {
        var at = from
        while (at < to) {
            val short = read(at, 8)
            val size = short.getInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also(short::get).toString(TYPES)
            val real = when (size) {
                0L -> to - at // up to the end
                1L -> read(at + 8, 8).getLong()
                else -> size
            }
            if (real < HEADER || real > to - at) throw IOException("Broken $type box at $at")
            // Only the size of the index is ever changed, and that is never this large.
            if (type == "moov" && size != real) throw IOException("Unusual index")
            add(Box(type, at, real))
            at += real
        }
    }

    private fun read(at: Long, count: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(count)
        while (buffer.hasRemaining()) {
            if (input.read(buffer, at + buffer.position()) < 0) throw IOException("The video ends early")
        }
        buffer.flip()
        return buffer
    }

    private fun write(buffer: ByteBuffer, at: Long) {
        var position = at
        while (buffer.hasRemaining()) position += output.write(buffer, position)
    }
}

private fun header(type: String, size: Int): ByteBuffer =
    ByteBuffer.allocate(8).putInt(size).put(type.toByteArray(TYPES)).apply { flip() }

private fun tagBox(tags: Map<VideoTag, String>): ByteBuffer {
    val texts = tags.map { (tag, text) -> tag.type to text.toByteArray() }
    val size = 8 + texts.sumOf { (_, text) -> 12 + text.size }
    return ByteBuffer.allocate(size).put(header("udta", size)).apply {
        for ((type, text) in texts) {
            put(header(type, 12 + text.size)).putShort(text.size.toShort()).putShort(NO_LANGUAGE).put(text)
        }
        flip()
    }
}
