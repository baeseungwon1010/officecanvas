package io.github.baeseungwon1010.officecanvas.pdf

import io.github.baeseungwon1010.officecanvas.ConvertFormat
import io.github.baeseungwon1010.officecanvas.PdfConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Arabic and Hebrew drawn left to right and in shaped forms, and Thai marks in private-use positions, come out as written. */
class PdfScriptsTest {

    private fun read(pieces: List<String>, rtl: Boolean) = PdfScripts.logical(pieces, rtl).joinToString("") { it.first }

    @Test
    fun `right-to-left text drawn left to right is read from the right`() {
        // "שלום 2021" as drawn: the number keeps its order, left of the word.
        assertEquals("שלום 2021", read(listOf("2021 םולש"), true))
        // Brackets drawn in a right-to-left run are mirrored back.
        assertEquals("(שלום)", read(listOf("(םולש)"), true))
        // A Hebrew word in an English line.
        assertEquals("see שלום here", read(listOf("see ", "םולש", " here"), false))
        // Left-to-right text is left as it is.
        assertEquals("plain text", read(listOf("plain text"), false))
    }

    @Test
    fun `presentation forms and Thai private-use marks are the characters they draw`() {
        assertEquals("مالس", PdfScripts.normalize("ﻡﺎﻠﺳ"))
        // Lam-alef is two letters.
        assertEquals("لا", PdfScripts.normalize("ﻻ"))
        // เร่งให้ with the marks a Thai font keeps in its private-use area.
        assertEquals("เร่งให้", PdfScripts.normalize("เรงให"))
        assertEquals("abc", PdfScripts.normalize("abc"))
    }

    /** "سلام 2021" drawn as an Arabic PDF has it: left to right, the letters in their joined forms. */
    private fun arabic(): File {
        val forms = listOf("FEE1", "FE8E", "FEE0", "FEB3", "0032", "0030", "0031", "0020")
        val cmap = "/CIDInit /ProcSet findresource begin 12 dict begin begincmap 1 begincodespacerange <00> <FF> endcodespacerange " +
            "${forms.size} beginbfchar " + forms.withIndex().joinToString(" ") { (i, u) -> "<%02X> <%s>".format(i + 1, u) } +
            " endbfchar endcmap CMapName currentdict /CMap defineresource pop end end"
        val glyph = "500 0 0 0 450 600 d1 0 0 m 450 0 l 450 600 l 0 600 l f"
        val procs = forms.indices.joinToString(" ") { "/g${it + 1} ${7 + it} 0 R" }
        val font = "<< /Type /Font /Subtype /Type3 /FontBBox [0 0 500 600] /FontMatrix [0.001 0 0 0.001 0 0] /CharProcs << $procs >> " +
            "/Encoding << /Type /Encoding /Differences [1 ${forms.indices.joinToString(" ") { "/g${it + 1}" }}] >> " +
            "/FirstChar 1 /LastChar ${forms.size} /Widths [${forms.joinToString(" ") { "500" }}] /Resources << >> /ToUnicode 6 0 R >>"
        val stream = { body: String -> "<< /Length ${body.length} >>\nstream\n$body\nendstream" }
        // Right-aligned lines at the right margin, as drawn: 2021, a space, then the word's letters from its end.
        val line = "\\005\\006\\005\\007\\010\\001\\002\\003\\004"
        val text = StringBuilder("BT /F1 12 Tf 14 TL ")
        repeat(3) { k -> text.append("1 0 0 1 486 ${700 - 14 * k} Tm ($line) Tj ") }
        text.append("ET")
        return TestPdf.page(text.toString(), mapOf("F1" to font), listOf(stream(cmap)) + forms.map { stream(glyph) })
    }

    @Test
    fun `Arabic reaches the Word file in reading order, as right-to-left paragraphs`() {
        val docx = File.createTempFile("arabic", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(arabic(), docx, ConvertFormat.DOCX)
        val xml = ZipFile(docx).use { z -> String(z.getInputStream(z.getEntry("word/document.xml")).readBytes()) }
        val text = Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(xml).joinToString("") { it.groupValues[1] }
        assertTrue(text, "سلام 2021" in text)
        assertTrue(xml, xml.contains("<w:bidi/>") && xml.contains("<w:rtl/>"))
    }
}
