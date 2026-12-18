package io.github.baeseungwon1010.officecanvas.hwpx

import io.github.baeseungwon1010.officecanvas.draw.Gfx
import io.github.baeseungwon1010.officecanvas.draw.OfficeFace
import io.github.baeseungwon1010.officecanvas.draw.Shape
import io.github.baeseungwon1010.officecanvas.draw.TextMeasure
import io.github.baeseungwon1010.officecanvas.draw.TextStyle
import io.github.baeseungwon1010.officecanvas.util.Limits

/**
 * Draws an [HwpxPage] (Hangul, and Word laid out into the same model) onto a [Gfx], in
 * reference pixels: [scale] pixels a HWPUNIT.
 *
 * This mostly draws what the parser already placed: Hangul's saved line and page layout, or
 * the layout made for Word, gives every line its place, so there is no line breaking or page
 * flow here beyond a line a writer saved for a whole paragraph.
 */
internal object PageDrawer {

    var DEBUG_LOG_DRAW_ERRORS = false

    /** Where a picture's bytes come from: the model's own, or the document's file. */
    fun interface Pictures {
        fun bytes(image: HwpxElement.ImageEl): ByteArray?
    }

    /** Draws [page] at [scale] px a unit: a white sheet, then its elements from the body's corner. */
    fun draw(g: Gfx, page: HwpxPage, scale: Double, pictures: Pictures?) {
        g.save()
        try {
            val w = (page.widthHu * scale).toFloat(); val h = (page.heightHu * scale).toFloat()
            g.clipRect(0f, 0f, w, h)
            g.fillRect(0f, 0f, w, h, WHITE)
            g.translate((page.bodyXHu * scale).toFloat(), (page.bodyYHu * scale).toFloat())
            for (el in page.elements) {
                try {
                    drawElement(g, el, 0L, 0L, pictures, scale, 0)
                } catch (e: Exception) {
                    if (DEBUG_LOG_DRAW_ERRORS) e.printStackTrace()
                } catch (e: OutOfMemoryError) {
                    if (DEBUG_LOG_DRAW_ERRORS) e.printStackTrace()
                }
            }
        } finally {
            g.restore()
        }
    }

    private const val WHITE = -0x1
    private const val DKGRAY = -0xbbbbbc

    /**
     * Draws one line. Hangul decided where the line starts and how wide its column
     * is; this places the spans in it by alignment, stretching justified lines to
     * the column width as Hangul does, and squeezing a line that comes out wider
     * than its column in substitute fonts so it can't run into the next cell.
     */
    private fun drawText(
        g: Gfx, run: HwpxElement.TextRun, offsetXHu: Double, offsetYHu: Double, scale: Double,
        pictures: Pictures? = null, depth: Int = 0
    ): Long {
        if (run.spans.isEmpty()) return 0
        var styles = run.spans.map { styleFor(it, scale) }
        val widths = run.spans.mapIndexed { i, span -> spanWidth(g, span, styles[i], scale) }
        val natural = widths.sum()
        val avail = (run.widthHu * scale).toFloat()
        // Far wider than its column: the writer saved one line for a whole
        // paragraph instead of Hangul's line breaks, so break it here.
        if (avail > 0f && natural > avail * 1.3f) return drawWrapped(g, run, styles, offsetXHu, offsetYHu, scale)
        val text = run.text
        val stretch = avail > 0f && natural < avail && when (run.align) {
            ParaAlign.JUSTIFY -> !run.lastLine
            ParaAlign.DISTRIBUTE -> true
            else -> false
        }
        // Where justification adds space: between words, or between all characters.
        val gaps = if (!stretch) 0 else if (run.align == ParaAlign.DISTRIBUTE) (text.trimEnd().length - 1).coerceAtLeast(0)
            else text.trimEnd().count { it == ' ' }
        val extra = if (gaps > 0) (avail - natural) / gaps else 0f
        val squeeze = if (avail > 0f && natural > avail * 1.01f) (avail / natural).coerceAtLeast(0.6f) else 1f
        if (squeeze < 1f) styles = styles.map { it.copy(scaleX = it.scaleX * squeeze) }
        val width = if (gaps > 0) avail else natural * squeeze

        val left = ((run.xHu + offsetXHu) * scale).toFloat()
        val baseline0 = ((run.yHu + offsetYHu + run.baselineHu) * scale).toFloat()
        if (run.spans.none { it.inline != null }) {
            val size = styles.maxOf { it.size }
            if (g.outside(left - size, baseline0 - size * 2f, left + maxOf(avail, width) + size, baseline0 + size)) return 0
        }
        var x = left + when (run.align) {
            ParaAlign.CENTER -> ((avail - width) / 2f).coerceAtLeast(0f)
            ParaAlign.RIGHT -> (avail - width).coerceAtLeast(0f)
            else -> 0f
        }
        val baseline = ((run.yHu + offsetYHu + run.baselineHu) * scale).toFloat()
        val lastGap = text.trimEnd().length
        var index = 0
        for ((i, span) in run.spans.withIndex()) {
            val style = styles[i]
            val y = baseline - span.style.script * style.size * 0.4f
            if (span.tabHu != null) {
                span.inline?.let { drawInline(g, it, x, baseline, pictures, scale, depth) }
                val w = spanWidth(g, span, style, scale)
                span.leader?.let { leader(g, it, x, w, y, style, span.style.colorArgb) }
                x += w
                index += span.text.length
                continue
            }
            val color = span.style.colorArgb
            if (gaps == 0) {
                val w = g.measure(span.text, style)
                background(g, span, style, x, w, y)
                g.text(span.text, x, y, style, color)
                x += w
                index += span.text.length
                continue
            }
            // Stretched: draw piece by piece, adding the extra space at each gap.
            val distribute = run.align == ParaAlign.DISTRIBUTE
            var pieceStart = 0
            for (k in span.text.indices) {
                val at = index + k
                val isGap = if (distribute) at < lastGap - 1 else span.text[k] == ' ' && at < lastGap
                if (!isGap) continue
                val piece = span.text.substring(pieceStart, k + 1)
                val w = g.measure(piece, style)
                background(g, span, style, x, w + extra, y)
                g.text(piece, x, y, style, color)
                x += w + extra
                pieceStart = k + 1
            }
            if (pieceStart < span.text.length) {
                val piece = span.text.substring(pieceStart)
                val w = g.measure(piece, style)
                background(g, span, style, x, w, y)
                g.text(piece, x, y, style, color)
                x += w
            }
            index += span.text.length
        }
        return 0
    }

