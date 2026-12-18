package io.github.baeseungwon1010.officecanvas.pdf

import io.github.baeseungwon1010.officecanvas.base.ByteBuilder
import io.github.baeseungwon1010.officecanvas.base.ByteSink
import io.github.baeseungwon1010.officecanvas.base.Deflate
import io.github.baeseungwon1010.officecanvas.base.Pixels
import io.github.baeseungwon1010.officecanvas.base.encodeJpeg
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Writes a PDF a page at a time into [out]: filled paths, clips, pictures and text.
 *
 * Text is set in Type 3 fonts whose glyphs are the outlines the caller hands over (taken from
 * whatever font drew them, fallback fonts included), each with its character in a ToUnicode map,
 * so the text can be searched and copied without the PDF needing the font files themselves.
 * Pictures and glyph outlines go out as soon as they are made and each page when it ends, so a
 * long document is never held whole; only the fonts' tables wait for [finish].
 *
 * Page content is in points with the origin at the page's top left and y growing down, as the
 * renderers draw; the page's own matrix turns that over.
 */
internal class PdfWriter(private val out: ByteSink) {

    private var pos = 0L
    /** Each object's offset by number - 1; -1 while it is reserved but not written. */
    private val offsets = ArrayList<Long>()
    private val catalog: Int
    private val pageTree: Int
    private val pageRefs = ArrayList<Int>()
    private val fonts = ArrayList<Type3Font>()
    private val fontsByKey = HashMap<Any, MutableList<Int>>()
    private val glyphs = HashMap<Any, HashMap<Int, Glyph>>()
    private val alphas = HashMap<Int, Int>()
    private var finished = false

    /** A glyph in one of the writer's fonts: [width] in thousandths of an em. */
    class Glyph internal constructor(internal val font: Int, internal val code: Int, val width: Double)

    /** Where a glyph's outline is drawn: thousandths of an em, y up, the origin on the baseline. */
    interface Outline {
        fun moveTo(x: Double, y: Double)
        fun lineTo(x: Double, y: Double)
        fun curveTo(x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double)
        fun close()
    }

    /** A page's graphics state as saved: fill color, opacity, line ends and dashes. */
    private class PageState(val color: Long, val alpha: Int, val roundCap: Boolean, val dashes: String)

    private class Type3Font(val obj: Int, val name: String) {
        val procs = ArrayList<Int>()
        val widths = ArrayList<Double>()
        val chars = ArrayList<Int>()
        var x0 = 0.0; var y0 = 0.0; var x1 = 0.0; var y1 = 0.0
    }

