package com.example.camerax86.processing

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

private const val EXTENSION = "lut"
private const val VERSION = 1
private const val TABLE_BYTES = LUT_STEPS * LUT_STEPS * LUT_STEPS * 4

/** An imported LUT, ready for the graphics chip. @param table see [CubeFile.toTable] */
class Lut(val id: String, val name: String, val table: ByteArray) {
    override fun equals(other: Any?) = other is Lut && other.id == id
    override fun hashCode() = id.hashCode()
    override fun toString() = name
}

/** The imported LUTs, each in a file of its own in [folder]. They no longer need the .cube file. */
class LutStore(private val folder: File, private val report: (Throwable) -> Unit = {}) {
    /** By name. One that can't be read shouldn't take the others with it. */
    fun load(): List<Lut> = folder.listFiles { file -> file.extension == EXTENSION }.orEmpty()
        .mapNotNull { runCatching { read(it) }.onFailure(report).getOrNull() }
        .sortedBy { it.name.lowercase() }

    /** Another one with the same name stays, and this gets a number. */
    fun add(name: String, table: ByteArray): Lut {
        require(table.size == TABLE_BYTES)
        val taken = load().map { it.name }.toSet()
        val free = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name $it" }.first { it !in taken }
        val lut = Lut(UUID.randomUUID().toString(), free, table)
        folder.mkdirs()
        // Under another name first, so that there is never half a LUT.
        val part = File(folder, "${lut.id}.part")
        DataOutputStream(part.outputStream().buffered()).use {
            it.writeInt(VERSION)
            it.writeUTF(free)
            it.write(table)
        }
        if (!part.renameTo(fileOf(lut.id))) {
            part.delete()
            throw IOException("Couldn't store the LUT")
        }
        return lut
    }

    fun delete(id: String) = fileOf(id).delete()

    private fun fileOf(id: String) = File(folder, "$id.$EXTENSION")

    private fun read(file: File): Lut = DataInputStream(file.inputStream().buffered()).use {
        if (it.readInt() != VERSION) throw IOException("${file.name} is from another version")
        val name = it.readUTF()
        Lut(file.nameWithoutExtension, name, ByteArray(TABLE_BYTES).also(it::readFully))
    }
}