    /** A span's background color behind [width] px of its text from [x], over the
     *  font's ascent and descent around [baseline]. */
    /** A tab's space [width] wide at [x] filled with [c] (a table of contents' dots), up to a little before the text after it. */
    private fun leader(g: Gfx, c: Char, x: Float, width: Float, baseline: Float, style: TextStyle, argb: Int) {
        val one = g.measure(c.toString(), style)
        if (one <= 0f) return
        val n = ((width - one * 0.5f) / one).toInt().coerceIn(0, 2000)
        if (n > 0) g.text(c.toString().repeat(n), x + width - one * 0.4f - n * one, baseline, style, argb)
    }

    private fun background(g: Gfx, span: Span, style: TextStyle, x: Float, width: Float, baseline: Float) {
        val color = span.style.backgroundArgb ?: return
        g.fillRect(x, baseline + g.ascent(style), x + width, baseline + g.descent(style), color)
    }

    /**
     * Breaks [run] into lines that fit its width (at spaces where possible, else
     * between characters, as Hangul does for Korean) and draws them at Hangul's
     * default 160% line pitch. Returns the height added beyond the run's own line.
     */
    private fun drawWrapped(
        g: Gfx, run: HwpxElement.TextRun, styles: List<TextStyle>, offsetXHu: Double, offsetYHu: Double, scale: Double
    ): Long {
        val avail = (run.widthHu * scale).toFloat()
        class Ch(val c: Char, val style: Int, val w: Float)
        val chars = run.spans.flatMapIndexed { i, span ->
            if (span.tabHu != null) listOf(Ch(' ', i, spanWidth(g, span, styles[i], scale)))
            else span.text.map { Ch(it, i, g.measure(it.toString(), styles[i])) }
        }
        val lines = mutableListOf<List<Ch>>()
        var start = 0
        while (start < chars.size && lines.size < 500) {
            var w = 0f
            var end = start
            var lastSpace = -1
            while (end < chars.size && (w + chars[end].w <= avail || end == start)) {
                if (chars[end].c == ' ') lastSpace = end
                w += chars[end].w
                end++
            }
            if (end < chars.size && lastSpace > start) end = lastSpace + 1
            lines += chars.subList(start, end)
            start = end
            while (start < chars.size && chars[start].c == ' ') start++
        }
        val pitchHu = run.heightHu * 160 / 100
        val x0 = ((run.xHu + offsetXHu) * scale).toFloat()
        for ((k, line) in lines.withIndex()) {
            val baseline = ((run.yHu + offsetYHu + run.baselineHu + k * pitchHu) * scale).toFloat()
            val width = line.sumOf { it.w.toDouble() }.toFloat()
            var x = x0 + when (run.align) {
                ParaAlign.CENTER -> ((avail - width) / 2f).coerceAtLeast(0f)
                ParaAlign.RIGHT -> (avail - width).coerceAtLeast(0f)
                else -> 0f
            }
            var i = 0
            while (i < line.size) {
                var j = i
                while (j < line.size && line[j].style == line[i].style) j++
                val piece = CharArray(j - i) { line[i + it].c }.concatToString()
                g.text(piece, x, baseline, styles[line[i].style], run.spans[line[i].style].style.colorArgb)
                x += line.subList(i, j).sumOf { it.w.toDouble() }.toFloat()
                i = j
            }
        }
        return (lines.size - 1).coerceAtLeast(0) * pitchHu
    }

