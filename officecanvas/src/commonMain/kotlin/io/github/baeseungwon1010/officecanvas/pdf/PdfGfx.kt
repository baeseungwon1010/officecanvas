package io.github.baeseungwon1010.officecanvas.pdf

import io.github.baeseungwon1010.officecanvas.base.Bmp
import io.github.baeseungwon1010.officecanvas.base.ByteSink
import io.github.baeseungwon1010.officecanvas.base.Pixels
import io.github.baeseungwon1010.officecanvas.base.Png
import io.github.baeseungwon1010.officecanvas.base.decodeJpeg
import io.github.baeseungwon1010.officecanvas.draw.Gfx
import io.github.baeseungwon1010.officecanvas.draw.Shape
import io.github.baeseungwon1010.officecanvas.draw.TextMeasure
import io.github.baeseungwon1010.officecanvas.draw.TextStyle
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxDoc
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement
import io.github.baeseungwon1010.officecanvas.hwpx.PageDrawer

/** Text where the platform can measure it and give glyph outlines (traced, in the browser). */
internal interface GlyphSource : TextMeasure {
    /** What tells [style]'s face apart (family, bold, italic; not its size). */
    fun face(style: TextStyle): Any

    /** [cp] in [style]'s face drawn into [out] in thousandths of an em, y up, from its origin on the baseline. */
    fun outline(cp: Int, style: TextStyle, out: PdfWriter.Outline)
}

/**
 * Writes Hangul and Word pages as a PDF from common code, for platforms without their own PDF
 * canvas (the browser): [PageDrawer] draws onto a [PdfGfx] per page.
 */
internal object DocumentPdf {

    /** Units a page's longer side is drawn in, as on Android, so text is set the same. */
    private const val REF_LONG_SIDE = 1600.0

    /**
     * [doc]'s pages (at most [maxPages]) written to [out], text through [glyphs] and pictures from
     * [picture] decoded for [dpi]; the number of pages written.
     */
    fun write(doc: HwpxDoc, picture: (HwpxElement.ImageEl) -> ByteArray?, glyphs: GlyphSource, out: ByteSink, dpi: Int, maxPages: Int): Int {
        val writer = PdfWriter(out)
        val pictures = PdfGfx.Pictures()
        var n = 0
        for (page in doc.pages) {
            if (page.widthHu <= 0 || page.heightHu <= 0) continue
            if (n >= maxPages) break
            val wPt = page.widthHu / 100.0; val hPt = page.heightHu / 100.0
            val scale = REF_LONG_SIDE / maxOf(page.widthHu, page.heightHu)
            val p = writer.page(wPt, hPt)
            val g = PdfGfx(writer, p, glyphs, pictures, wPt, hPt, dpi / 72.0, 1.0 / (100.0 * scale))
            PageDrawer.draw(g, page, scale) { picture(it) }
            p.end()
            n++
        }
        writer.finish()
        return n
    }
}

/**
 * A [Gfx] writing one PDF page: paths filled and stroked, text set in glyphs from [glyphs],
 * pictures as JPEG (passed through when they are one) or compressed pixels.
 */
