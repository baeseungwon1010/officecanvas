package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.ConvertFormat
import io.github.baeseungwon1010.officecanvas.DocumentConverter
import io.github.baeseungwon1010.officecanvas.OfficeCanvasException
import io.github.baeseungwon1010.officecanvas.base.ByteBuilder
import io.github.baeseungwon1010.officecanvas.base.MappedSource
import io.github.baeseungwon1010.officecanvas.hwpx.CharStyle
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxPage
import io.github.baeseungwon1010.officecanvas.hwpx.Span
import io.github.baeseungwon1010.officecanvas.hwpx.extentHu
import io.github.baeseungwon1010.officecanvas.hwpx.pageTexts
import io.github.baeseungwon1010.officecanvas.metafile.Metafile
import io.github.baeseungwon1010.officecanvas.metafile.WmfTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Word and Hangul documents converted into one another, and read back with this library's own
 * readers: the text all there and in order, page for page, lines rejoined with their spaces, a
 * table a page broke one table again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DocConversionTest {

    private fun sample(path: String) = File(javaClass.classLoader!!.getResource(path)!!.toURI())

    private val samples = listOf("docx_samples/sample.docx", "docx_samples/features.docx", "hwp_samples/sample.hwp", "hwp_samples/sample_hwpml.hwp", "hwpx_samples/sample.hwpx")

    private fun convert(src: File, format: ConvertFormat): File {
        val out = File.createTempFile("doc", "." + format.name.lowercase()).apply { deleteOnExit() }
        DocumentConverter.convert(src, out, format)
        return out
    }

    /** The document's pages' text, as this library reads it. */
    private fun texts(f: File): List<String> = DocConversion.read(MappedSource(f)).use { src -> src.doc.pages.map { pageTexts(it.elements).joinToString("") } }

    /** The text of each page's body, its header and footer left out (a converted file has them once, the page number a field). */
    private fun bodyTexts(f: File): List<String> = DocConversion.read(MappedSource(f)).use { src ->
        src.doc.pages.map { p -> pageTexts(p.elements.filter { e -> e.yHu + e.extentHu > 0 && (p.bodyHeightHu <= 0 || e.yHu < p.bodyHeightHu) }).joinToString("") }
    }

    private fun bodyText(f: File): String = bodyTexts(f).joinToString("")

    private fun norm(s: String) = s.filterNot { it.isWhitespace() || it == '￼' }

    /** How much of [a] is in [b] in order: the longest common subsequence over [a]'s length. */
    private fun inOrder(a: String, b: String): Double {
        if (a.isEmpty()) return 1.0
        var prev = IntArray(b.length + 1); var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            for (j in 1..b.length) cur[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1 else maxOf(prev[j], cur[j - 1])
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length].toDouble() / a.length
    }

    @Test
    fun `every sample converts into each format with its text in order`() {
        for (name in samples) for (format in ConvertFormat.values()) {
            val src = sample(name)
            val want = norm(bodyText(src))
            val out = convert(src, format)
            // (Read back with this library's readers: a .hwpx written here, saved without its lines, is laid out.)
            val got = norm(texts(out).joinToString(""))
            val score = inOrder(want, got)
            assertTrue("$name -> $format: ${"%.3f".format(score)} of the text in order", score >= 0.97)
        }
    }

    @Test
    fun `a page the document broke starts a page, and a Word file made from one keeps its pages`() {
        // sample.hwp breaks the page before its last heading; the pages before it only run on.
        for (format in ConvertFormat.values()) {
            val out = convert(sample("hwp_samples/sample.hwp"), format)
            assertTrue(format.name, bodyTexts(out).any { norm(it).startsWith(norm("3. 맺음말")) })
        }
        // Laid out by the same engine, a Word file's pages come out the same; made into a
        // Hangul file (saved without its lines, so laid out again when read), about the same.
        for (name in samples.filter { it.endsWith(".docx") }) {
            val pages = texts(sample(name)).size
            assertEquals(name, pages, texts(convert(sample(name), ConvertFormat.DOCX)).size)
            for (format in listOf(ConvertFormat.HWPX, ConvertFormat.HWP)) {
                val got = texts(convert(sample(name), format)).size
                assertTrue("$name -> $format: $got pages, not about $pages", got in pages - 1..pages + 1)
            }
        }
    }

    @Test
    fun `Hangul lines rejoin with the spaces they dropped, and a word broken between lines with none`() {
        // sample.hwpx breaks "시험하기 위 / 해 만든" inside a word and "위치와 / 페이지가" at a space.
        val docx = convert(sample("hwpx_samples/sample.hwpx"), ConvertFormat.DOCX)
        val xml = ZipFile(docx).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        val text = Regex("<w:t[^>]*>([^<]*)</w:t>").findAll(xml).joinToString("") { it.groupValues[1] }
        assertTrue(text, "시험하기 위해 만든" in text)
        assertTrue(text, "위치와 페이지가" in text)
    }

    @Test
    fun `a table a page broke comes out as one table`() {
        // A Word file with a table of 120 rows, which runs over three pages here.
        val rows = 120
        val cells = (0 until rows).flatMap { r -> (0 until 2).map { c -> ConvCell(r, c, 1, 1, listOf(ConvParagraph(listOf(ConvRun("row $r cell $c", "Arial", 10.0)))), top = ConvBorder(0.5, 0), bottom = ConvBorder(0.5, 0), left = ConvBorder(0.5, 0), right = ConvBorder(0.5, 0)) } }
        val page = ConvPage(595.0, 842.0, 72.0, 72.0, 72.0, 72.0, listOf(ConvTable(0.0, listOf(200.0, 200.0), List(rows) { 18.0 }, cells)))
        val out = ByteBuilder()
        DocxWriter(out, "Arial").apply { page(page); finish() }
        val src = File.createTempFile("long", ".docx").apply { deleteOnExit(); writeBytes(out.toByteArray()) }
        assertTrue(texts(src).size >= 3)
        val hwpx = convert(src, ConvertFormat.HWPX)
        val xml = ZipFile(hwpx).use { z -> z.getInputStream(z.getEntry("Contents/section0.xml")).readBytes().decodeToString() }
        assertEquals(1, Regex("<hp:tbl ").findAll(xml).count())
        assertEquals(rows, Regex("<hp:tr>").findAll(xml).count())
        val docx = convert(src, ConvertFormat.DOCX)
        val dxml = ZipFile(docx).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString() }
        assertEquals(1, Regex("<w:tbl>").findAll(dxml).count())
        assertEquals(rows, Regex("<w:tr>").findAll(dxml).count())
    }

    @Test
    fun `a line the text broke stays in its paragraph, broken there`() {
        val para = ConvParagraph(listOf(ConvRun("1. Opening\nthen the rest of it", "Arial", 11.0)))
        val out = ByteBuilder()
        DocxWriter(out, "Arial").apply { page(ConvPage(595.0, 842.0, 72.0, 72.0, 72.0, 72.0, listOf(para, ConvParagraph(listOf(ConvRun("Next", "Arial", 11.0)))))); finish() }
        val src = File.createTempFile("break", ".docx").apply { deleteOnExit(); writeBytes(out.toByteArray()) }
        fun xml(f: File, entry: String) = ZipFile(f).use { z -> z.getInputStream(z.getEntry(entry)).readBytes().decodeToString() }
        assertTrue(xml(src, "word/document.xml").let { "Opening</w:t><w:br/><w:t xml:space=\"preserve\">then" in it })
        val hwpx = convert(src, ConvertFormat.HWPX)
        assertTrue(Regex("<hp:t>1. Opening<hp:lineBreak/>then the rest of it</hp:t>").containsMatchIn(xml(hwpx, "Contents/section0.xml")))
        // Read back (laid out, as these save no lines) and written as Word again: one paragraph, broken in two lines.
        for (format in listOf(ConvertFormat.HWPX, ConvertFormat.HWP)) {
            val docx = convert(convert(src, format), ConvertFormat.DOCX)
            val paras = Regex("<w:p>.*?</w:p>").findAll(xml(docx, "word/document.xml")).map { it.value }.filter { "Opening" in it || "Next" in it }.toList()
            assertEquals(format.name, 2, paras.size)
            assertTrue(format.name, "<w:br/>" in paras[0] && "then the rest of it" in paras[0])
        }
    }

    @Test
    fun `a PDF goes through the PDF converter, and anything else is refused`() {
        val pdf = sample("pdf_samples/sample.pdf")
        assertEquals(3, DocumentConverter.convert(pdf, File.createTempFile("pdf", ".docx").apply { deleteOnExit() }, ConvertFormat.DOCX))
        val junk = File.createTempFile("junk", ".docx").apply { deleteOnExit(); writeBytes(ByteArray(4000) { (it * 7).toByte() }) }
        try { convert(junk, ConvertFormat.HWP); fail("converted junk") } catch (e: OfficeCanvasException) { }
        val ppt = sample("pptx_samples/sample_deck.pptx")
        try { convert(ppt, ConvertFormat.DOCX); fail("converted a deck") } catch (e: OfficeCanvasException) { }
    }

    @Test
    fun `a header first met on a later page is written, and the body starts where the source's did`() {
        // A cover page without a header, then pages with one, 40 pt from the paper's top
        // over a body 72 pt from it.
        val header = listOf(ConvParagraph(listOf(ConvRun("Running head", "Arial", 9.0))))
        fun page(n: Int, withHeader: Boolean) = ConvPage(595.0, 842.0, 72.0, 72.0, 72.0, 72.0,
            listOf(ConvParagraph(listOf(ConvRun("Page $n body", "Arial", 11.0)))),
            header = if (withHeader) header else emptyList(), headerTop = if (withHeader) 40.0 else 0.0)
        for (format in listOf(ConvertFormat.HWPX, ConvertFormat.HWP)) {
            val out = ByteBuilder()
            val sink = if (format == ConvertFormat.HWPX) HwpxWriter(out, "Arial") else HwpWriter(out, "Arial")
            sink.apply { page(page(1, false)); page(page(2, true)); page(page(3, true)); finish() }
            val f = File.createTempFile("head", "." + format.name.lowercase()).apply { deleteOnExit(); writeBytes(out.toByteArray()) }
            DocConversion.read(MappedSource(f)).use { src ->
                val pages = src.doc.pages
                assertEquals(format.name, 3, pages.size)
                for (p in pages) assertEquals(format.name, 7200L, p.bodyYHu)
                // (The section's header shows from its first page here.)
                assertTrue(format.name, pageTexts(pages[2].elements).any { "Running head" in it })
                assertEquals(format.name, "Page 3 body", pageTexts(pages[2].elements.filter { it.yHu >= 0 }).joinToString("").trim())
            }
        }
    }

    @Test
    fun `a title page keeps its header and footer off, and numbering that starts over goes on doing so`() {
        // features.docx: a title page with its own header and no footer, then a section numbered from 10.
        fun bands(p: HwpxPage) = pageTexts(p.elements.filter { e -> e.yHu + e.extentHu <= 0 || p.bodyHeightHu > 0 && e.yHu >= p.bodyHeightHu }).joinToString("|")
        for (format in ConvertFormat.values()) {
            val out = convert(sample("docx_samples/features.docx"), format)
            DocConversion.read(MappedSource(out)).use { src ->
                val pages = src.doc.pages
                assertEquals(format.name, 2, pages.size)
                assertEquals(format.name, "", bands(pages[0]).trim())
                assertTrue(format.name + ": " + bands(pages[1]), "Default header" in bands(pages[1]) && "Page 10" in bands(pages[1]))
                assertEquals(format.name, 10, pages[1].pageNumber)
            }
        }
    }

    @Test
    fun `a Windows metafile goes over as itself`() {
        // The sample with its one picture swapped for a WMF.
        val src = File.createTempFile("wmf", ".hwpx").apply { deleteOnExit() }
        ZipFile(sample("hwpx_samples/sample.hwpx")).use { zip ->
            ZipOutputStream(src.outputStream()).use { out ->
                for (e in zip.entries()) {
                    out.putNextEntry(ZipEntry(e.name))
                    out.write(if (e.name == "BinData/image1.png") WmfTest.redSquareWmf() else zip.getInputStream(e).readBytes())
                    out.closeEntry()
                }
            }
        }
        ZipFile(convert(src, ConvertFormat.DOCX)).use { zip ->
            val types = zip.getInputStream(zip.getEntry("[Content_Types].xml")).readBytes().decodeToString()
            assertTrue(types, types.contains("<Default Extension=\"wmf\" ContentType=\"image/x-wmf\"/>"))
        }
        for (format in ConvertFormat.entries) {
            DocConversion.read(MappedSource(convert(src, format))).use { out ->
                val images = out.doc.pages.flatMap { it.elements }.filterIsInstance<HwpxElement.ImageEl>()
                assertTrue(format.name, images.any { img -> out.picture(img)?.let { Metafile.isPlaceableWmf(it) } == true })
            }
        }
    }

    @Test
    fun `a page number on an empty footer area is the footer's`() {
        // The sample with no room for its footer: its page number sits across the body's bottom edge.
        val src = File.createTempFile("nofooter", ".hwpx").apply { deleteOnExit() }
        ZipFile(sample("hwpx_samples/sample.hwpx")).use { zip ->
            ZipOutputStream(src.outputStream()).use { out ->
                for (e in zip.entries()) {
                    out.putNextEntry(ZipEntry(e.name))
                    val bytes = zip.getInputStream(e).readBytes()
                    out.write(if (e.name == "Contents/section0.xml") bytes.decodeToString().replace("footer=\"4252\"", "footer=\"0\"").encodeToByteArray() else bytes)
                    out.closeEntry()
                }
            }
        }
        ZipFile(convert(src, ConvertFormat.DOCX)).use { zip ->
            val footers = zip.entries().toList().filter { it.name.startsWith("word/footer") }
            assertTrue("a footer", footers.isNotEmpty())
            assertTrue("with the page number", footers.any { zip.getInputStream(it).readBytes().decodeToString().contains("PAGE") })
            val body = zip.getInputStream(zip.getEntry("word/document.xml")).readBytes().decodeToString()
            assertTrue("not in the body", !Regex("<w:t[^>]*>- 1 -</w:t>").containsMatchIn(body))
        }
    }

    @Test
    fun `parts placed on the page are read top to bottom, columns in their order`() {
        fun line(x: Long, y: Long, text: String) = HwpxElement.TextRun(x, y, 20000, 1000, listOf(Span(text, CharStyle())))
        fun box(y: Long) = HwpxElement.ImageEl(0, y, 40000, 5000, null)
        // A form made the other way up: a box at the bottom first, the title above it last.
        val box = box(8000); val title = line(0, 1000, "title")
        assertEquals(listOf(title, box), DocConversion.readingOrder(listOf(box, title)))
        // Two columns: the second's lines are higher than the first's last, but beside it.
        val columns = listOf(line(0, 0, "a"), line(0, 1500, "b"), line(25000, 0, "c"), line(25000, 1500, "d"))
        assertEquals(columns, DocConversion.readingOrder(columns))
    }
}