    /**
     * An object in a line at [x] (px) on the line's [baseline] (px): an equation
     * puts its own baseline there, anything else its bottom.
     */
    private fun drawInline(g: Gfx, obj: HwpxElement, x: Float, baseline: Float, pictures: Pictures?, scale: Double, depth: Int) {
        if (depth > Limits.MAX_NESTING) return
        val base = baseline / scale
        val top = when (obj) {
            is HwpxElement.Equation -> base - obj.heightHu * obj.baselinePercent / 100.0
            else -> base - obj.extentHu
        }
        drawElement(g, obj.at((x / scale).toLong(), top.toLong()), 0, 0, pictures, scale, depth + 1)
    }

    /** [span]'s width in HWPUNIT as it is drawn (the same face, size, width ratio and
     *  spacing): for laying out text no layout was saved for. */
    fun widthHu(m: TextMeasure, span: Span): Float = spanWidth(m, span, styleFor(span, MEASURE_SCALE), MEASURE_SCALE) / MEASURE_SCALE.toFloat()

    /** Large enough for exact widths, small enough that sizes stay within the platforms' range. */
    private const val MEASURE_SCALE = 0.1

    /** A tab takes the width Hangul saved for it; text, its measured width. */
    private fun spanWidth(m: TextMeasure, span: Span, style: TextStyle, scale: Double): Float =
        span.tabHu?.let { (it * scale).toFloat() } ?: m.measure(span.text, style)

    /**
     * How [span] is set at [scale]: Latin text in a font the bundled metric-compatible faces
     * cover uses those; everything else (Hangul above all) the platform's serif or sans-serif,
     * chosen from the Hangul face name: Batang/Myeongjo/Gungseo-style faces are serif,
     * Dotum/Gulim/Gothic-style ones sans.
     */
    fun styleFor(span: Span, scale: Double): TextStyle {
        val style = span.style
        val sizePx = (style.sizePt * (if (style.script != 0) 0.7f else 1f) * HWPUNIT_PER_INCH / 72.0 * scale).toFloat()
        val hasHangul = span.text.any { it.code in 0x1100..0x11FF || it.code in 0x3130..0x318F || it.code in 0xAC00..0xD7A3 || it.code in 0x4E00..0x9FFF }
        val office = if (hasHangul) null else OfficeFace.of(style.latinFace)
        val name = (if (hasHangul) style.hangulFace else style.latinFace ?: style.hangulFace)?.lowercase().orEmpty()
        return TextStyle(
            office = office, serif = SERIF_FACES.any { it in name }, size = sizePx.coerceIn(1f, 2000f),
            bold = style.bold, italic = style.italic, underline = style.underline, strike = style.strike,
            scaleX = style.widthPercent.coerceIn(50, 200) / 100f, spacing = style.spacingPercent.coerceIn(-50, 50) / 100f
        )
    }

    private fun heightOf(el: HwpxElement): Long = el.extentHu

    val SERIF_FACES = listOf("바탕", "명조", "궁서", "batang", "myeongjo", "gungsuh", "times", "serif", "신명", "한양신명조", "함초롬바탕", "cambria", "georgia", "garamond", "palatino", "book antiqua", "century")

