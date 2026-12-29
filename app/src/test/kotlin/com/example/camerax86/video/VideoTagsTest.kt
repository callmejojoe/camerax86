package com.example.camerax86.video

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VideoTagsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tags = mapOf(VideoTag.MAKE to "itel", VideoTag.MODEL to "P661N")
    private val tagBox = box("udta", box("\u00A9mak", text("itel")) + box("\u00A9mod", text("P661N")))

    private fun box(type: String, content: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + content.size).putInt(8 + content.size).put(type.toByteArray(Charsets.ISO_8859_1))
            .put(content).array()

    private fun text(text: String) = byteArrayOf(0, text.length.toByte(), 0x55, 0xC4.toByte()) + text.toByteArray()

    private val type = box("ftyp", ByteArray(12))
    private val header = box("mvhd", ByteArray(20))
    private val video = box("mdat", ByteArray(50) { it.toByte() })

    private fun file(content: ByteArray): File = folder.newFile().apply { writeBytes(content) }

    private fun <T> File.edit(block: VideoTagger.() -> T): T =
        RandomAccessFile(this, "rw").use { VideoTagger(it.channel, it.channel).block() }

    @Test
    fun indexAtTheEnd() {
        val file = file(type + video + box("moov", header))
        assertEquals(tagBox.size, file.edit { add(tags) })
        assertArrayEquals(type + video + box("moov", header + tagBox), file.readBytes())
    }

    @Test
    fun indexBeforeUnusedSpace() {
        val file = file(type + box("moov", header) + box("free", ByteArray(192)) + video)
        file.edit { add(tags) }
        assertArrayEquals(
            "the video stays where it was",
            type + box("moov", header + tagBox) + box("free", ByteArray(192 - tagBox.size)) + video, file.readBytes()
        )
    }

    @Test
    fun exactlyEnoughSpace() {
        val file = file(type + box("moov", header) + box("free", ByteArray(tagBox.size - 8)) + video)
        file.edit { add(tags) }
        assertArrayEquals(type + box("moov", header + tagBox) + video, file.readBytes())
    }

    @Test
    fun largeVideos() {
        val large = ByteBuffer.allocate(66).putInt(1).put("mdat".toByteArray()).putLong(66).array()
        val file = file(type + large + box("moov", header))
        file.edit { add(tags) }
        assertArrayEquals(type + large + box("moov", header + tagBox), file.readBytes())
    }

    @Test
    fun removing() {
        val file = file(type + video + box("moov", header))
        file.edit { remove(add(tags)) }
        assertArrayEquals("left over, but outside the index", type + video + box("moov", header) + tagBox, file.readBytes())
    }

    @Test
    fun leavesOtherFilesAlone() {
        val index = box("moov", header)
        val files = listOf(
            type + index + video,
            type + index + box("free", ByteArray(tagBox.size - 4)) + video, // no space for the rest's header
            type + video,
            type + video + box("moov", header + box("udta", ByteArray(4))),
            type + video + index.copyOf(index.size - 1),
            ByteArray(5)
        )
        for (content in files) {
            val file = file(content)
            assertThrows(IOException::class.java) { file.edit { add(tags) } }
            assertArrayEquals(content, file.readBytes())
        }
    }
}
