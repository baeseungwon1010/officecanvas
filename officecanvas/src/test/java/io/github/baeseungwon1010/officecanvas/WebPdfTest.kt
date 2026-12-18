package io.github.baeseungwon1010.officecanvas

import io.github.baeseungwon1010.officecanvas.base.ArraySource
import io.github.baeseungwon1010.officecanvas.base.Bmp
import io.github.baeseungwon1010.officecanvas.base.ByteBuilder
import io.github.baeseungwon1010.officecanvas.base.Png
import io.github.baeseungwon1010.officecanvas.convert.DocConversion
import io.github.baeseungwon1010.officecanvas.draw.OfficeFace
import io.github.baeseungwon1010.officecanvas.draw.TextStyle
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxDoc
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxPage
import io.github.baeseungwon1010.officecanvas.metafile.WmfTest
import io.github.baeseungwon1010.officecanvas.pdf.DocumentPdf
import io.github.baeseungwon1010.officecanvas.pdf.GlyphSource
import io.github.baeseungwon1010.officecanvas.pdf.GlyphTrace
import io.github.baeseungwon1010.officecanvas.pdf.PdfDocument
import io.github.baeseungwon1010.officecanvas.pdf.PdfPageReader
import io.github.baeseungwon1010.officecanvas.pdf.PdfWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * The browser's way of writing PDFs, run on the JVM: pages drawn from common code onto PdfGfx,
 * text in glyphs traced from drawings of them (here drawn by AWT, in the browser by its canvas),
 * pictures decoded in common code.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebPdfTest {

    private fun resource(path: String) = File(javaClass.classLoader!!.getResource(path)!!.toURI())

    /** Text as the browser does it, with AWT's fonts: measured, and glyphs drawn large and traced. */
    private object AwtGlyphs : GlyphSource {
        private val frc = FontRenderContext(null, true, true)
        private fun font(style: TextStyle, size: Float): Font {
            val name = when (style.office) {
                OfficeFace.SERIF -> Font.SERIF; OfficeFace.MONO -> Font.MONOSPACED
                null -> if (style.serif) Font.SERIF else Font.SANS_SERIF
                else -> Font.SANS_SERIF
            }
            val flags = (if (style.bold) Font.BOLD else 0) or (if (style.italic) Font.ITALIC else 0)
            return Font(name, flags, 1).deriveFont(size)
        }
        override fun measure(text: String, style: TextStyle): Float =
            (font(style, 100f).getStringBounds(text, frc).width / 100.0 * style.size * style.scaleX + style.spacing * style.size * text.length).toFloat()
        override fun ascent(style: TextStyle) = -font(style, style.size).getLineMetrics("Hg", frc).ascent
        override fun descent(style: TextStyle) = font(style, style.size).getLineMetrics("Hg", frc).descent
        override fun face(style: TextStyle): Any = font(style, 1f)
        override fun outline(cp: Int, style: TextStyle, out: PdfWriter.Outline) {
            val r = draw(font(style, PX.toFloat()), String(Character.toChars(cp))) ?: return
            GlyphTrace.trace(r.alpha, r.w, r.h, r.ox, r.oy, PX.toDouble(), out)
        }
    }

    private class Raster(val alpha: ByteArray, val w: Int, val h: Int, val ox: Double, val oy: Double)

    /** [text] drawn antialiased in [font], black on transparency, in a box around its ink. */
    private companion object {
        const val PX = 320

        fun draw(font: Font, text: String): Raster? {
            val frc = FontRenderContext(null, true, true)
            val b = font.createGlyphVector(frc, text).visualBounds
            if (b.isEmpty) return null
            val pad = PX / 10
            val x0 = Math.floor(b.minX).toInt() - pad; val y0 = Math.floor(b.minY).toInt() - pad
            val w = Math.ceil(b.maxX).toInt() + pad - x0; val h = Math.ceil(b.maxY).toInt() + pad - y0
            val img = BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.color = java.awt.Color.WHITE // (gray coverage: white is ink)
            g.fill(font.createGlyphVector(frc, text).getOutline(-x0.toFloat(), -y0.toFloat()))
            g.dispose()
            val px = (img.raster.dataBuffer as java.awt.image.DataBufferByte).data
            return Raster(px.copyOf(), w, h, -x0.toDouble(), -y0.toDouble())
        }
    }

    @Test
    fun `a traced glyph keeps to the true outline`() {
        val font = Font(Font.SANS_SERIF, Font.PLAIN, 1).deriveFont(PX.toFloat())
        for (text in listOf("O", "g", "@", "가", "읽", "&")) {
            val r = draw(font, text)!!
            val traced = Path2D.Double(Path2D.WIND_NON_ZERO)
            var points = 0
            GlyphTrace.trace(r.alpha, r.w, r.h, r.ox, r.oy, PX.toDouble(), object : PdfWriter.Outline {
                override fun moveTo(x: Double, y: Double) { traced.moveTo(x, -y); points++ }
                override fun lineTo(x: Double, y: Double) { traced.lineTo(x, -y); points++ }
                override fun curveTo(x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double) = error("no curves")
                override fun close() = traced.closePath()
            })
            // Both in thousandths of an em, y down, compared filled at 1 px a unit.
            val truth = font.createGlyphVector(FontRenderContext(null, true, true), text).getOutline(0f, 0f)
                .let { AffineTransform.getScaleInstance(1000.0 / PX, 1000.0 / PX).createTransformedShape(it) }
            val box = truth.bounds.also { it.grow(20, 20) }
            fun fill(s: java.awt.Shape): BooleanArray {
                val img = BufferedImage(box.width, box.height, BufferedImage.TYPE_BYTE_GRAY)
                val g = img.createGraphics()
                g.translate(-box.x, -box.y); g.color = java.awt.Color.WHITE; g.fill(s); g.dispose()
                val d = (img.raster.dataBuffer as java.awt.image.DataBufferByte).data
                return BooleanArray(d.size) { (d[it].toInt() and 0xFF) >= 128 }
            }
            val a = fill(truth); val b = fill(traced)
            val ink = a.count { it }
            val off = a.indices.count { a[it] != b[it] }
            // (Off by less than a twentieth of a raster pixel along the whole edge.)
            assertTrue("$text: $off of $ink pixels differ", off < ink * 0.02)
            assertTrue("$text: $points points", points in 8..600)
        }
    }

    @Test
    fun `PNGs of every kind decode as ImageIO decodes them`() {
        val src = BufferedImage(37, 23, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 23) for (x in 0 until 37) src.setRGB(x, y, (((x * 7) and 0xFF) shl 24) or ((x * 6) shl 16) or ((y * 11) shl 8) or ((x + y) * 3))
        val kinds = listOf(
            BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_BYTE_GRAY,
            BufferedImage.TYPE_USHORT_GRAY, BufferedImage.TYPE_BYTE_BINARY, BufferedImage.TYPE_BYTE_INDEXED
        )
        for (kind in kinds) for (interlaced in listOf(false, true)) {
            val img = BufferedImage(37, 23, kind).also { it.createGraphics().apply { drawImage(src, 0, 0, null); dispose() } }
            val bytes = ByteArrayOutputStream().also { out ->
                val w = ImageIO.getImageWritersByFormatName("png").next()
                ImageIO.createImageOutputStream(out).use { ios ->
                    w.output = ios
                    val p = w.defaultWriteParam
                    if (interlaced) p.progressiveMode = ImageWriteParam.MODE_DEFAULT
                    w.write(null, IIOImage(img, null, null), p)
                }
            }.toByteArray()
            val ours = Png.decode(bytes, Long.MAX_VALUE)
            assertNotNull("kind $kind", ours)
            val theirs = ImageIO.read(bytes.inputStream())
            for (y in 0 until 23) for (x in 0 until 37) {
                val a = ours!!.argb[y * 37 + x]
                // (Java's getRGB takes gray as linear and converts it; PNG's gray is the sample as it is.)
                val b = if (theirs.raster.numBands == 1 && theirs.colorModel !is java.awt.image.IndexColorModel) {
                    val v = theirs.raster.getSample(x, y, 0).let { if (theirs.raster.sampleModel.getSampleSize(0) == 16) it shr 8 else it }
                    (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                } else theirs.getRGB(x, y)
                val close = (0 until 4).all { kotlin.math.abs(((a shr (it * 8)) and 0xFF) - ((b shr (it * 8)) and 0xFF)) <= 1 }
                assertTrue("kind $kind interlaced $interlaced at $x,$y: ${a.toUInt().toString(16)} vs ${b.toUInt().toString(16)}", close)
            }
        }
        assertEquals(null, Png.decode(byteArrayOf(1, 2, 3), 100))
    }

    @Test
    fun `BMPs and GIFs decode as ImageIO decodes them`() {
        val src = BufferedImage(37, 23, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 23) for (x in 0 until 37) src.setRGB(x, y, ((x * 6) shl 16) or ((y * 11) shl 8) or (if ((x / 4 + y / 3) % 2 == 0) 40 else 200))
        fun write(format: String, img: BufferedImage, compression: String? = null, interlaced: Boolean = false) = ByteArrayOutputStream().also { out ->
            val w = ImageIO.getImageWritersByFormatName(format).next()
            ImageIO.createImageOutputStream(out).use { ios ->
                w.output = ios
                val p = w.defaultWriteParam
                if (compression != null) { p.compressionMode = ImageWriteParam.MODE_EXPLICIT; p.compressionType = compression }
                if (interlaced) p.progressiveMode = ImageWriteParam.MODE_DEFAULT
                w.write(null, IIOImage(img, null, null), p)
            }
        }.toByteArray()
        fun of(kind: Int) = BufferedImage(37, 23, kind).also { it.createGraphics().apply { drawImage(src, 0, 0, null); dispose() } }
        val sixteen = java.awt.image.IndexColorModel(4, 16, ByteArray(16) { (it * 16).toByte() }, ByteArray(16) { (255 - it * 16).toByte() }, ByteArray(16) { (it * 8).toByte() })
        val four = BufferedImage(37, 23, BufferedImage.TYPE_BYTE_BINARY, sixteen).also { it.createGraphics().apply { drawImage(src, 0, 0, null); dispose() } }
        val cases = listOf(
            "bmp 24" to write("bmp", of(BufferedImage.TYPE_3BYTE_BGR)),
            "bmp 8" to write("bmp", of(BufferedImage.TYPE_BYTE_INDEXED)),
            "bmp 8 rle" to write("bmp", of(BufferedImage.TYPE_BYTE_INDEXED), "BI_RLE8"),
            "bmp 4" to write("bmp", four),
            // (Not RLE4: Java's writer pads its absolute runs out of step with the format, so readers disagree.)
            "bmp 1" to write("bmp", of(BufferedImage.TYPE_BYTE_BINARY)),
            "bmp 16 fields" to write("bmp", of(BufferedImage.TYPE_USHORT_565_RGB), "BI_BITFIELDS"),
            "bmp 32 fields" to write("bmp", of(BufferedImage.TYPE_INT_RGB), "BI_BITFIELDS"),
            "gif" to write("gif", of(BufferedImage.TYPE_BYTE_INDEXED)),
            "gif interlaced" to write("gif", of(BufferedImage.TYPE_BYTE_INDEXED), interlaced = true)
        )
        for ((name, bytes) in cases) {
            val ours = if (name.startsWith("gif")) Bmp.decodeGif(bytes, Long.MAX_VALUE) else Bmp.decode(bytes, Long.MAX_VALUE)
            assertNotNull(name, ours)
            val theirs = ImageIO.read(bytes.inputStream())
            for (y in 0 until 23) for (x in 0 until 37) {
                val a = ours!!.argb[y * 37 + x]; val b = theirs.getRGB(x, y)
                assertEquals("$name at $x,$y", b.toUInt().toString(16), a.toUInt().toString(16))
            }
        }
    }

    @Test
    fun `Word and Hangul documents come out a page for a page, their text readable`() {
        val expected = mapOf(
            "docx_samples/features.docx" to "Featuresample",
            "hwpx_samples/sample.hwpx" to "문서구조와줄위치",
            "hwp_samples/sample.hwp" to "문서구조와줄위치"
        )
        for ((path, phrase) in expected) {
            val out = ByteBuilder()
            val pages = DocConversion.read(ArraySource(resource(path).readBytes())).use { src ->
                val n = DocumentPdf.write(src.doc, src.picture, AwtGlyphs, out, 150, 1000)
                assertEquals(path, src.doc.pages.count { it.widthHu > 0 && it.heightHu > 0 }, n)
                src.doc.pages.filter { it.widthHu > 0 && it.heightHu > 0 }
            }
            val pdf = PdfDocument.open(out.toByteArray())
            assertEquals(path, pages.size, pdf.pages.size)
            for ((i, p) in pdf.pages.withIndex()) assertEquals("$path page ${i + 1}", pages[i].widthHu / 100.0, p.mediaBox[2] - p.mediaBox[0], 0.01)
            val reader = PdfPageReader(pdf)
            val text = pdf.pages.joinToString("") { p -> reader.read(p).chars.joinToString("") { it.text } }.replace(" ", "")
            assertTrue("$path: $phrase in ${text.take(200)}", text.contains(phrase))
        }
    }

    @Test
    fun `a Windows metafile on a page goes into the PDF as vectors`() {
        val wmf = WmfTest.redSquareWmf()
        val image = HwpxElement.ImageEl(2000, 2000, 10000, 10000, null, { wmf })
        val doc = HwpxDoc(listOf(HwpxPage(21000, 29700, listOf(image))))
        val out = ByteBuilder()
        assertEquals(1, DocumentPdf.write(doc, { it.bytes?.invoke() }, AwtGlyphs, out, 150, 10))
        val pdf = PdfDocument.open(out.toByteArray())
        val page = PdfPageReader(pdf).read(pdf.pages[0])
        assertTrue("no pictures: ${page.pictures.size}", page.pictures.none { !it.drawing })
        // The red square, inset by a tenth of the picture on each side: 80 of 100 units, 100 pt wide.
        val red = page.rects.filter { it.color and 0xFFFFFF == 0xFF0000 }
        assertEquals(1, red.size)
        assertEquals(80.0, red[0].w, 0.5)
        assertEquals(20.0 + 10.0, red[0].x, 0.5)
    }
}