    private fun drawElement(g: Gfx, el: HwpxElement, dx: Long, dy: Long, pictures: Pictures?, scale: Double, depth: Int) {
        when (el) {
            is HwpxElement.TextRun -> { drawText(g, el, dx.toDouble(), dy.toDouble(), scale, pictures, depth) }
            is HwpxElement.Table -> if (depth <= Limits.MAX_NESTING) drawTable(g, el.copy(xHu = el.xHu + dx, yHu = el.yHu + dy), pictures, scale, depth)
            is HwpxElement.ImageEl -> drawImage(g, el.copy(xHu = el.xHu + dx, yHu = el.yHu + dy), pictures, scale)
            is HwpxElement.Drawing -> if (depth <= Limits.MAX_NESTING) drawDrawing(g, el.copy(xHu = el.xHu + dx, yHu = el.yHu + dy), pictures, scale, depth)
            is HwpxElement.Equation -> drawEquation(g, el.copy(xHu = el.xHu + dx, yHu = el.yHu + dy), scale)
        }
    }

    private fun drawTable(g: Gfx, table: HwpxElement.Table, pictures: Pictures?, scale: Double, depth: Int) {
        val totalW = table.columnWidthsHu.sum().coerceAtLeast(1)
        val colXHu = table.columnWidthsHu.runningFold(0L) { acc, w -> acc + w }
        val totalH = table.rowHeightsHu.sum().coerceAtLeast(1)
        val rowYHu = table.rowHeightsHu.runningFold(0L) { acc, h -> acc + h }
        val wScale = table.widthHu.toDouble() / totalW
        val hScale = table.heightHu.toDouble() / totalH
        fun colX(i: Int) = table.xHu + (colXHu[i] * wScale).toLong()
        fun rowY(i: Int) = table.yHu + (rowYHu[i] * hScale).toLong()

        class Placed(val cell: TableCell, val l: Float, val t: Float, val r: Float, val b: Float, val left: Long, val top: Long, val bottom: Long)
        val placed = mutableListOf<Placed>()
        for (r in table.cells.indices) {
            for (c in table.cells[r].indices) {
                val cell = table.cells[r][c] ?: continue
                val left = colX(c); val top = rowY(r)
                val right = colX((c + cell.colSpan).coerceAtMost(table.columnWidthsHu.size))
                val bottom = rowY((r + cell.rowSpan).coerceAtMost(table.rowHeightsHu.size))
                placed += Placed(cell, (left * scale).toFloat(), (top * scale).toFloat(), (right * scale).toFloat(), (bottom * scale).toFloat(), left, top, bottom)
            }
        }
        // Fills first, then text, then borders on top (a neighbour's fill must not hide a line).
        for (p in placed) p.cell.borderFill?.fillArgb?.let { g.fillRect(p.l, p.t, p.r, p.b, it) }
        for (p in placed) {
            // Cell text carries positions relative to the cell's own top-left
            // corner, so the cell's origin is added here; a middle- or
            // bottom-aligned cell moves its content down within the cell.
            val content = p.cell.elements.maxOfOrNull { it.yHu + heightOf(it) } ?: 0L
            val room = (p.bottom - p.top - content).coerceAtLeast(0)
            val dy = when (p.cell.vAlign) { 1 -> room / 2; 2 -> room; else -> 0L }
            // Lines broken here (see drawWrapped) push the rest of the cell down.
            var pushed = 0L
            if (p.cell.clip) { g.save(); g.clipRect(p.l, p.t, p.r, p.b) }
            for (el in p.cell.elements.sortedBy { it.yHu }) {
                if (el is HwpxElement.TextRun) pushed += drawText(g, el, p.left.toDouble(), (p.top + dy + pushed).toDouble(), scale, pictures, depth + 1)
                else drawElement(g, el, p.left, p.top + dy + pushed, pictures, scale, depth + 1)
            }
            if (p.cell.clip) g.restore()
        }
        for (p in placed) {
            val bf = p.cell.borderFill
            if (bf == null) { g.strokeRect(p.l, p.t, p.r, p.b, DKGRAY, 1.5f); continue }
            fun line(b: Border?, x0: Float, y0: Float, x1: Float, y1: Float) {
                b ?: return
                g.line(x0, y0, x1, y1, b.argb, (b.widthHu * scale).toFloat().coerceAtLeast(g.minStroke()))
            }
            line(bf.left, p.l, p.t, p.l, p.b)
            line(bf.right, p.r, p.t, p.r, p.b)
            line(bf.top, p.l, p.t, p.r, p.t)
            line(bf.bottom, p.l, p.b, p.r, p.b)
        }
    }