internal class PdfGfx(
    private val writer: PdfWriter, private val page: PdfWriter.Page, private val glyphs: GlyphSource,
    private val pictures: Pictures, widthPt: Double, heightPt: Double, private val pxPerPt: Double, unitPt: Double
) : Gfx, TextMeasure by glyphs {

    /** Pictures written so far, by what the model calls them: a page drawing one again reuses it. */
    class Pictures {
        internal val ids = HashMap<Any, Int?>()
    }

    // The matrix (a scale and an offset: all the drawer uses) and the clip, in points.
    private var sx = unitPt; private var sy = unitPt; private var tx = 0.0; private var ty = 0.0
    private var clip = doubleArrayOf(0.0, 0.0, widthPt, heightPt)
    private val stack = ArrayList<DoubleArray>()

    override fun save() { stack += doubleArrayOf(sx, sy, tx, ty) + clip; page.save() }

    override fun restore() {
        val s = stack.removeLastOrNull() ?: return
        sx = s[0]; sy = s[1]; tx = s[2]; ty = s[3]; clip = s.copyOfRange(4, 8)
        page.restore()
    }

    override fun translate(dx: Float, dy: Float) { tx += dx * sx; ty += dy * sy }
    override fun scale(sx: Float, sy: Float) { this.sx *= sx; this.sy *= sy }

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
        rect(left, top, right, bottom)
        page.clip(false)
        val l = X(minOf(left, right)); val r = X(maxOf(left, right)); val t = Y(minOf(top, bottom)); val b = Y(maxOf(top, bottom))
        clip = doubleArrayOf(maxOf(clip[0], l), maxOf(clip[1], t), minOf(clip[2], r), minOf(clip[3], b))
    }

    override fun outside(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        val l = X(minOf(left, right)); val r = X(maxOf(left, right)); val t = Y(minOf(top, bottom)); val b = Y(maxOf(top, bottom))
        return r < clip[0] || l > clip[2] || b < clip[1] || t > clip[3]
    }

    override fun pxPerUnit() = (sx * pxPerPt).toFloat()

    override fun fillRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int) {
        if (argb ushr 24 == 0) return
        rect(left, top, right, bottom)
        page.fill(argb, false)
    }

    override fun fill(shape: Shape, argb: Int) {
        if (argb ushr 24 == 0) return
        path(shape)
        page.fill(argb, false)
    }

    override fun stroke(shape: Shape, argb: Int, width: Float, roundJoin: Boolean) {
        if (argb ushr 24 == 0) return
        path(shape)
        page.stroke(argb, width * sx, roundJoin)
    }

    override fun line(x0: Float, y0: Float, x1: Float, y1: Float, argb: Int, width: Float) {
        if (argb ushr 24 == 0) return
        page.moveTo(X(x0), Y(y0)); page.lineTo(X(x1), Y(y1))
        page.stroke(argb, width * sx)
    }

    override fun text(text: String, x: Float, y: Float, style: TextStyle, argb: Int) {
        if (text.isEmpty()) return
        val face = glyphs.face(style)
        val list = ArrayList<PdfWriter.Glyph>(text.length)
        val adv = ArrayList<Double>(text.length)
        // Each glyph advances as far as the text up to it grows when it is added (kerning included).
        val em = style.size * style.scaleX.toDouble()
        var before = 0f
        var i = 0
        while (i < text.length) {
            val cp = codePointAt(text, i)
            val end = i + if (cp > 0xFFFF) 2 else 1
            val upTo = glyphs.measure(text.substring(0, end), style)
            if (!invisible(cp)) {
                // (Its own width, the character's advance alone, is what readers space extracted text by.)
                list += writer.glyph(face, cp) { out -> glyphs.outline(cp, style, out); glyphs.measure(text.substring(i, end), style) / em * 1000.0 }
                adv += (upTo - before) / em
            } else if (list.isNotEmpty()) {
                adv[adv.size - 1] = adv[adv.size - 1] + (upTo - before) / em
            }
            before = upTo
            i = end
        }
        if (list.isNotEmpty()) {
            val m = doubleArrayOf(em * sx, 0.0, 0.0, -style.size * sy, X(x), Y(y))
            page.text(m, list, adv.toDoubleArray(), argb)
        }
        if (style.underline || style.strike) {
            val w = glyphs.measure(text, style)
            val thick = style.size / 18f
            if (style.underline) fillRect(x, y + style.size / 9f, x + w, y + style.size / 9f + thick, argb)
            if (style.strike) fillRect(x, y - style.size * 0.28f - thick / 2, x + w, y - style.size * 0.28f + thick / 2, argb)
        }
    }

    override fun picture(key: Any?, bytes: () -> ByteArray?, full: FloatArray, clip: FloatArray) {
        val k = pxPerUnit().toDouble()
        val wantW = (full[2] - full[0]) * k; val wantH = (full[3] - full[1]) * k
        val id = (if (key != null) pictures.ids.getOrPut(key) { image(bytes, wantW, wantH) } else image(bytes, wantW, wantH)) ?: return
        page.save()
        rect(clip[0], clip[1], clip[2], clip[3])
        page.clip(false)
        val x = X(full[0]); val y = Y(full[1]); val w = (full[2] - full[0]) * sx; val h = (full[3] - full[1]) * sy
        page.image(id, doubleArrayOf(w, 0.0, 0.0, -h, x, y + h))
        page.restore()
    }

    /** The picture in [bytes] written for about [wantW] x [wantH] pixels: a JPEG as it is when it isn't far larger than that. */
    private fun image(bytes: () -> ByteArray?, wantW: Double, wantH: Double): Int? {
        val data = bytes() ?: return null
        val drawn = (wantW * wantH).coerceIn(1.0, 16e6)
        val info = PdfWriter.JpegInfo.of(data)
        if (info != null && (info.width.toDouble() * info.height <= drawn * 4 || data.size <= drawn / 3)) writer.jpeg(data)?.let { return it }
        val max = (drawn * 4).toLong().coerceIn(1L, 16_000_000L)
        val px: Pixels = when {
            info != null -> decodeJpeg(data, max)
            Png.isPng(data) -> Png.decode(data, max)
            Bmp.isBmp(data) -> Bmp.decode(data, max)
            Bmp.isGif(data) -> Bmp.decodeGif(data, max)
            else -> null
        } ?: return null
        return writer.image(px)
    }

    private fun X(x: Float) = tx + x * sx
    private fun Y(y: Float) = ty + y * sy

    private fun rect(l: Float, t: Float, r: Float, b: Float) {
        page.moveTo(X(l), Y(t)); page.lineTo(X(r), Y(t)); page.lineTo(X(r), Y(b)); page.lineTo(X(l), Y(b)); page.closePath()
    }

    private fun path(shape: Shape) {
        when (shape) {
            is Shape.Rect -> rect(shape.left, shape.top, shape.right, shape.bottom)
            is Shape.Oval -> oval(shape.left, shape.top, shape.right, shape.bottom)
            is Shape.RoundRect -> roundRect(shape)
            is Shape.Poly -> {
                for (i in shape.xs.indices) if (i == 0) page.moveTo(X(shape.xs[i]), Y(shape.ys[i])) else page.lineTo(X(shape.xs[i]), Y(shape.ys[i]))
                if (shape.closed) page.closePath()
            }
        }
    }

    private fun oval(l: Float, t: Float, r: Float, b: Float) {
        val cx = (l + r) / 2f; val cy = (t + b) / 2f; val rx = (r - l) / 2f; val ry = (b - t) / 2f
        val kx = rx * K; val ky = ry * K
        page.moveTo(X(cx + rx), Y(cy))
        curve(cx + rx, cy + ky, cx + kx, cy + ry, cx, cy + ry)
        curve(cx - kx, cy + ry, cx - rx, cy + ky, cx - rx, cy)
        curve(cx - rx, cy - ky, cx - kx, cy - ry, cx, cy - ry)
        curve(cx + kx, cy - ry, cx + rx, cy - ky, cx + rx, cy)
        page.closePath()
    }

    private fun roundRect(s: Shape.RoundRect) {
        val l = minOf(s.left, s.right); val r = maxOf(s.left, s.right); val t = minOf(s.top, s.bottom); val b = maxOf(s.top, s.bottom)
        val rad = minOf(s.radius, (r - l) / 2f, (b - t) / 2f)
        val k = rad * (1f - K)
        page.moveTo(X(l + rad), Y(t))
        page.lineTo(X(r - rad), Y(t)); curve(r - k, t, r, t + k, r, t + rad)
        page.lineTo(X(r), Y(b - rad)); curve(r, b - k, r - k, b, r - rad, b)
        page.lineTo(X(l + rad), Y(b)); curve(l + k, b, l, b - k, l, b - rad)
        page.lineTo(X(l), Y(t + rad)); curve(l, t + k, l + k, t, l + rad, t)
        page.closePath()
    }

    private fun curve(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) =
        page.curveTo(X(x1), Y(y1), X(x2), Y(y2), X(x3), Y(y3))

    companion object {
        /** A quarter circle's control points sit this far along its tangents (of the radius). */
        private const val K = 0.5522848f

        private fun codePointAt(s: String, i: Int): Int {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) return 0x10000 + ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00)
            return c.code
        }

        /** Characters that take no glyph: controls, soft hyphens, zero-width and direction marks. */
        internal fun invisible(cp: Int) = cp < 0x20 || cp == 0xAD || cp == 0xFEFF || cp in 0x200B..0x200F || cp in 0x2028..0x202E || cp in 0x2060..0x206F
    }
}
