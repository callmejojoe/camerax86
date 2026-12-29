package com.example.camerax86.processing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CubeFileTest {
    private fun read(text: String) = CubeFile.read(text.reader().buffered())

    /** @param color what to make of red, green and blue */
    private fun cube(size: Int, header: String = "", color: (Float, Float, Float) -> List<Float>) = buildString {
        appendLine(header)
        appendLine("LUT_3D_SIZE $size")
        val last = size - 1f
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
            appendLine(color(r / last, g / last, b / last).joinToString(" "))
        }
    }

    private fun ByteArray.at(r: Int, g: Int, b: Int) =
        ((g * 32 * 32 + b * 32 + r) * 4).let { at -> (0..3).map { this[at + it].toInt() and 0xFF } }

    @Test
    fun aCubeThatChangesNothing() {
        val lut = read(cube(17) { r, g, b -> listOf(r, g, b) })
        assertArrayEquals(floatArrayOf(0.1f, 0.52f, 0.97f), lut.at(0.1f, 0.52f, 0.97f), 1e-5f)
        val table = lut.toTable()
        assertEquals(32 * 32 * 32 * 4, table.size)
        assertEquals(listOf(0, 0, 0, 255), table.at(0, 0, 0))
        assertEquals(listOf(255, 255, 255, 255), table.at(31, 31, 31))
        assertEquals("red, green and blue in the right order", listOf(82, 165, 247, 255), table.at(10, 20, 30))
    }

    @Test
    fun curvesAndRanges() {
        val curve = read("LUT_1D_SIZE 3\n0 0 0\n0.25 0.5 0.75\n1 1 1")
        assertArrayEquals(floatArrayOf(0.125f, 0.5f, 0.875f), curve.at(0.25f, 0.5f, 0.75f), 1e-5f)
        val both = read("LUT_1D_SIZE 2\nLUT_3D_SIZE 2\n1 1 1\n0 0 0\n" + cube(2) { r, g, b -> listOf(r, g, b) }.substringAfter("2\n"))
        assertArrayEquals("the curve comes first", floatArrayOf(0.8f, 0.5f, 0f), both.at(0.2f, 0.5f, 1f), 1e-5f)
        val wide = read(cube(2, "DOMAIN_MIN 0 0 0\nDOMAIN_MAX 2 2 2") { r, g, b -> listOf(r, g, b) })
        assertArrayEquals(floatArrayOf(0.5f, 0.25f, 0f), wide.at(1f, 0.5f, 0f), 1e-5f)
    }

    @Test
    fun looseFormatting() {
        val lut = read("\uFEFFTITLE \"Some look\"\r\n# note\r\n\r\nLUT_1D_SIZE 2\r\nSOMETHING_ELSE 5\r\n  0\t0  0 \r\n1e0 1 1\r\n")
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, 0.5f), lut.at(0.5f, 0.5f, 0.5f), 1e-5f)
    }

    @Test
    fun brokenFilesSayWhatIsWrong() {
        fun problem(text: String) = assertThrows(IllegalArgumentException::class.java) { read(text) }.message
        val none = "This isn't a .cube LUT"
        assertEquals(none, problem(""))
        assertEquals(none, problem("Hello there"))
        assertEquals(none, problem("1 2 3"))
        assertEquals("The LUT is incomplete", problem("LUT_1D_SIZE 3\n0 0 0\n1 1 1"))
        assertEquals("The LUT has too many colours for its size", problem("LUT_1D_SIZE 2\n0 0 0\n1 1 1\n1 1 1"))
        assertEquals("Line 2 of the LUT can't be read", problem("LUT_1D_SIZE 2\n0 zero 0"))
        assertEquals("Line 2 of the LUT can't be read", problem("LUT_1D_SIZE 2\nNaN 0 0".replace("NaN", "-NaN")))
        assertEquals("A LUT of size 1000 isn't supported", problem("LUT_3D_SIZE 1000"))
    }

    @Test
    fun whatItWasMadeFor() {
        fun input(header: String, name: String = "") = read("$header\nLUT_1D_SIZE 2\n0 0 0\n1 1 1").input(name)
        assertEquals(LutInput.CINEON, input("#   Input: Cineon Log\n#  Output: a film"))
        assertEquals(LutInput.OTHER_LOG, input("", "SLog3_to_Rec709"))
        assertEquals(LutInput.OTHER_LOG, input("TITLE \"V-Log to V709\""))
        assertEquals(LutInput.OTHER_LOG, input("", "ARRI LogC4"))
        assertEquals(LutInput.PICTURE, input("# Input: Rec.709\n# Output: Cineon Log"))
        assertEquals(LutInput.PICTURE, input("# From my catalogue", "Analog dialog"))
    }

    @Test
    fun filmLooksWorkOnFinishedPictures() {
        val header = "# Input: Cineon Log\n# Display: DCI-P3, Gamma 2.6"
        // Film that shows just what was scanned, on a projector. In linear light until the end.
        val table = read(cube(65, header) { r, g, b ->
            listOf(r, g, b).map { code ->
                val black = Math.pow(10.0, -590 / 300.0)
                val light = (Math.pow(10.0, (code * 1023 - 685) / 300.0) - black) / (1 - black)
                Math.pow(light.coerceIn(0.0, 1.0), 1 / 2.6).toFloat()
            }
        }).toTable()
        assertEquals("black stays black", 0f, table.at(0, 0, 0)[1].toFloat(), 3f)
        assertEquals("white is as bright as the screen", 255, table.at(31, 31, 31).take(3).max())
        for (step in listOf(8, 16, 24)) {
            val expected = step / 31f * 255
            assertEquals("greys keep their brightness", expected, table.at(step, step, step)[1].toFloat(), 12f)
        }
        val (r, g, b) = table.at(25, 5, 5)
        assertTrue("red stays red", r > 150 && g < 80 && b < 80)
    }
}