    /** A rectangle, ellipse, line or polygon, filled and outlined, with any text box content on top. */
    private fun drawDrawing(g: Gfx, d: HwpxElement.Drawing, pictures: Pictures?, scale: Double, depth: Int) {
        val l = (d.xHu * scale).toFloat(); val t = (d.yHu * scale).toFloat()
        val r = ((d.xHu + d.widthHu) * scale).toFloat(); val b = ((d.yHu + d.heightHu) * scale).toFloat()
        val shape: Shape = when (d.kind) {
            DrawingKind.RECTANGLE -> if (d.cornerPercent > 0) {
                Shape.RoundRect(l, t, r, b, minOf(r - l, b - t) * d.cornerPercent.coerceAtMost(50) / 100f)
            } else Shape.Rect(l, t, r, b)
            DrawingKind.ELLIPSE -> Shape.Oval(l, t, r, b)
            DrawingKind.LINE, DrawingKind.POLYGON -> Shape.Poly(
                FloatArray(d.points.size) { ((d.xHu + d.points[it].first) * scale).toFloat() },
                FloatArray(d.points.size) { ((d.yHu + d.points[it].second) * scale).toFloat() },
                closed = d.kind == DrawingKind.POLYGON && d.points.size > 2
            )
        }
        var x0 = minOf(l, r); var y0 = minOf(t, b); var x1 = maxOf(l, r); var y1 = maxOf(t, b)
        if (shape is Shape.Poly) for (i in shape.xs.indices) {
            x0 = minOf(x0, shape.xs[i]); x1 = maxOf(x1, shape.xs[i]); y0 = minOf(y0, shape.ys[i]); y1 = maxOf(y1, shape.ys[i])
        }
        val pad = (d.lineWidthHu * scale).toFloat() + 2f
        // (Its text box content is still drawn when the shape is out of view: text can overflow it.)
        if (!g.outside(x0 - pad, y0 - pad, x1 + pad, y1 + pad)) {
            if (d.kind != DrawingKind.LINE) d.fillArgb?.let { g.fill(shape, it) }
            d.lineArgb?.let { g.stroke(shape, it, (d.lineWidthHu * scale).toFloat().coerceAtLeast(g.minStroke())) }
        }
        if (d.content.isEmpty()) return
        val bottom = d.content.maxOf { it.yHu + it.extentHu }
        val room = (d.heightHu - bottom).coerceAtLeast(0)
        val dy = when (d.contentVAlign) { 1 -> room / 2; 2 -> room; else -> 0L }
        for (el in d.content) drawElement(g, el, d.xHu, d.yHu + dy, pictures, scale, depth + 1)
    }

    /**
     * Typesets the equation at its base size and fits it to the box Hangul saved
     * (Hangul's own metrics differ a little), with the baseline where Hangul put it.
     */
    private fun drawEquation(g: Gfx, eq: HwpxElement.Equation, scale: Double) {
        val boxW = (eq.widthHu * scale).toFloat()
        val boxH = (eq.heightHu * scale).toFloat()
        if (boxW < 1f || boxH < 1f) return
        val x0 = (eq.xHu * scale).toFloat(); val y0 = (eq.yHu * scale).toFloat()
        if (g.outside(x0 - boxW, y0 - boxH, x0 + boxW * 2, y0 + boxH * 2)) return
        val layout = EquationLayout(eq.colorArgb, g)
        layout.drawFitted(g, layout.layout(eq.tree ?: EquationParser.parse(eq.script), (eq.sizeHu * scale).toFloat()), x0, y0, boxW, boxH, eq.baselinePercent)
    }

    private fun drawImage(g: Gfx, image: HwpxElement.ImageEl, pictures: Pictures?, scale: Double) {
        val l = (image.xHu * scale).toFloat(); val t = (image.yHu * scale).toFloat()
        val r = ((image.xHu + image.widthHu) * scale).toFloat(); val b = ((image.yHu + image.heightHu) * scale).toFloat()
        if (g.outside(l, t, r, b)) return
        // A cropped picture is drawn at the size the whole image would have, shifted so
        // the visible part lands in the box, and clipped to the box.
        val c = image.crop
        val full = if (c == null) floatArrayOf(l, t, r, b) else {
            val w = (r - l) / (1f - c.left - c.right)
            val h = (b - t) / (1f - c.top - c.bottom)
            floatArrayOf(l - c.left * w, t - c.top * h, l - c.left * w + w, t - c.top * h + h)
        }
        val key: Any? = image.bytes ?: image.zipEntry
        g.picture(key, { image.bytes?.invoke() ?: pictures?.bytes(image) }, full, floatArrayOf(l, t, r, b))
    }
}
