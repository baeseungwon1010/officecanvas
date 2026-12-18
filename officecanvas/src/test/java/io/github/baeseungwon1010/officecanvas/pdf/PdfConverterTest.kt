package io.github.baeseungwon1010.officecanvas.pdf

import io.github.baeseungwon1010.officecanvas.docx.parse
import io.github.baeseungwon1010.officecanvas.hwp.parse
import io.github.baeseungwon1010.officecanvas.ole.open
import io.github.baeseungwon1010.officecanvas.ConvertFormat
import io.github.baeseungwon1010.officecanvas.OfficeCanvasException
import io.github.baeseungwon1010.officecanvas.PdfConverter
import io.github.baeseungwon1010.officecanvas.docx.DocxParser
import io.github.baeseungwon1010.officecanvas.hwp.HwpParser
import io.github.baeseungwon1010.officecanvas.hwpx.DrawingKind
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement
import io.github.baeseungwon1010.officecanvas.ole.Ole2Reader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipFile

/**
 * Converts pdf_samples/sample.pdf (LibreOffice's export of docx_samples/sample.docx)
 * and reads the result back: the DOCX with this library's own Word reader, the
 * HWPX by its XML, the HWP with its own Hangul reader.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfConverterTest {

    private fun file(name: String) = File(javaClass.classLoader!!.getResource("pdf_samples/$name")!!.toURI())

    private fun convert(name: String, format: ConvertFormat): File {
        val out = File.createTempFile("conv", "." + format.name.lowercase()).apply { deleteOnExit() }
        assertEquals(3, PdfConverter.convert(file(name), out, format))
        return out
    }

    private fun texts(els: List<HwpxElement>): List<String> = els.flatMap {
        when (it) {
            is HwpxElement.TextRun -> listOf(it.text)
            is HwpxElement.Table -> it.cells.flatten().filterNotNull().flatMap { c -> texts(c.elements) }
            is HwpxElement.Drawing -> texts(it.content)
            else -> emptyList()
        }
    }

    @Test
    fun `DOCX keeps the pages, text, table, picture and header and footer`() {
        val doc = DocxParser.parse(convert("sample.pdf", ConvertFormat.DOCX))
        try {
            assertEquals(3, doc.pages.size)
            val page1 = texts(doc.pages[0].elements).joinToString("\n")
            assertTrue(page1, "DOCX sample" in page1)
            assertTrue(page1, page1.replace(" ", "").contains("한글문단은띄어쓰기에서"))
            // The header repeated on every page went into the header, the page
            // number in the footer became a field (so it reads 2 on page 2).
            for ((i, p) in doc.pages.withIndex()) {
                val runs = p.elements.filterIsInstance<HwpxElement.TextRun>()
                assertTrue(runs.any { it.text.contains("OfficeCanvas sample header") && it.yHu < 0 })
                assertTrue(runs.any { it.text.trim() == "Page ${i + 1}" })
            }
            val all = doc.pages.flatMap { it.elements }
            // The table: three columns, a cell merged across and one merged down, a shaded cell.
            val table = all.filterIsInstance<HwpxElement.Table>().single { it.columnWidthsHu.size == 3 }
            val cells = table.cells.flatten().filterNotNull()
            assertTrue(cells.any { it.colSpan == 2 })
            assertTrue(cells.any { it.rowSpan == 3 })
            assertTrue(cells.any { it.borderFill?.fillArgb == 0xFFD9E2F3.toInt() })
            assertTrue("Merged across" in texts(listOf(table)).joinToString(" "))
            // The shaded paragraph, and the picture.
            assertTrue(all.any { it is HwpxElement.Drawing && it.kind == DrawingKind.RECTANGLE && it.fillArgb == 0xFFFFF2CC.toInt() })
            assertTrue(all.any { it is HwpxElement.ImageEl })
            // Bold, italic and red runs.
            val runs = all.filterIsInstance<HwpxElement.TextRun>().flatMap { it.spans }
            assertTrue(runs.any { it.text.startsWith("Bold") && it.style.bold })
            assertTrue(runs.any { it.text.startsWith("italic") && it.style.italic })
            assertTrue(runs.any { it.text.startsWith("red") && it.style.colorArgb == 0xFFC00000.toInt() })
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `HWPX has the same content in Hangul's structure`() {
        ZipFile(convert("sample.pdf", ConvertFormat.HWPX)).use { z ->
            assertEquals("mimetype", z.entries().nextElement().name)
            assertEquals("application/hwp+zip", String(z.getInputStream(z.getEntry("mimetype")).readBytes()))
            val section = String(z.getInputStream(z.getEntry("Contents/section0.xml")).readBytes())
            assertTrue("DOCX sample" in section)
            assertTrue(section.contains("colCnt=\"3\""))
            assertTrue(section.contains("colSpan=\"2\"") && section.contains("rowSpan=\"3\""))
            assertTrue(section.contains("<hp:header") && section.contains("numType=\"PAGE\""))
            val header = String(z.getInputStream(z.getEntry("Contents/header.xml")).readBytes())
            assertTrue(header.contains("faceColor=\"#D9E2F3\""))
            assertTrue(z.entries().toList().any { it.name.startsWith("BinData/") })
            val hpf = String(z.getInputStream(z.getEntry("Contents/content.hpf")).readBytes())
            assertTrue(hpf.contains("BinData/image1"))
        }
    }

    @Test
    fun `HWP opens with the library's own Hangul reader`() {
        val out = convert("sample.pdf", ConvertFormat.HWP)
        Ole2Reader.open(out).use { ole ->
            for (s in listOf("FileHeader", "DocInfo", "BodyText/Section0", "BinData/BIN0001.png")) assertTrue(s, ole.hasStream(s) || s.startsWith("BinData") && ole.hasStream("BinData/BIN0001.jpg"))
            assertEquals("HWP Document File", String(ole.readStream("FileHeader")!!, 0, 17, Charsets.US_ASCII))
        }
        val doc = HwpParser.parse(out)
        try {
            val all = texts(doc.pages.flatMap { it.elements }).joinToString("\n")
            assertTrue(all, "DOCX sample" in all)
            assertTrue(all, "Merged across" in all)
            val tables = doc.pages.flatMap { it.elements }.filterIsInstance<HwpxElement.Table>()
            assertTrue(tables.any { t -> t.columnWidthsHu.size == 3 && t.cells.flatten().filterNotNull().any { it.colSpan == 2 } })
        } finally {
            doc.resources?.close()
        }
    }

    private fun all(els: List<HwpxElement>): List<HwpxElement> = els.flatMap {
        listOf(it) + when (it) {
            is HwpxElement.Table -> it.cells.flatten().filterNotNull().flatMap { c -> all(c.elements) }
            is HwpxElement.Drawing -> all(it.content)
            else -> emptyList()
        }
    }

    @Test
    fun `columns stay side by side, pictures in a row stay in a row`() {
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        assertEquals(1, PdfConverter.convert(file("layout.pdf"), out, ConvertFormat.DOCX))
        val doc = DocxParser.parse(out)
        try {
            // Everything still fits on its one page.
            assertEquals(1, doc.pages.size)
            val els = all(doc.pages[0].elements)
            val lines = els.filterIsInstance<HwpxElement.TextRun>().map { it.text }
            // The columns share baselines across a 1.2 em gutter: no line runs from one into the other.
            assertTrue(lines.joinToString("\n"), lines.none { "west" in it && "east" in it })
            assertTrue(lines.any { "west" in it } && lines.any { "east" in it })
            val tables = els.filterIsInstance<HwpxElement.Table>()
            assertTrue(tables.any { t -> t.columnWidthsHu.size == 2 && texts(listOf(t)).joinToString(" ").let { "west" in it && "east" in it } })
            // The three touching pictures share a row; the shadow is gone; the chart's empty grid isn't a table.
            assertEquals(3, els.count { it is HwpxElement.ImageEl })
            assertTrue(tables.any { t -> t.cells.size == 1 && t.cells[0].count { c -> c != null && c.elements.any { it is HwpxElement.ImageEl } } == 3 })
            assertTrue(tables.none { it.columnWidthsHu.size * it.rowHeightsHu.size >= 12 })
            // The right tab stop keeps its line.
            assertTrue(lines.joinToString("\n"), lines.any { "Left" in it && "Right" in it })
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `tables without rules down are tables, a list and pairs of words are not`() {
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        assertEquals(1, PdfConverter.convert(file("tables.pdf"), out, ConvertFormat.DOCX))
        val doc = DocxParser.parse(out)
        try {
            // (A table of one row is how side-by-side columns are written.)
            val tables = all(doc.pages[0].elements).filterIsInstance<HwpxElement.Table>().filter { it.rowHeightsHu.size > 1 }
            fun cellTexts(t: HwpxElement.Table) = t.cells.map { row -> row.map { c -> c?.let { texts(it.elements).joinToString(" ").replace(Regex("\\s+"), " ").trim() } ?: "" } }
            assertEquals(tables.map { cellTexts(it) }.toString(), 2, tables.size)
            // Three columns, five rows: the wrapped cell stays in its row.
            val three = cellTexts(tables.single { it.columnWidthsHu.size == 3 })
            assertEquals(5, three.size)
            assertEquals(listOf("Item", "Size", "Meaning"), three[0].filter { it.isNotEmpty() })
            assertTrue(three.toString(), three[2].any { "set bits are known" in it && "(the rest unknown)" in it })
            assertTrue(three.toString(), three[4].containsAll(listOf("ct", "2048 bit", "ciphertext")))
            // The rule under the heading is the first row's bottom border.
            val head = tables.single { it.columnWidthsHu.size == 3 }.cells[0].filterNotNull()
            assertTrue(head.all { (it.borderFill?.bottom?.widthHu ?: 0) > 0 })
            val two = cellTexts(tables.single { it.columnWidthsHu.size == 2 })
            assertEquals(listOf("0110", "subtract"), two.last())
            // The list and the pairs of words aren't tables of rows.
            val lines = all(doc.pages[0].elements).filterIsInstance<HwpxElement.TextRun>().map { it.text }
            assertTrue(lines.toString(), lines.any { "first point" in it } && lines.any { "Room" in it })
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `symbol fonts' bullets come out as the characters they show`() {
        // LibreOffice sets Word's Symbol and Wingdings characters in OpenSymbol, their codes kept as the text
        // (private use, or a Latin-1 letter); some writers give a Wingdings font's text as its codes in Latin-1.
        val cmap = "/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CMapName /T def 1 begincodespacerange <00> <FF> endcodespacerange " +
            "3 beginbfchar <01> <F06E> <02> <F061> <03> <00E6> endbfchar endcmap CMapName currentdict /CMap defineresource pop end end"
        val fonts = mapOf(
            "F1" to "Helvetica",
            "F2" to "<< /Type /Font /Subtype /TrueType /BaseFont /CAAAAA+OpenSymbol /FirstChar 0 /LastChar 3 /Widths [0 600 600 600] /ToUnicode 8 0 R >>",
            "F3" to "<< /Type /Font /Subtype /TrueType /BaseFont /Wingdings-Regular /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 255 /Widths [${List(224) { 800 }.joinToString(" ")}] >>"
        )
        val lines = listOf("F2" to "<01>", "F2" to "<02>", "F2" to "<03>", "F3" to "(\\340)", "F3" to "(\\237)", "F3" to "(l)")
        val content = StringBuilder("BT\n")
        for ((k, l) in lines.withIndex()) content.append("/${l.first} 12 Tf 1 0 0 1 72 ${700 - k * 30} Tm ${l.second} Tj /F1 12 Tf 1 0 0 1 90 ${700 - k * 30} Tm (line $k) Tj\n")
        content.append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(content.toString(), fonts, listOf("<< /Length ${cmap.length} >>\nstream\n$cmap\nendstream")), out, ConvertFormat.DOCX)
        val doc = DocxParser.parse(out)
        try {
            val text = texts(all(doc.pages[0].elements)).joinToString("\n")
            // Wingdings' square and arrow, Symbol's alpha, Wingdings' arrow, bullet and dot.
            for (want in listOf("■", "α", "↘", "➔", "•", "●")) assertTrue("$want in $text", want in text)
            for (not in listOf("ν", "æ", "à", "Ÿ")) assertTrue("$not in $text", not !in text)
            // (A space after a symbol, in its font, stays a space.)
            assertTrue(text, "➔ line 3" in text && "● line 5" in text)
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `tables ruled across, one under another, an empty line between, stay apart`() {
        // Two tables of three rows ruled only across, 20 pt apart; then a form with two empty rows, one table.
        val content = StringBuilder("0 g\n")
        val text = StringBuilder("BT /F1 10 Tf\n")
        fun table(name: String, top: Double, filled: List<Boolean>) {
            for (k in 0..filled.size) content.append("72 ${top - k * 20} 468 0.75 re f\n")
            for ((r, f) in filled.withIndex()) if (f) for (c in 0..1) text.append("1 0 0 1 ${80 + c * 220} ${top - r * 20 - 14} Tm ($name $r $c) Tj\n")
        }
        table("A", 700.0, List(3) { true })
        table("B", 620.0, List(3) { true })
        table("C", 400.0, listOf(true, false, false, true, true))
        content.append(text).append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(content.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val doc = DocxParser.parse(out)
        try {
            val tables = all(doc.pages[0].elements).filterIsInstance<HwpxElement.Table>()
            fun cellTexts(t: HwpxElement.Table) = t.cells.map { row -> row.map { c -> c?.let { texts(it.elements).joinToString(" ").trim() } ?: "" } }
            val got = tables.map { cellTexts(it) }
            assertEquals(got.toString(), (0..2).map { r -> listOf("A $r 0", "A $r 1") }, got.single { t -> t.flatten().any { "A 0 0" in it } })
            assertEquals(got.toString(), (0..2).map { r -> listOf("B $r 0", "B $r 1") }, got.single { t -> t.flatten().any { "B 0 0" in it } })
            assertEquals(got.toString(), 5, got.single { t -> t.flatten().any { "C 0 0" in it } }.size)
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `short lines ending statements are lines of their own, short lines going on are one paragraph`() {
        // Code set in a proportional font, its lines nowhere near the right margin: each line is
        // its own. Lines of a box drawn without lines, ending mid-sentence, run on.
        val text = StringBuilder("BT /F1 10 Tf\n")
        fun line(y: Int, s: String) = text.append("1 0 0 1 72 $y Tm ($s) Tj\n")
        line(700, "import java.net.*;"); line(688, "import java.io.*;"); line(676, "worker.start();")
        line(600, "The adapter you need for your device,"); line(588, "bring it yourself to the hall")
        text.append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(text.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val xml = ZipFile(out).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val paras = Regex("<w:p>.*?</w:p>").findAll(xml).map { p -> Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] }.trim() }.toList()
        for (l in listOf("import java.net.*;", "import java.io.*;", "worker.start();")) assertTrue(paras.toString(), l in paras)
        assertTrue(paras.toString(), paras.any { "device, bring" in it })
    }

    @Test
    fun `a hyphen ending a line stays where both halves are words, and goes where it split one`() {
        val text = StringBuilder("BT /F1 13 Tf\n")
        fun line(y: Int, s: String) = text.append("1 0 0 1 72 $y Tm ($s) Tj\n")
        line(700, "The queue holds the tasks of every kind, the jobs that run at low-")
        line(685, "priority and the ones that must run at once, all of them set in")
        line(670, "one line, and the scheduler takes them in turn for the trans-")
        line(655, "formation of each, as the low and the priority ones do.")
        text.append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(text.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val xml = ZipFile(out).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val all = Regex("<w:p>.*?</w:p>").findAll(xml).joinToString("|") { p -> Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] } }
        assertTrue(all, "run at low-priority and" in all)
        assertTrue(all, "for the transformation of each" in all)
    }

    @Test
    fun `lines of a derivation are lines of their own, prose with a sign in it goes on`() {
        val text = StringBuilder("BT /F1 10 Tf\n")
        fun line(y: Int, s: String) = text.append("1 0 0 1 72 $y Tm ($s) Tj\n")
        line(700, "Intersection: x = 2x + 3, x = 3"); line(688, "A = (2x + 3 - x) dx"); line(676, "= 9 + 9 - 9")
        line(640, "The set R = {R1, R2} holds the resources"); line(628, "of every kind the system has to give out")
        text.append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(text.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val xml = ZipFile(out).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val paras = Regex("<w:p>.*?</w:p>").findAll(xml).map { p -> Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] }.trim() }.toList()
        for (l in listOf("Intersection: x = 2x + 3, x = 3", "A = (2x + 3 - x) dx", "= 9 + 9 - 9")) assertTrue(paras.toString(), l in paras)
        assertTrue(paras.toString(), "The set R = {R1, R2} holds the resources of every kind the system has to give out" in paras)
    }

    @Test
    fun `a line ending short of the others because the next word was too long for it goes on`() {
        // The second line stops five ems short of the others: the next line's first word, wider than that, wrapped.
        val text = StringBuilder("BT /F1 10 Tf\n")
        fun line(y: Int, s: String) = text.append("1 0 0 1 72 $y Tm ($s) Tj\n")
        line(700, "word ".repeat(19).trim()); line(688, "word ".repeat(17).trim())
        line(676, "MMMMMMM " + "word ".repeat(16).trim()); line(664, "word word end.")
        text.append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(text.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val xml = ZipFile(out).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val paras = Regex("<w:p>.*?</w:p>").findAll(xml).map { p -> Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] }.trim() }
            .filter { it.isNotEmpty() }.toList()
        assertEquals(paras.toString(), 1, paras.size)
    }

    @Test
    fun `a little more space after a sentence's end than between lines starts a paragraph`() {
        // Lines 12 points apart, paragraphs 15: less than the space that sets paragraphs apart anywhere.
        val words = "word ".repeat(15)
        val text = StringBuilder("BT /F1 10 Tf\n")
        fun line(y: Int, s: String) = text.append("1 0 0 1 72 $y Tm ($s) Tj\n")
        line(700, words + "start"); line(688, words + "ends."); line(673, words + "again"); line(661, words + "done.")
        text.append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(text.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val xml = ZipFile(out).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val paras = Regex("<w:p>.*?</w:p>").findAll(xml).map { p -> Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] }.trim() }
            .filter { it.isNotEmpty() }.toList()
        assertEquals(paras.toString(), 2, paras.size)
        assertTrue(paras.toString(), paras[0].endsWith("ends.") && paras[1].endsWith("done."))
    }

    @Test
    fun `text in a shaded box wraps at the box's edge`() {
        // Ending short of the page's text but at the box's edge, the first line runs on.
        val text = "0.9 g 60 676 280 40 re f 0 g BT /F1 10 Tf " +
            "1 0 0 1 72 700 Tm (Lorem ipsum dolor sit amet, these are the words) Tj " +
            "1 0 0 1 72 688 Tm (consectetur adipiscing words that go on in the box.) Tj " +
            "1 0 0 1 72 600 Tm (${"Outside the box, a line that runs all the way to the margin, all the way there.".padEnd(100, '.')}) Tj ET"
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(text, mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val xml = ZipFile(out).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val paras = Regex("<w:p>.*?</w:p>").findAll(xml).map { p -> Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] }.trim() }.toList()
        assertTrue(paras.toString(), paras.any { it.startsWith("Lorem") && it.endsWith("in the box.") })
    }

    @Test
    fun `a table of contents' dots become a right tab's leader, each entry a paragraph`() {
        val text = StringBuilder("BT /F1 10 Tf\n")
        val dots = ".".repeat(70)
        fun line(y: Int, s: String, page: String) = text.append("1 0 0 1 72 $y Tm ($s ${dots.drop(s.length * 2)} $page) Tj\n")
        line(700, "Introduction", "3"); line(686, "Methods and the tools used", "12"); line(672, "Appendix", "iv")
        text.append("1 0 0 1 72 640 Tm (Wait.... 10 minutes, then go on.) Tj\n")
        text.append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(text.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val xml = ZipFile(out).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val paras = Regex("<w:p>.*?</w:p>").findAll(xml).map { p ->
            Regex("<w:t[^>]*>([^<]*)</w:t>|<w:tab/>").findAll(p.value).joinToString("") { it.groupValues[1].ifEmpty { "|" } }.trim()
        }.filter { it.isNotEmpty() }.toList()
        for (entry in listOf("Introduction|3", "Methods and the tools used|12", "Appendix|iv")) assertTrue(paras.toString(), entry in paras)
        assertTrue(paras.toString(), "Wait.... 10 minutes, then go on." in paras)
        assertEquals(3, Regex("w:val=\"right\" w:leader=\"dot\"").findAll(xml).count())
    }

    @Test
    fun `a line starting with bold words goes on from the line before, a bold heading and a run-in one don't`() {
        val text = StringBuilder("BT\n")
        fun line(y: Int, vararg parts: Pair<String, String>) {
            text.append("1 0 0 1 72 $y Tm ")
            for ((font, s) in parts) text.append("/$font 10 Tf ($s) Tj ")
            text.append("\n")
        }
        val fill = "aaaa bbbb cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll mmmm nnnn oooo pppp qqqq rrrr"
        line(700, "F1" to "Who may use it and how: $fill who")
        line(688, "F2" to "may read and write it, all set in bold", "F1" to " here.")
        line(660, "F2" to "A Heading In Bold")
        line(648, "F1" to "Text under it, $fill ending.")
        line(636, "F2" to "Theorem 1.1: bold words", "F1" to " then a few.")
        text.append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(text.toString(), mapOf("F1" to "Helvetica", "F2" to "Helvetica-Bold")), out, ConvertFormat.DOCX)
        val xml = ZipFile(out).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val paras = Regex("<w:p>.*?</w:p>").findAll(xml).map { p -> Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] }.trim() }
            .filter { it.isNotEmpty() }.toList()
        assertTrue(paras.toString(), paras.any { it.startsWith("Who may use") && it.endsWith("in bold here.") })
        assertTrue(paras.toString(), "A Heading In Bold" in paras)
        assertTrue(paras.toString(), paras.any { it.startsWith("Text under it") && it.endsWith("ending.") })
        assertTrue(paras.toString(), "Theorem 1.1: bold words then a few." in paras)
    }

    @Test
    fun `two ruled tables one over the other, their rules down a little apart, keep their own columns`() {
        // The tables' rules down lie less than a point apart, the lower table's first: they
        // aren't one rule (the upper table's would be taken by the lower one's and its cells joined).
        val content = StringBuilder("0.5 w\n")
        val text = StringBuilder("BT /F1 10 Tf\n")
        fun table(name: String, top: Double, xs: List<Double>) {
            for (k in 0..1) content.append("72 ${top - k * 20} m 472 ${top - k * 20} l S\n")
            for (x in xs) content.append("$x $top m $x ${top - 20} l S\n")
            for (c in 0 until xs.size - 1) text.append("1 0 0 1 ${xs[c] + 3} ${top - 14} Tm ($name$c) Tj\n")
        }
        val upper = listOf(72.0, 172.0, 272.0, 372.0, 472.0)
        table("A", 700.0, upper)
        table("B", 660.0, upper.map { if (it in 100.0..400.0) it - 0.8 else it })
        content.append(text).append("ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(content.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val doc = DocxParser.parse(out)
        try {
            val tables = all(doc.pages[0].elements).filterIsInstance<HwpxElement.Table>()
            fun cellTexts(t: HwpxElement.Table) = t.cells.map { row -> row.map { c -> c?.let { texts(it.elements).joinToString(" ").trim() } ?: "" } }
            val got = tables.map { cellTexts(it) }
            assertEquals(got.toString(), listOf(listOf("A0", "A1", "A2", "A3")), got.single { t -> t.flatten().any { "A0" in it } })
            assertEquals(got.toString(), listOf(listOf("B0", "B1", "B2", "B3")), got.single { t -> t.flatten().any { "B0" in it } })
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `a table drawn as a box round each cell, the boxes apart, is one table`() {
        // An HTML table with cell spacing: a frame, and in it a box round each cell, 2.4 pt from the next.
        val content = StringBuilder("0.5 g\n")
        fun box(x0: Double, y0: Double, x1: Double, y1: Double) {
            content.append("$x0 ${y1 - 0.75} ${x1 - x0} 0.75 re f $x0 $y0 ${x1 - x0} 0.75 re f ")
            content.append("$x0 $y0 0.75 ${y1 - y0} re f ${x1 - 0.75} $y0 0.75 ${y1 - y0} re f\n")
        }
        val cols = listOf(72.0 to 160.0, 162.4 to 400.0, 402.4 to 540.0)
        val rows = (0 until 4).map { r -> (700.0 - r * 32.4).let { top -> top - 30 to top } }
        box(70.5, rows.last().first - 1.5, 541.9, rows.first().second + 1.5)
        for ((y0, y1) in rows) for ((x0, x1) in cols) box(x0, y0, x1, y1)
        content.append("0 g BT /F1 10 Tf\n")
        for ((r, row) in rows.withIndex()) for ((c, col) in cols.withIndex()) content.append("1 0 0 1 ${col.first + 4} ${row.second - 18} Tm (cell $r $c) Tj\n")
        // And a word in a box in a box in a box (a decorated initial), which is no table.
        for (k in 0..2) box(300.0 + k * 2.6, 300.0 + k * 2.6, 360.0 - k * 2.6, 360.0 - k * 2.6)
        content.append("1 0 0 1 318 326 Tm (Note) Tj ET")
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(content.toString(), mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val doc = DocxParser.parse(out)
        try {
            val tables = all(doc.pages[0].elements).filterIsInstance<HwpxElement.Table>().filter { it.rowHeightsHu.size > 1 }
            fun cellTexts(t: HwpxElement.Table) = t.cells.map { row -> row.map { c -> c?.let { texts(it.elements).joinToString(" ").trim() } ?: "" } }
            val table = tables.single { t -> cellTexts(t).flatten().any { "cell 0 0" in it } }
            assertEquals((0 until 4).map { r -> (0 until 3).map { c -> "cell $r $c" } }, cellTexts(table))
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `lines beside a drop cap stay lines, and a raised number is still a script`() {
        // A 44 pt initial beside three lines of 8 pt text (all within half the initial's size of its baseline),
        // and a footnote number raised beside 10 pt text.
        val content = "BT /F1 44 Tf 72 640 Td (I) Tj ET BT /F1 8 Tf " +
            "1 0 0 1 100 670 Tm (n all my life, I never saw so fine a sight) Tj " +
            "1 0 0 1 100 656 Tm (Nothing can equal the beauty of the swells) Tj " +
            "1 0 0 1 100 642 Tm (hollows, the green of the grass and the flowers) Tj ET " +
            "BT /F1 10 Tf 72 560 Td (A note follows here) Tj /F1 6 Tf 4 0 Td 0 4 Td (12) Tj ET"
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(content, mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val doc = DocxParser.parse(out)
        try {
            val text = texts(all(doc.pages[0].elements)).joinToString("\n")
            for (line in listOf("n all my life, I never saw so fine a sight", "Nothing can equal the beauty of the swells", "hollows, the green of the grass and the flowers"))
                assertTrue(text, line in text)
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `a list item's wrapped line and a narrow column's lines stay in their paragraphs`() {
        // "1." at 72, its text at 90, the item's second line under the text; then a wide paragraph
        // and, under it, a justified paragraph half as wide (a column of a two-column section).
        val content = "BT /F1 10 Tf " +
            "1 0 0 1 72 700 Tm (1.) Tj 1 0 0 1 90 700 Tm (First item text that is long enough to wrap onto the) Tj " +
            "1 0 0 1 90 688 Tm (next line under its text.) Tj " +
            "1 0 0 1 72 650 Tm (A wide paragraph whose lines run the whole width of the page from margin to margin ok) Tj " +
            "1 0 0 1 72 638 Tm (and end here.) Tj " +
            "1 0 0 1 72 610 Tm (narrow column words column words) Tj 1 0 0 1 72 598 Tm (column words narrow words column) Tj " +
            "1 0 0 1 72 586 Tm (words column narrow column words) Tj 1 0 0 1 72 574 Tm (and then stops.) Tj ET"
        val out = File.createTempFile("conv", ".docx").apply { deleteOnExit() }
        PdfConverter.convert(TestPdf.page(content, mapOf("F1" to "Helvetica")), out, ConvertFormat.DOCX)
        val doc = DocxParser.parse(out)
        try {
            val text = all(doc.pages[0].elements).filterIsInstance<HwpxElement.TextRun>().joinToString("|") { it.text }
            val paras = java.util.zip.ZipFile(out).use { z -> String(z.getInputStream(z.getEntry("word/document.xml")).readBytes()) }
                .split("<w:p>").map { p -> Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(p).joinToString("") { it.groupValues[1] } }
            assertTrue(paras.toString(), paras.any { "wrap onto the" in it && "under its text." in it })
            assertTrue(paras.toString(), paras.any { it.startsWith("narrow column") && "and then stops." in it })
        } finally {
            doc.resources?.close()
        }
    }

    @Test
    fun `an encrypted PDF converts like the plain one`() {
        val plain = DocxParser.parse(convert("sample.pdf", ConvertFormat.DOCX))
        val aes = DocxParser.parse(convert("sample_aes256.pdf", ConvertFormat.DOCX))
        try {
            assertEquals(texts(plain.pages.flatMap { it.elements }), texts(aes.pages.flatMap { it.elements }))
        } finally {
            plain.resources?.close(); aes.resources?.close()
        }
    }

    @Test
    fun `a PDF that needs a password, or isn't one, is refused`() {
        for (name in listOf("sample_locked.pdf")) {
            try {
                PdfConverter.convert(file(name), File.createTempFile("conv", ".docx").apply { deleteOnExit() }, ConvertFormat.DOCX)
                fail("converted $name")
            } catch (e: OfficeCanvasException) {
                assertTrue(e.message!!, "password" in e.message!!)
            }
        }
        val notPdf = File.createTempFile("conv", ".pdf").apply { deleteOnExit(); writeText("hello") }
        try {
            PdfConverter.convert(notPdf, File.createTempFile("conv", ".docx").apply { deleteOnExit() }, ConvertFormat.DOCX)
            fail("converted a text file")
        } catch (e: OfficeCanvasException) {
        }
    }
}
