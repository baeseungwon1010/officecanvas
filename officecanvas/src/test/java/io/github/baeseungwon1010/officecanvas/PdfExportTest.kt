package io.github.baeseungwon1010.officecanvas

import android.graphics.Paint
import io.github.baeseungwon1010.officecanvas.base.ByteBuilder
import io.github.baeseungwon1010.officecanvas.base.Pixels
import io.github.baeseungwon1010.officecanvas.pdf.PdfDocument
import io.github.baeseungwon1010.officecanvas.pdf.PdfPageReader
import io.github.baeseungwon1010.officecanvas.pdf.PdfWriter
import io.github.baeseungwon1010.officecanvas.util.PdfCanvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfExportTest {

    private fun resource(path: String) = File(javaClass.classLoader!!.getResource(path)!!.toURI())
    private val context get() = RuntimeEnvironment.getApplication()

    private fun pdfOf(path: String): Pair<OfficeDocument, ByteArray> {
        val doc = OfficeCanvas.open(context, resource(path))
        val out = ByteArrayOutputStream()
        assertEquals(doc.pageCount, doc.writePdf(out))
        return doc to out.toByteArray()
    }

    /** Each page's text as this library's own PDF reader reads it. */
    private fun textOf(pdf: ByteArray): List<String> {
        val doc = PdfDocument.open(pdf)
        val reader = PdfPageReader(doc)
        return doc.pages.map { p -> reader.read(p).chars.joinToString("") { it.text } }
    }

    @Test
    fun `every kind of document comes out a page for a page, its text readable`() {
        val expected = mapOf(
            "docx_samples/features.docx" to "Featuresample",
            "hwpx_samples/sample.hwpx" to "문서구조와줄위치",
            "hwp_samples/sample.hwp" to "문서구조와줄위치",
            "pptx_samples/sample_deck.pptx" to "샘플발표자료",
            "ppt_samples/sample_deck.ppt" to "샘플발표자료"
        )
        for ((path, phrase) in expected) {
            val (doc, bytes) = pdfOf(path)
            doc.use {
                val pdf = PdfDocument.open(bytes)
                assertEquals(path, doc.pageCount, pdf.pages.size)
                for ((i, p) in pdf.pages.withIndex()) {
                    assertEquals("$path page ${i + 1} width", doc.pageWidthPt(i).toDouble(), p.mediaBox[2] - p.mediaBox[0], 0.01)
                    assertEquals("$path page ${i + 1} height", doc.pageHeightPt(i).toDouble(), p.mediaBox[3] - p.mediaBox[1], 0.01)
                }
                val text = textOf(bytes).joinToString("").replace(" ", "")
                assertTrue("$path: $phrase in ${text.take(200)}", text.contains(phrase))
            }
        }
    }

    @Test
    fun `a ligature's letters each take their own room`() {
        // "ffi" is one glyph on screen, measured as one advance on the first "f".
        val (doc, bytes) = pdfOf("hwpx_samples/sample.hwpx")
        doc.close()
        val chars = PdfPageReader(PdfDocument.open(bytes)).read(PdfDocument.open(bytes).pages[0]).chars
        val at = (0..chars.size - 5).first { i -> (0 until 5).joinToString("") { chars[i + it].text } == "Offic" }
        for (k in at + 1 until at + 5) assertTrue("letter ${k - at} of Office overlaps the one before", chars[k].x - chars[k - 1].x > chars[k - 1].size * 0.15)
    }

    @Test
    fun `text sits where the canvas drew it`() {
        val out = ByteBuilder()
        val writer = PdfWriter(out)
        val page = writer.page(200.0, 100.0)
        val canvas = PdfCanvas(writer, page, 200f, 100f, 2f)
        canvas.translate(20f, 10f)
        canvas.scale(2f, 2f)
        canvas.drawText("Hi", 10f, 20f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f })
        page.end()
        writer.finish()
        val chars = PdfPageReader(PdfDocument.open(out.toByteArray())).read(PdfDocument.open(out.toByteArray()).pages[0]).chars
        assertEquals("Hi", chars.joinToString("") { it.text })
        assertEquals(40.0, chars[0].x, 0.5)
        assertEquals(24.0, chars[0].size, 0.1)
        // Baseline at y = 10 + 2 * 20 from the top.
        assertTrue("baseline near 50, glyph at ${chars[0].y}", abs(chars[0].y - 50.0) < 24.0)
    }

    @Test
    fun `a glyph and a picture drawn twice are written once`() {
        val out = ByteBuilder()
        val writer = PdfWriter(out)
        val a = writer.glyph("font", 'A'.code) { o -> o.moveTo(0.0, 0.0); o.lineTo(500.0, 700.0); o.lineTo(600.0, 0.0); 600.0 }
        val again = writer.glyph("font", 'A'.code) { error("made twice") }
        assertSame(a, again)
        val pixels = Pixels(40, 40, IntArray(1600) { if (it % 3 == 0) 0xFF0000FF.toInt() else -1 })
        val first = writer.image(pixels)
        assertEquals(first, writer.image(Pixels(40, 40, pixels.argb.copyOf())))
        val page = writer.page(100.0, 100.0)
        page.image(first, doubleArrayOf(10.0, 0.0, 0.0, -10.0, 0.0, 10.0))
        page.end()
        writer.finish()
        val text = out.toByteArray().decodeToString()
        assertEquals(1, Regex("/Subtype /Image").findAll(text).count())
        assertEquals(1, PdfDocument.open(out.toByteArray()).pages.size)
    }

    @Test
    fun `numbers are written short and exact`() {
        assertEquals("0", PdfWriter.fmt(0.0001, 2))
        assertEquals("-1.5", PdfWriter.fmt(-1.5, 3))
        assertEquals("12", PdfWriter.fmt(11.996, 2))
        assertEquals("0.05", PdfWriter.fmt(0.049, 2))
        assertEquals("0", PdfWriter.fmt(Double.NaN, 2))
    }

    @Test
    fun `toPdf writes the file whole`() {
        val dir = createTempDirectory()
        try {
            val out = File(dir, "deck.pdf")
            assertEquals(5, OfficeCanvas.toPdf(context, resource("pptx_samples/sample_deck.pptx"), out))
            assertTrue(out.readBytes().decodeToString(0, 8).startsWith("%PDF-1.4"))
            assertEquals(listOf("deck.pdf"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun createTempDirectory(): File = kotlin.io.path.createTempDirectory("pdfexport").toFile()
}