    init {
        write(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x34, 0x0A, 0x25, 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 0x0A))
        catalog = reserve()
        pageTree = reserve()
    }

    val pageCount: Int get() = pageRefs.size

    /** Starts a [widthPt] x [heightPt] page; [Page.end] writes it. */
    fun page(widthPt: Double, heightPt: Double): Page {
        check(!finished) { "the PDF is finished" }
        return Page(widthPt, heightPt)
    }

    /**
     * The glyph for [codePoint] in the font [key] stands for, made the first time it is asked
     * for: [outline] draws it (nothing for a space) and returns its advance width.
     */
    fun glyph(key: Any, codePoint: Int, outline: (Outline) -> Double): Glyph {
        val known = glyphs.getOrPut(key) { HashMap() }
        known[codePoint]?.let { return it }
        val list = fontsByKey.getOrPut(key) { ArrayList() }
        val fontIndex = list.lastOrNull()?.takeIf { fonts[it].procs.size < 255 } ?: run {
            fonts += Type3Font(reserve(), "F${fonts.size + 1}")
            list += fonts.size - 1
            fonts.size - 1
        }
        val font = fonts[fontIndex]
        val path = ByteBuilder(256)
        var bx0 = Double.MAX_VALUE; var by0 = Double.MAX_VALUE; var bx1 = -Double.MAX_VALUE; var by1 = -Double.MAX_VALUE
        fun pt(x: Double, y: Double) {
            num(path, x, 1); path.write(' '.code); num(path, y, 1); path.write(' '.code)
            if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y
        }
        var drawn = false
        val width = outline(object : Outline {
            override fun moveTo(x: Double, y: Double) { pt(x, y); ascii(path, "m\n"); drawn = true }
            override fun lineTo(x: Double, y: Double) { pt(x, y); ascii(path, "l\n") }
            override fun curveTo(x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double) {
                pt(x1, y1); pt(x2, y2); pt(x3, y3); ascii(path, "c\n")
            }
            override fun close() = ascii(path, "h\n")
        }).let { if (it.isFinite()) it else 0.0 }
        val proc = ByteBuilder(path.size + 64)
        num(proc, width, 1)
        if (drawn && bx0 <= bx1) {
            ascii(proc, " 0 "); num(proc, bx0, 1); proc.write(' '.code); num(proc, by0, 1); proc.write(' '.code)
            num(proc, bx1, 1); proc.write(' '.code); num(proc, by1, 1); ascii(proc, " d1\n")
            path.writeTo(proc)
            ascii(proc, "f\n")
            if (font.procs.isEmpty() && font.x0 == 0.0 && font.x1 == 0.0) { font.x0 = bx0; font.y0 = by0; font.x1 = bx1; font.y1 = by1 } else {
                if (bx0 < font.x0) font.x0 = bx0; if (by0 < font.y0) font.y0 = by0
                if (bx1 > font.x1) font.x1 = bx1; if (by1 > font.y1) font.y1 = by1
            }
        } else ascii(proc, " 0 0 0 0 0 d1\n")
        val obj = reserve()
        stream(obj, "", proc.toByteArray(), compress = proc.size > 200)
        font.procs += obj
        font.widths += width
        font.chars += codePoint
        return Glyph(fontIndex, font.procs.size, width).also { known[codePoint] = it }
    }

    /**
     * [p] as a picture, written once however often pages draw it: as a JPEG when it looks like a
     * photograph, otherwise compressed losslessly, and its transparency as a soft mask.
     */
    fun image(p: Pixels): Int {
        check(!finished) { "the PDF is finished" }
        val w = p.width; val h = p.height
        // The same picture drawn again (a logo on every slide, decoded afresh each time) is the same object.
        val key = ImageKey(w, h, hash(p.argb))
        images[key]?.let { return it }
        var alpha = false
        for (c in p.argb) if (c ushr 24 != 0xFF) { alpha = true; break }
        val smask = if (alpha) {
            val a = ByteArray(w * h) { (p.argb[it] ushr 24).toByte() }
            reserve().also {
                rawStream(it, "/Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace /DeviceGray /BitsPerComponent 8" +
                    " /Filter /FlateDecode /DecodeParms << /Predictor 15 /Colors 1 /Columns $w >>", Deflate.deflate(predict(a, w, h, 1), zlib = true))
            }
        } else 0
        val obj = reserve()
        val dict = "/Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace /DeviceRGB /BitsPerComponent 8" +
            (if (smask != 0) " /SMask $smask 0 R" else "")
        val photo = photographic(p)
        var jpeg = if (photo) encodeJpeg(opaque(p, alpha)) else null
        if (jpeg != null) stream(obj, "$dict /Filter /DCTDecode", jpeg, compress = false)
        else {
            val rgb = ByteArray(w * h * 3)
            var o = 0
            for (c in p.argb) { rgb[o] = (c shr 16).toByte(); rgb[o + 1] = (c shr 8).toByte(); rgb[o + 2] = c.toByte(); o += 3 }
            val flate = Deflate.deflate(predict(rgb, w, h, 3), zlib = true)
            // A screenshot or a smooth drawing that doesn't compress well (over 1.5 bits a pixel): a JPEG if it is far smaller.
            if (!photo && flate.size.toLong() * 16 > w.toLong() * h * 3) jpeg = encodeJpeg(opaque(p, alpha))?.takeIf { it.size * 3 < flate.size }
            if (jpeg != null) stream(obj, "$dict /Filter /DCTDecode", jpeg, compress = false)
            else rawStream(obj, "$dict /Filter /FlateDecode /DecodeParms << /Predictor 15 /Colors 3 /Columns $w >>", flate)
        }
        images[key] = obj
        return obj
    }

    /**
     * The JPEG file [data] as a picture, written as it is, or null when it is not one every reader
     * shows: 8-bit baseline or progressive Huffman, gray or color (CMYK and arithmetic coding
     * need care some readers lack). [JpegInfo.of] reads its size.
     */
    fun jpeg(data: ByteArray): Int? {
        check(!finished) { "the PDF is finished" }
        val info = JpegInfo.of(data) ?: return null
        if (info.components != 1 && info.components != 3) return null
        val key = ImageKey(info.width, -info.height, hash(data))
        images[key]?.let { return it }
        val obj = reserve()
        val space = if (info.components == 1) "/DeviceGray" else "/DeviceRGB"
        rawStream(obj, "/Type /XObject /Subtype /Image /Width ${info.width} /Height ${info.height} /ColorSpace $space /BitsPerComponent 8 /Filter /DCTDecode", data)
        images[key] = obj
        return obj
    }

    /** A JPEG's size and color components, from its frame header. */
    class JpegInfo(val width: Int, val height: Int, val components: Int) {
        companion object {
            fun of(d: ByteArray): JpegInfo? {
                if (d.size < 4 || d[0] != 0xFF.toByte() || d[1] != 0xD8.toByte()) return null
                var i = 2
                while (i + 4 <= d.size) {
                    if (d[i] != 0xFF.toByte()) return null
                    val m = d[i + 1].toInt() and 0xFF
                    if (m == 0xFF) { i++; continue }
                    if (m == 0xD8 || m in 0xD0..0xD7 || m == 0x01) { i += 2; continue }
                    if (m == 0xD9 || m == 0xDA) return null
                    val len = ((d[i + 2].toInt() and 0xFF) shl 8) or (d[i + 3].toInt() and 0xFF)
                    if (len < 2) return null
                    if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                        // Only baseline, extended and progressive Huffman frames.
                        if (m != 0xC0 && m != 0xC1 && m != 0xC2) return null
                        if (i + 10 > d.size || d[i + 4].toInt() != 8) return null
                        val h = ((d[i + 5].toInt() and 0xFF) shl 8) or (d[i + 6].toInt() and 0xFF)
                        val w = ((d[i + 7].toInt() and 0xFF) shl 8) or (d[i + 8].toInt() and 0xFF)
                        val c = d[i + 9].toInt() and 0xFF
                        return if (w > 0 && h > 0) JpegInfo(w, h, c) else null
                    }
                    i += 2 + len
                }
                return null
            }
        }
    }

    private data class ImageKey(val w: Int, val h: Int, val hash: Long)
    private val images = HashMap<ImageKey, Int>()

    /** Ends the document: the fonts, the page tree, the catalog and the cross-reference table. */
    fun finish() {
        check(!finished) { "the PDF is finished" }
        finished = true
        for (f in fonts) {
            val n = f.procs.size
            val toUnicode = reserve()
            val cmap = StringBuilder()
            cmap.append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n")
            cmap.append("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n")
            cmap.append("/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n1 begincodespacerange\n<00> <FF>\nendcodespacerange\n")
            var i = 0
            while (i < n) {
                val k = minOf(100, n - i)
                cmap.append(k).append(" beginbfchar\n")
                for (j in i until i + k) cmap.append('<').append(hex2(j + 1)).append("> <").append(utf16Hex(f.chars[j])).append(">\n")
                cmap.append("endbfchar\n")
                i += k
            }
            cmap.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
            stream(toUnicode, "", cmap.toString().encodeToByteArray(), compress = true)
            val d = StringBuilder()
            d.append("<< /Type /Font /Subtype /Type3 /FontBBox [")
            d.append(fmt(f.x0, 1)).append(' ').append(fmt(f.y0, 1)).append(' ').append(fmt(f.x1, 1)).append(' ').append(fmt(f.y1, 1))
            d.append("] /FontMatrix [0.001 0 0 0.001 0 0] /CharProcs <<")
            for (j in 0 until n) d.append(" /g").append(j + 1).append(' ').append(f.procs[j]).append(" 0 R")
            d.append(" >> /Encoding << /Type /Encoding /Differences [1")
            for (j in 0 until n) d.append(" /g").append(j + 1)
            d.append("] >> /FirstChar 1 /LastChar ").append(n).append(" /Widths [")
            for (j in 0 until n) { if (j > 0) d.append(' '); d.append(fmt(f.widths[j], 1)) }
            d.append("] /Resources << >> /ToUnicode ").append(toUnicode).append(" 0 R >>")
            obj(f.obj, d.toString())
        }
        obj(pageTree, "<< /Type /Pages /Kids [" + pageRefs.joinToString(" ") { "$it 0 R" } + "] /Count ${pageRefs.size} >>")
        obj(catalog, "<< /Type /Catalog /Pages $pageTree 0 R >>")
        val xref = pos
        val x = StringBuilder()
        x.append("xref\n0 ").append(offsets.size + 1).append("\n0000000000 65535 f \n")
        for (o in offsets) {
            check(o >= 0) { "an object was never written" }
            val s = o.toString()
            repeat(10 - s.length) { x.append('0') }
            x.append(s).append(" 00000 n \n")
        }
        x.append("trailer\n<< /Size ").append(offsets.size + 1).append(" /Root ").append(catalog).append(" 0 R >>\nstartxref\n")
        x.append(xref).append("\n%%EOF\n")
        write(x.toString().encodeToByteArray())
    }

    /**
     * A page being drawn. Paths are built with [moveTo] .. [closePath] and then filled or made the
     * clip; [save] and [restore] bracket a clip as the canvas's own save and restore do.
     */
    inner class Page internal constructor(private val width: Double, private val height: Double) {
        private val content = ByteBuilder(8192)
        private val fontsUsed = LinkedHashSet<Int>()
        private val imagesUsed = LinkedHashSet<Int>()
        private val alphasUsed = LinkedHashSet<Int>()
        private var color = -1L
        private var alpha = 255
        /** Line ends round, and the dash pattern ("" solid) last set. */
        private var roundCap = false
        private var dashes = ""
        private val stack = ArrayList<PageState>()
        private var ended = false

        init {
            ascii(content, "1 0 0 -1 0 "); num(content, height, 3); ascii(content, " cm\n")
        }

        fun save() { stack += PageState(color, alpha, roundCap, dashes); ascii(content, "q\n") }

        fun restore() {
            if (stack.isEmpty()) return
            val s = stack.removeAt(stack.size - 1)
            color = s.color; alpha = s.alpha; roundCap = s.roundCap; dashes = s.dashes
            ascii(content, "Q\n")
        }

        fun moveTo(x: Double, y: Double) { xy(x, y); ascii(content, "m\n") }
        fun lineTo(x: Double, y: Double) { xy(x, y); ascii(content, "l\n") }
        fun curveTo(x1: Double, y1: Double, x2: Double, y2: Double, x3: Double, y3: Double) {
            xy(x1, y1); xy(x2, y2); xy(x3, y3); ascii(content, "c\n")
        }
        fun closePath() = ascii(content, "h\n")

        /** Fills the path built with [argb] (its alpha as the fill's opacity). */
        fun fill(argb: Int, evenOdd: Boolean) {
            paint(argb)
            ascii(content, if (evenOdd) "f*\n" else "f\n")
        }

        /**
         * Strokes the path built in [argb], [width] wide, with mitered (or [round]) corners, square (or [roundEnds])
         * ends, solid or in [dash] lengths.
         */
        fun stroke(argb: Int, width: Double, round: Boolean = false, roundEnds: Boolean = false, dash: DoubleArray? = null) {
            setAlpha(argb ushr 24)
            if (roundEnds != roundCap) { roundCap = roundEnds; ascii(content, if (roundEnds) "1 J " else "0 J ") }
            val d = dash?.joinToString(" ", "[", "] 0 d ") { fmt(it, 3) }.orEmpty()
            if (d != dashes) { dashes = d; ascii(content, d.ifEmpty { "[] 0 d " }) }
            num(content, ((argb shr 16) and 0xFF) / 255.0, 3); content.write(' '.code)
            num(content, ((argb shr 8) and 0xFF) / 255.0, 3); content.write(' '.code)
            num(content, (argb and 0xFF) / 255.0, 3); ascii(content, " RG ")
            num(content, width, 3); ascii(content, if (round) " w 1 j S\n" else " w 0 j S\n")
        }

        /** Makes the path built the clip, within the one already set. */
        fun clip(evenOdd: Boolean) = ascii(content, if (evenOdd) "W* n\n" else "W n\n")

        /** Draws picture [image] (from [PdfWriter.image]) through [m], which maps the unit square onto the page with its first row at v = 1. */
        fun image(image: Int, m: DoubleArray, opacity: Int = 255) {
            imagesUsed += image
            setAlpha(opacity)
            ascii(content, "q ")
            matrix(m)
            ascii(content, " cm /I$image Do Q\n")
        }

        /**
         * Sets [glyphs] in [argb] along the baseline of text matrix [m] (a text space of one em
         * per unit, y up), each advancing by its [advances] entry in ems.
         */
        fun text(m: DoubleArray, glyphs: List<Glyph>, advances: DoubleArray, argb: Int) {
            if (glyphs.isEmpty()) return
            paint(argb)
            ascii(content, "BT ")
            var font = -1
            var open = false
            var pending = 0.0
            for ((i, g) in glyphs.withIndex()) {
                if (g.font != font) {
                    if (open) { adjust(pending); ascii(content, "] TJ ") }
                    pending = 0.0
                    font = g.font
                    fontsUsed += font
                    ascii(content, "/${fonts[font].name} 1 Tf ")
                    if (i == 0) { matrix(m); ascii(content, " Tm ") }
                    content.write('['.code)
                    open = true
                }
                adjust(pending)
                content.write('<'.code); ascii(content, hex2(g.code)); content.write('>'.code)
                pending = g.width - advances[i] * 1000.0
            }
            adjust(pending)
            ascii(content, "] TJ ET\n")
        }

        private fun adjust(t: Double) {
            if (abs(t) >= 0.5) { content.write(' '.code); num(content, t, 1); content.write(' '.code) }
        }

        /** Writes the page: its content stream and its dictionary. */
        fun end() {
            check(!ended) { "the page has ended" }
            ended = true
            while (stack.isNotEmpty()) restore()
            val stream = reserve()
            this@PdfWriter.stream(stream, "", content.toByteArray(), compress = true)
            val page = reserve()
            val r = StringBuilder("<<")
            if (fontsUsed.isNotEmpty()) r.append(" /Font <<").also { for (f in fontsUsed) r.append(" /").append(fonts[f].name).append(' ').append(fonts[f].obj).append(" 0 R") }.append(" >>")
            if (imagesUsed.isNotEmpty()) r.append(" /XObject <<").also { for (i in imagesUsed) r.append(" /I").append(i).append(' ').append(i).append(" 0 R") }.append(" >>")
            if (alphasUsed.isNotEmpty()) r.append(" /ExtGState <<").also { for (a in alphasUsed) r.append(" /A").append(a).append(' ').append(alphaState(a)).append(" 0 R") }.append(" >>")
            r.append(" >>")
            obj(page, "<< /Type /Page /Parent $pageTree 0 R /MediaBox [0 0 ${fmt(width, 3)} ${fmt(height, 3)}] /Resources $r /Contents $stream 0 R >>")
            pageRefs += page
        }

        private fun paint(argb: Int) {
            val rgb = (argb and 0xFFFFFF).toLong()
            if (rgb != color) {
                color = rgb
                num(content, ((argb shr 16) and 0xFF) / 255.0, 3); content.write(' '.code)
                num(content, ((argb shr 8) and 0xFF) / 255.0, 3); content.write(' '.code)
                num(content, (argb and 0xFF) / 255.0, 3); ascii(content, " rg\n")
            }
            setAlpha(argb ushr 24)
        }

        private fun setAlpha(a: Int) {
            if (a == alpha) return
            alpha = a
            alphasUsed += a
            ascii(content, "/A$a gs\n")
        }

        private fun xy(x: Double, y: Double) { num(content, x, 2); content.write(' '.code); num(content, y, 2); content.write(' '.code) }

        private fun matrix(m: DoubleArray) {
            for (i in 0 until 6) { if (i > 0) content.write(' '.code); num(content, m[i], if (i < 4) 5 else 3) }
        }
    }

    private fun alphaState(a: Int): Int = alphas.getOrPut(a) {
        reserve().also { obj(it, "<< /Type /ExtGState /ca ${fmt(a / 255.0, 4)} /CA ${fmt(a / 255.0, 4)} >>") }
    }

    private fun reserve(): Int { offsets += -1L; return offsets.size }

    private fun obj(n: Int, body: String) {
        offsets[n - 1] = pos
        write("$n 0 obj\n$body\nendobj\n".encodeToByteArray())
    }

    private fun stream(n: Int, dict: String, data: ByteArray, compress: Boolean) {
        val bytes = if (compress) Deflate.deflate(data, zlib = true) else data
        offsets[n - 1] = pos
        val filter = if (compress) " /Filter /FlateDecode" else ""
        write("$n 0 obj\n<< $dict$filter /Length ${bytes.size} >>\nstream\n".replace("<<  ", "<< ").encodeToByteArray())
        write(bytes)
        write("\nendstream\nendobj\n".encodeToByteArray())
    }

    private fun rawStream(n: Int, dict: String, bytes: ByteArray) {
        offsets[n - 1] = pos
        write("$n 0 obj\n<< $dict /Length ${bytes.size} >>\nstream\n".encodeToByteArray())
        write(bytes)
        write("\nendstream\nendobj\n".encodeToByteArray())
    }

    private fun write(b: ByteArray) { out.write(b, 0, b.size); pos += b.size }

    companion object {
        /** Whether [p] looks like a photograph (many colors), which JPEG keeps small; drawings and text keep their edges losslessly. */
        private fun photographic(p: Pixels): Boolean {
            val n = p.argb.size
            if (p.width < 32 || p.height < 32) return false
            val seen = HashSet<Int>()
            val step = maxOf(1, n / 4096)
            var i = 0
            while (i < n) { seen += p.argb[i] or (0xFF shl 24); if (seen.size > 512) return true; i += step }
            return false
        }

        /** [p] with its transparent pixels over white, for a JPEG that has no alpha. */
        private fun opaque(p: Pixels, alpha: Boolean): Pixels {
            if (!alpha) return p
            return Pixels(p.width, p.height, IntArray(p.argb.size) { p.argb[it] or (0xFF shl 24) })
        }

        private fun hash(a: ByteArray): Long {
            var h = -0x340d631b7bdddcdbL
            for (v in a) { h = (h xor (v.toLong() and 0xFF)) * 0x100000001b3L }
            return h
        }

        /**
         * [data] ([w] x [h] samples of [n] bytes) as PNG rows, each led by the filter that leaves
         * the smallest differences (the usual heuristic): drawings and screenshots deflate to a
         * fraction of their plain rows.
         */
        internal fun predict(data: ByteArray, w: Int, h: Int, n: Int): ByteArray {
            val row = w * n
            val out = ByteArray((row + 1) * h)
            val trial = Array(5) { ByteArray(row) }
            val zero = ByteArray(row)
            val cur = ByteArray(row)
            var prev = zero
            for (y in 0 until h) {
                data.copyInto(cur, 0, y * row, y * row + row)
                val sums = LongArray(5)
                for (x in 0 until row) {
                    val c = cur[x].toInt() and 0xFF
                    val left = if (x >= n) cur[x - n].toInt() and 0xFF else 0
                    val up = prev[x].toInt() and 0xFF
                    val ul = if (x >= n) prev[x - n].toInt() and 0xFF else 0
                    val pp = left + up - ul
                    val pa = abs(pp - left); val pb = abs(pp - up); val pc = abs(pp - ul)
                    val paeth = if (pa <= pb && pa <= pc) left else if (pb <= pc) up else ul
                    val v0 = c; val v1 = (c - left) and 0xFF; val v2 = (c - up) and 0xFF
                    val v3 = (c - ((left + up) ushr 1)) and 0xFF; val v4 = (c - paeth) and 0xFF
                    trial[0][x] = v0.toByte(); trial[1][x] = v1.toByte(); trial[2][x] = v2.toByte(); trial[3][x] = v3.toByte(); trial[4][x] = v4.toByte()
                    sums[0] += if (v0 < 128) v0 else 256 - v0
                    sums[1] += if (v1 < 128) v1 else 256 - v1
                    sums[2] += if (v2 < 128) v2 else 256 - v2
                    sums[3] += if (v3 < 128) v3 else 256 - v3
                    sums[4] += if (v4 < 128) v4 else 256 - v4
                }
                var best = 0
                for (f in 1..4) if (sums[f] < sums[best]) best = f
                val o = y * (row + 1)
                out[o] = best.toByte()
                trial[best].copyInto(out, o + 1)
                prev = if (prev === zero) cur.copyOf() else cur.copyInto(prev)
            }
            return out
        }

        /** A 64-bit FNV-1a hash of [a]. */
        private fun hash(a: IntArray): Long {
            var h = -0x340d631b7bdddcdbL
            for (v in a) { h = (h xor (v.toLong() and 0xFFFFFFFFL)) * 0x100000001b3L }
            return h
        }

        private fun hex2(v: Int): String { val h = "0123456789ABCDEF"; return "" + h[(v shr 4) and 15] + h[v and 15] }

        private fun utf16Hex(cp: Int): String {
            val h = "0123456789ABCDEF"
            fun u(v: Int) = "" + h[(v shr 12) and 15] + h[(v shr 8) and 15] + h[(v shr 4) and 15] + h[v and 15]
            return if (cp < 0x10000) u(cp) else { val c = cp - 0x10000; u(0xD800 + (c shr 10)) + u(0xDC00 + (c and 0x3FF)) }
        }

        private fun ascii(b: ByteBuilder, s: String) { for (ch in s) b.write(ch.code) }

        /** [v] with at most [decimals] decimals, trailing zeros dropped. */
        internal fun fmt(v: Double, decimals: Int): String { val b = ByteBuilder(24); num(b, v, decimals); return b.decodeUtf8() }

        private val POW = longArrayOf(1, 10, 100, 1000, 10000, 100000)

        private fun num(b: ByteBuilder, v: Double, decimals: Int) {
            if (!v.isFinite()) { b.write('0'.code); return }
            val scale = POW[decimals]
            var n = (v * scale).roundToLong()
            if (n == 0L) { b.write('0'.code); return }
            if (n < 0) { b.write('-'.code); n = -n }
            val whole = n / scale
            var frac = n % scale
            ascii(b, whole.toString())
            if (frac != 0L) {
                var d = decimals
                while (frac % 10 == 0L) { frac /= 10; d-- }
                b.write('.'.code)
                val s = frac.toString()
                repeat(d - s.length) { b.write('0'.code) }
                ascii(b, s)
            }
        }
    }
}
