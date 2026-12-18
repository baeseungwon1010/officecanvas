package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.base.binarySearchOf

import io.github.baeseungwon1010.officecanvas.base.roundHalfUp

import io.github.baeseungwon1010.officecanvas.pdf.PdfChar
import io.github.baeseungwon1010.officecanvas.pdf.PdfScripts
import io.github.baeseungwon1010.officecanvas.pdf.PdfFont
import io.github.baeseungwon1010.officecanvas.pdf.StandardWidths
import io.github.baeseungwon1010.officecanvas.pdf.PdfPageContent
import io.github.baeseungwon1010.officecanvas.pdf.PdfPicture
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Rebuilds a page's structure from where its characters, rulings and pictures are
 * ([PdfPageContent]): characters into lines (split at wide gaps and at table
 * rulings), ruled areas into tables (rows and columns from the rulings, merged
 * cells where a ruling is missing), lines into blocks and blocks into reading
 * order (columns found by cutting the page along empty bands), blocks into
 * paragraphs (by spacing, indents and line ends), with alignment, indents, line
 * spacing and styled runs measured from the lines.
 *
 * Nothing here is particular to one kind of document: every threshold is relative
 * to the text's size.
 */
internal object PdfLayout {

    // ---- lines ----------------------------------------------------------------

    /** A run of characters on one baseline, between gaps. */
    class Line(val chars: List<PdfChar>, val baseline: Double) {
        val x0 = chars.minOf { it.x }
        val x1 = chars.maxOf { it.x + it.width }
        val size: Double = chars.groupingBy { roundHalfUp(it.size * 2) / 2.0 }.eachCount().maxByOrNull { it.value }!!.key
        val top = baseline - size * 0.85
        val bottom = baseline + size * 0.25
        val text: String get() = chars.joinToString("") { it.text }
    }

    class Ruling(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val width: Double, val color: Int) {
        val horizontal get() = abs(y1 - y0) < abs(x1 - x0)
    }

    /** The share of the page's height at its top and bottom where headers and footers are looked for. */
    private const val BAND = 0.11

    /** The lines in a page's top and bottom bands: their keys ("T:"/"B:" and the text, digits as #) and the numbers in them, to find what repeats. */
    /** A line in a page's top or bottom band: where its baseline is and the numbers in it. */
    class Band(val baseline: Double, val numbers: List<Int>)

    fun bandKeys(content: PdfPageContent): Map<String, Band> {
        val h = content.height
        val out: MutableMap<String, Band> = HashMap()
        val chars = dedupe(content.chars.filter { !it.invisible && it.text.isNotEmpty() })
        // Headers are set small; a slide's title, repeated from slide to slide, isn't one
        // (on a slide of pictures, the title may be most of its text).
        val sizes = chars.filter { it.text.isNotBlank() }.map { it.size }.sorted()
        val usual = sizes.getOrNull(sizes.size / 2) ?: 0.0
        for (l in lines(chars, emptyList())) {
            if (l.size > usual * 1.25 || l.size > 16) continue
            val k = when {
                l.bottom < h * BAND -> "T:" + key(l)
                l.top > h * (1 - BAND) -> "B:" + key(l)
                else -> continue
            }
            // Of lines alike (a page number, and a table's lone numbers), the outermost.
            val had = out[k]
            if (had != null && (if (k.startsWith("T:")) had.baseline <= l.baseline else had.baseline >= l.baseline)) continue
            out[k] = Band(l.baseline, Regex("\\d+").findAll(l.text).mapNotNull { it.value.take(6).toIntOrNull() }.toList())
        }
        return out
    }

    private fun key(l: Line) = l.text.replace(Regex("\\s+"), "").replace(Regex("\\d+"), "#")

    /**
     * A header or footer line: one repeated at the pages' tops or bottoms, or there a
     * page number standing alone ("1/1", "- 3 -", "Page 2 of 5"), which a one-page
     * document can't repeat.
     */
    private fun isRepeated(l: Line, h: Double, repeated: Set<String>, pageNumber: Int) =
        (l.bottom < h * BAND && "T:" + key(l) in repeated) || (l.top > h * (1 - BAND) && "B:" + key(l) in repeated) ||
            ((l.bottom < h * BAND || l.top > h * (1 - BAND)) && PAGE_NUMBER.matchEntire(spaced(l).trim())?.groupValues?.get(1)?.toIntOrNull() == pageNumber)

    private val PAGE_NUMBER = Regex("[-–—(\\[\\s]*(?:page|p\\.|pg\\.?)?\\s*(\\d{1,4})\\s*(?:(?:/|of)\\s*\\d{1,4})?\\s*(?:쪽|페이지)?[-–—)\\]\\s]*", RegexOption.IGNORE_CASE)

    /**
     * A page's structure; [margins] (left, top, right, bottom) set the column the
     * positions are measured from. Lines whose [bandKeys] are in [repeated] are the
     * header and footer; [pageNumber] in them becomes a page number field.
     */
    fun page(content: PdfPageContent, pictures: List<ConvImage>, margins: DoubleArray? = null, repeated: Set<String> = emptySet(), pageNumber: Int = 1, hyphens: Hyphens? = null): ConvPage {
        val w = content.width; val h = content.height
        // Text a viewer would show (or, on a scanned page, the invisible text over the scan).
        val visible = content.chars.filter { !it.invisible }
        // (Unless that text is mostly blanks or private-use codes, glyphs it couldn't name: then the page is its picture.)
        val hidden = content.chars.filter { it.invisible }
        val named = hidden.count { c -> c.text.isNotBlank() && c.text.none { it == '\uFFFD' || it in '\uE000'..'\uF8FF' } }
        val ocr = visible.count { it.text.isNotBlank() } < 10 && named > 20 && named * 2 > hidden.size
        val chars = (if (ocr) content.chars else visible).filter { c ->
            c.text.isNotEmpty() && c.x > -c.size && c.x < w + c.size && c.y > -c.size && c.y < h + c.size * 2
        }
        val rulings = rulings(content, w, h)
        val lines = lines(dedupe(chars), rulings.filter { !it.horizontal })
        tracking(lines)
        val tables = tables(rulings, lines, content)
        val inTable = HashSet<Line>()
        for (t in tables) for (n in t.nested()) inTable += n.lines
        val found = lines.filter { it !in inTable && isRepeated(it, h, repeated, pageNumber) }
        // What stands on a header's or footer's baseline in its band is part of it (a title beside
        // the page number: on a one-page document nothing repeats to find it by).
        fun inBand(l: Line) = l.bottom < h * BAND || l.top > h * (1 - BAND)
        val bandLines = found + lines.filter { l ->
            l !in inTable && l !in found && inBand(l) && found.any { f -> abs(f.baseline - l.baseline) < f.size * 0.3 && l.size <= f.size * 1.3 }
        }
        val free = lines.filter { it !in inTable && it !in bandLines }
        // Pictures: those the text runs over float behind it; the rest are in the flow.
        val floating = ArrayList<ConvImage>()
        val flowPictures = ArrayList<ConvImage>()
        val placed = ArrayList<Pair<ConvImage, Any>>() // picture and where it goes: floating, flowPictures or a table
        for (p in pictures) {
            if (ocr && p.width * p.height > w * h * 0.5) continue
            val overText = free.any { l -> l.x0 < p.x + p.width && l.x1 > p.x && l.top < p.y + p.height && l.bottom > p.y } ||
                tables.any { t -> t.x0 < p.x + p.width && t.x1 > p.x && t.y0 < p.y + p.height && t.y1 > p.y && !(p.x >= t.x0 && p.x + p.width <= t.x1 && p.y >= t.y0 && p.y + p.height <= t.y1) }
            val inCell = tables.flatMap { it.nested() }.filter { t -> p.x >= t.x0 - 1 && p.x + p.width <= t.x1 + 1 && p.y >= t.y0 - 1 && p.y + p.height <= t.y1 + 1 }
                .minByOrNull { (it.x1 - it.x0) * (it.y1 - it.y0) }
            // Pictures laid over each other (a photo over another) can't both be in the flow.
            val overPicture = pictures.any { o -> o !== p && o.width * o.height <= w * h * 0.6 &&
                min(o.x + o.width, p.x + p.width) - max(o.x, p.x) > 2 && min(o.y + o.height, p.y + p.height) - max(o.y, p.y) > 2 }
            // In a cell too, a picture over its text (a seal over a signature) floats.
            val overCellText = inCell != null && inCell.lines.any { l -> l.x0 < p.x + p.width && l.x1 > p.x && l.top < p.y + p.height && l.bottom > p.y }
            placed += p to when {
                p.floats || overPicture || overCellText -> floating
                inCell != null -> inCell
                overText || p.width * p.height > w * h * 0.6 -> floating
                else -> flowPictures
            }
        }
        // Strips of one picture drawn edge to edge (a cover's background in 17 bands) float together
        // if one must: one band floating behind a title and the rest in the flow split the picture.
        if (placed.size in 2..2000) {
            val parent = IntArray(placed.size) { it }
            fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
            fun touch(a: ConvImage, b: ConvImage): Boolean {
                val ox = min(a.x + a.width, b.x + b.width) - max(a.x, b.x)
                val oy = min(a.y + a.height, b.y + b.height) - max(a.y, b.y)
                // Edge to edge, not one over the other (a figure over a page's background isn't a strip of it).
                return abs(ox) <= 1.5 && oy > min(a.height, b.height) * 0.5 || abs(oy) <= 1.5 && ox > min(a.width, b.width) * 0.5
            }
            for (i in placed.indices) for (j in i + 1 until placed.size) if (touch(placed[i].first, placed[j].first)) parent[find(i)] = find(j)
            val floats = placed.indices.filter { placed[it].second === floating }.map { find(it) }.toSet()
            for (i in placed.indices) if (find(i) in floats) placed[i] = placed[i].first to floating
        }
        // (By identity: two empty lists are equal.)
        for ((p, where) in placed) when {
            where is TableGrid -> where.pictures += p
            where === floating -> floating += p
            else -> flowPictures += p
        }
        // Margins: where the content is, within reason.
        val boxes = free.map { doubleArrayOf(it.x0, it.top, it.x1, it.bottom) } + tables.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) } +
            flowPictures.map { doubleArrayOf(it.x, it.y, it.x + it.width, it.y + it.height) }
        val left = margins?.get(0) ?: (boxes.minOfOrNull { it[0] } ?: w * 0.1).coerceIn(0.0, w * 0.3)
        val right = margins?.get(2) ?: (w - (boxes.maxOfOrNull { it[2] } ?: w * 0.9)).coerceIn(0.0, w * 0.3)
        val top = margins?.get(1) ?: (boxes.minOfOrNull { it[1] } ?: h * 0.1).coerceIn(0.0, h * 0.3)
        val bottom = margins?.get(3) ?: (h - (boxes.maxOfOrNull { it[3] } ?: h * 0.9)).coerceIn(0.0, h * 0.3)
        val items = ArrayList<Item>()
        blocks(free).forEach { items += Item.Text(it) }
        tables.forEach { items += Item.Grid(it) }
        flowPictures.forEach { items += Item.Picture(it) }
        val fills = freeFills(content, tables)
        /** [items] in reading order as blocks between [x0] and [x1], the first measured from [top]. */
        fun flow(items: List<Item>, x0: Double, x1: Double, top: Double): List<ConvBlock> {
            val blocks = ArrayList<ConvBlock>()
            var prevBottom = top
            for (item in items) {
                when (item) {
                    is Item.Text -> {
                        // Text wraps at the column's edge, or before whatever stands to its right.
                        val beside = items.filter { o -> o !== item && o.x0 >= item.x1 - 1 && o.y0 < item.y1 && o.y1 > item.y0 }.minOfOrNull { it.x0 - 4 } ?: x1
                        // In a shaded box, at the box's edge less as much padding as before the text on the left.
                        val box = fills.filter { f -> f.x <= item.x0 + 1 && f.x + f.w >= item.x1 - 1 && f.y <= item.y0 + 2 && f.y + f.h >= item.y1 - 2 && f.x + f.w < beside }
                            .minByOrNull { it.w * it.h }
                        val wrap = box?.let { it.x + it.w - (item.x0 - it.x).coerceIn(1.5, 12.0) } ?: beside
                        val paras = paragraphs(item.lines, x0, x1, rulings, maxOf(wrap, item.x1), fills, hyphens)
                        var first = true
                        for ((para, bounds) in paras) {
                            val before = if (first) (bounds.first - prevBottom).coerceAtLeast(0.0) else para.spaceBefore
                            blocks += (if (first) para.withSpaceBefore(before) else para).also { it.at = doubleArrayOf(x0, bounds.first, x1, bounds.second) }
                            prevBottom = bounds.second
                            first = false
                        }
                    }
                    is Item.Grid -> {
                        blocks += item.table.build(x0, x1, rulings, (item.table.y0 - prevBottom).coerceAtLeast(0.0), hyphens)
                            .also { it.at = doubleArrayOf(item.table.x0, item.table.y0, item.table.x1, item.table.y1) }
                        prevBottom = item.table.y1
                    }
                    is Item.Picture -> {
                        val p = item.picture
                        val img = ConvImage(p.data, p.png, p.pixelWidth, p.pixelHeight, p.width, p.height, p.x - x0, p.y)
                        val center = abs((p.x + p.width / 2) - (x0 + x1) / 2) < 6 && p.x - x0 > 10
                        blocks += ConvParagraph(emptyList(), if (center) ConvAlign.CENTER else ConvAlign.LEFT,
                            leftIndent = if (center) 0.0 else (p.x - x0).coerceAtLeast(0.0), spaceBefore = (p.y - prevBottom).coerceAtLeast(0.0), image = img)
                            .also { it.at = doubleArrayOf(if (center) x0 else p.x, p.y, if (center) x1 else p.x + p.width, p.y + p.height) }
                        prevBottom = p.y + p.height
                    }
                    is Item.Columns -> {
                        // Parts side by side stay side by side: a borderless row, one cell each.
                        val edges = ArrayList<Double>()
                        edges += x0
                        for (k in 1 until item.parts.size) edges += max(item.parts[k].minOf { it.x0 } - 4, edges.last() + 1)
                        edges += max(x1, item.x1)
                        val cells = item.parts.mapIndexed { k, part ->
                            ConvCell(0, k, 1, 1, flow(part, edges[k] + 1.5, edges[k + 1] - 1.5, item.y0))
                        }
                        blocks += ConvTable(0.0, (0 until item.parts.size).map { edges[it + 1] - edges[it] }, listOf(item.y1 - item.y0), cells,
                            (item.y0 - prevBottom).coerceAtLeast(0.0)).also { it.at = doubleArrayOf(x0, item.y0, edges.last(), item.y1) }
                        prevBottom = item.y1
                    }
                }
            }
            return blocks
        }
        val blocks = flow(order(items), left, w - right, top)
        fun decor(ls: List<Line>): List<ConvParagraph> = if (ls.isEmpty()) emptyList() else
            blocks(ls).flatMap { paragraphs(it, left, w - right, rulings) }.map { (p, _) -> withPageField(p, pageNumber) }
        val heads = bandLines.filter { it.bottom < h * BAND }
        val feet = bandLines.filter { it.top > h * (1 - BAND) }
        return ConvPage(w, h, left, right, top, bottom, blocks, floating,
            decor(heads), heads.minOfOrNull { it.top } ?: 0.0, decor(feet), feet.maxOfOrNull { h - it.bottom } ?: 0.0)
    }

    /** [p] with [n] (the page's number) written as a page number field. */
    private fun withPageField(p: ConvParagraph, n: Int): ConvParagraph {
        val runs = ArrayList<ConvRun>()
        for (r in p.runs) {
            var last = 0
            for (m in Regex("\\d+").findAll(r.text)) {
                if (m.value.toIntOrNull() != n) continue
                if (m.range.first > last) runs += r.copyText(r.text.substring(last, m.range.first))
                runs += ConvRun(m.value, r.font, r.size, r.bold, r.italic, r.underline, r.color, r.script, field = "PAGE", spacing = r.spacing, scale = r.scale, mono = r.mono, serif = r.serif, rtl = r.rtl, csFont = r.csFont)
                last = m.range.last + 1
            }
            runs += if (last == 0) r else r.copyText(r.text.substring(last))
        }
        return ConvParagraph(runs.filter { it.text.isNotEmpty() }, p.align, p.leftIndent, p.rightIndent, p.firstLine, 0.0, p.lineHeight, null, p.tabs, rightTabs = p.rightTabs, rtl = p.rtl, leader = p.leader)
    }

    /** Filled rectangles outside the tables, which may lie behind paragraphs. */
    private fun freeFills(content: PdfPageContent, tables: List<TableGrid>) = content.rects.filter { r ->
        !isWhite(r.color) && r.w > 6 && r.h > 4 && r.w * r.h < content.width * content.height * 0.5 &&
            tables.none { t -> r.x >= t.x0 - 1 && r.x + r.w <= t.x1 + 1 && r.y >= t.y0 - 1 && r.y + r.h <= t.y1 + 1 }
    }

    /** Where a page's content lies (left, top, right, bottom margins), from its text (but the [repeated] header and footer), rulings and pictures. */
    /** A picture's place on its page, to find the ones at one place on many pages. */
    fun placeKey(p: PdfPicture) = "${roundHalfUp(p.x)},${roundHalfUp(p.y)},${roundHalfUp(p.w)},${roundHalfUp(p.h)}"

    fun margins(content: PdfPageContent, repeated: Set<String> = emptySet(), pageNumber: Int = 1, decorations: Set<String> = emptySet()): DoubleArray? {
        val w = content.width; val h = content.height
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>(); val xe = ArrayList<Double>(); val ye = ArrayList<Double>()
        for (l in lines(dedupe(content.chars.filter { !it.invisible && it.text.isNotEmpty() }), emptyList())) {
            if (l.x0 < 0 || l.x1 > w || l.top < 0 || l.bottom > h || isRepeated(l, h, repeated, pageNumber)) continue
            xs += l.x0; xe += l.x1; ys += l.top; ye += l.bottom
        }
        for (p in content.pictures) if (p.w * p.h < w * h * 0.6 && placeKey(p) !in decorations) { xs += p.x; xe += p.x + p.w; ys += p.y; ye += p.y + p.h }
        // Rulings and shading: a table's frame reaches past its text. Not a bar along the
        // page's edge (a banner, a bleed), which no table reaches.
        fun inside(x0: Double, y0: Double, x1: Double, y1: Double) = x0 > w * 0.01 && y0 > h * 0.01 && x1 < w * 0.99 && y1 < h * 0.99
        for (l in content.lines) if (inside(minOf(l.x0, l.x1), minOf(l.y0, l.y1), maxOf(l.x0, l.x1), maxOf(l.y0, l.y1))) {
            xs += minOf(l.x0, l.x1); xe += maxOf(l.x0, l.x1); ys += minOf(l.y0, l.y1); ye += maxOf(l.y0, l.y1)
        }
        for (r in content.rects) if (r.w * r.h < w * h * 0.6 && inside(r.x, r.y, r.x + r.w, r.y + r.h)) {
            xs += r.x; xe += r.x + r.w; ys += r.y; ye += r.y + r.h
        }
        if (xs.isEmpty()) return null
        return doubleArrayOf(xs.min().coerceIn(0.0, w * 0.3), ys.min().coerceIn(0.0, h * 0.3), (w - xe.max()).coerceIn(0.0, w * 0.3), (h - ye.max()).coerceIn(0.0, h * 0.3))
    }

    /** Drops characters drawn twice in the same place (fake bold, shadows). */
    private fun dedupe(chars: List<PdfChar>): List<PdfChar> {
        val seen = HashSet<Triple<String, Long, Long>>()
        return chars.filter { c ->
            val key = Triple(c.text, roundHalfUp(c.x / max(c.size * 0.15, 0.5)), roundHalfUp(c.y / max(c.size * 0.15, 0.5)))
            seen.add(key)
        }
    }

    /** Stroked lines, and filled rectangles thin enough to be lines, as horizontal and vertical rulings. */
    private fun rulings(content: PdfPageContent, w: Double, h: Double): List<Ruling> {
        val out = ArrayList<Ruling>()
        for (l in content.lines) {
            val dx = abs(l.x1 - l.x0); val dy = abs(l.y1 - l.y0)
            if (dx < 2 && dy < 2) continue
            if (dy <= 0.6 || dy < dx * 0.02) out += Ruling(min(l.x0, l.x1), (l.y0 + l.y1) / 2, max(l.x0, l.x1), (l.y0 + l.y1) / 2, l.width, l.color)
            else if (dx <= 0.6 || dx < dy * 0.02) out += Ruling((l.x0 + l.x1) / 2, min(l.y0, l.y1), (l.x0 + l.x1) / 2, max(l.y0, l.y1), l.width, l.color)
        }
        for (r in content.rects) {
            if (isWhite(r.color)) continue
            if (r.h <= 2.5 && r.w > 2) out += Ruling(r.x, r.y + r.h / 2, r.x + r.w, r.y + r.h / 2, max(r.h, 0.3), r.color)
            else if (r.w <= 2.5 && r.h > 2) out += Ruling(r.x + r.w / 2, r.y, r.x + r.w / 2, r.y + r.h, max(r.w, 0.3), r.color)
        }
        return out.filter { it.x1 >= -5 && it.x0 <= w + 5 && it.y1 >= -5 && it.y0 <= h + 5 }
    }

    private fun isWhite(c: Int) = (c shr 16 and 0xFF) > 245 && (c shr 8 and 0xFF) > 245 && (c and 0xFF) > 245

    /**
     * Characters into lines: same baseline (within a third of their size; smaller
     * characters raised or lowered beside bigger ones join them as scripts), in x
     * order, split where the gap is wider than about an em or a vertical ruling
     * runs between them.
     */
    fun lines(chars: List<PdfChar>, verticals: List<Ruling>): List<Line> {
        val horizontal = chars.filter { abs(it.angle) < 3 }
        val rotated = chars.filter { abs(it.angle) >= 3 }
        val out = ArrayList<Line>()
        // Group by baseline, biggest characters first so scripts find their line.
        val groups = ArrayList<MutableList<PdfChar>>()
        val baselines = ArrayList<Double>()
        val sizes = ArrayList<Double>()
        for (c in horizontal.sortedWith(compareByDescending<PdfChar> { roundHalfUp(it.size) }.thenBy { it.y }.thenBy { it.x })) {
            var best = -1
            var bestD = Double.MAX_VALUE
            for (g in groups.indices) {
                val d = abs(c.y - baselines[g])
                // (A script is half its line's size or so; text beside a drop cap five times its size is no script.)
                val tol = if (c.size < sizes[g] * 0.85 && c.size * 3 >= sizes[g]) sizes[g] * 0.45 else min(c.size, sizes[g]) * 0.3
                if (d <= tol && d < bestD) { best = g; bestD = d }
            }
            if (best < 0) { groups += mutableListOf(c); baselines += c.y; sizes += c.size } else groups[best] += c
            if (groups.size > 20_000) break
        }
        // Column gutters can be narrower than the gap that splits a line: a gap splits
        // it too where the lines around it, with text on both sides, leave the same place empty.
        val ink = groups.map { m -> m.filter { !it.isSpace && it.text.isNotBlank() }.sortedBy { it.x } }
        val byY = groups.indices.sortedBy { baselines[it] }
        val rank = IntArray(groups.size).also { r -> byY.forEachIndexed { i, g -> r[g] = i } }
        fun gutter(g: Int, m: Double, em: Double): Boolean {
            // Lines with ink on both sides and none there, counted outward each way up to
            // the first line with ink there (a heading across both columns ends them).
            var both = 0
            for (dir in intArrayOf(-1, 1)) {
                var i = rank[g] + dir
                while (i in byY.indices && abs(baselines[byY[i]] - baselines[g]) < em * 6) {
                    val row = ink[byY[i]]
                    i += dir
                    if (row.any { it.x < m + em * 0.15 && it.x + it.width > m - em * 0.15 }) break
                    if (row.any { it.x + it.width <= m } && row.any { it.x >= m }) both++
                }
            }
            return both >= 2
        }
        for ((g, members) in groups.withIndex()) {
            val sorted = members.sortedBy { it.x }
            var cur = ArrayList<PdfChar>()
            var lastInk: PdfChar? = null
            var pieceStart = Double.NaN
            for (c in sorted) {
                val prev = cur.lastOrNull()
                val isInk = !c.isSpace && c.text.isNotBlank()
                if (prev != null) {
                    val gap = c.x - (prev.x + prev.width)
                    val em = max(min(prev.size, c.size), 1.0)
                    val ruled = verticals.any { v -> v.x0 > prev.x + prev.width * 0.5 && v.x0 < c.x + c.width * 0.5 && v.y0 < baselines[g] && v.y1 > baselines[g] - em * 0.6 }
                    val inkGap = lastInk?.let { c.x - (it.x + it.width) } ?: 0.0
                    // A column's text on the left, not a bullet or a number.
                    val gutter = isInk && inkGap > em * 0.8 && inkGap <= em * 1.6 && lastInk != null && lastInk.x + lastInk.width - pieceStart > em * 4 &&
                        gutter(g, c.x - inkGap / 2, em)
                    if (gap > em * 1.6 || ruled || gap < -em * 3 || gutter) { out += Line(cur, baselines[g]); cur = ArrayList(); pieceStart = Double.NaN }
                }
                cur += c
                if (isInk) { lastInk = c; if (pieceStart.isNaN()) pieceStart = c.x }
            }
            if (cur.isNotEmpty()) out += Line(cur, baselines[g])
        }
        val joined = ArrayList(withScripts(out))
        out.clear(); out += joined
        // Rotated text: each run in drawing order as a line at its top.
        var run = ArrayList<PdfChar>()
        for (c in rotated) {
            val prev = run.lastOrNull()
            if (prev != null && (abs(prev.angle - c.angle) > 3 || hypot(c.x - prev.x, c.y - prev.y) > prev.size * 2)) { out += rotatedLine(run); run = ArrayList() }
            run += c
        }
        if (run.isNotEmpty()) out += rotatedLine(run)
        return out.filter { l -> l.chars.any { it.text.isNotBlank() } }
    }

    /**
     * Scripts raised or lowered further than grouping by baseline allows (an exponent
     * set high): a short line of smaller characters, within a bigger line's span and
     * just above or below its baseline, joins that line.
     */
    private fun withScripts(lines: List<Line>): List<Line> {
        val byY = lines.sortedBy { it.baseline }
        val ys = DoubleArray(byY.size) { byY[it].baseline }
        val extra: MutableMap<Line, MutableList<PdfChar>> = HashMap()
        val moved: MutableMap<Line, Boolean> = HashMap()
        for (s in lines) {
            if (s.chars.size > 6 || s.x1 - s.x0 > s.size * 6) continue
            // Hosts' baselines lie within an em or so of the script's.
            var i = ys.binarySearchOf(s.baseline - s.size * 2.5).let { if (it < 0) -it - 1 else it }
            var host: Line? = null
            while (i < byY.size && ys[i] < s.baseline + s.size * 2.5) {
                val h = byY[i++]
                if (h === s || moved.containsKey(h) || s.size >= h.size * 0.85 || extra.containsKey(s)) continue
                if (s.x0 < h.x0 - h.size || s.x1 > h.x1 + h.size) continue
                if (s.baseline < h.baseline - h.size * 0.9 || s.baseline > h.baseline + h.size * 0.5) continue
                if (host == null || abs(h.baseline - s.baseline) < abs(host.baseline - s.baseline)) host = h
            }
            if (host == null) continue
            extra.getOrPut(host) { ArrayList() } += s.chars
            moved[s] = true
        }
        if (moved.isEmpty()) return lines
        return lines.filter { !moved.containsKey(it) }.map { l ->
            extra[l]?.let { Line((l.chars + it).sortedBy { c -> c.x }, l.baseline) } ?: l
        }
    }

    private fun hypot(a: Double, b: Double) = kotlin.math.hypot(a, b)

    private fun rotatedLine(chars: List<PdfChar>): Line {
        val x = chars.minOf { it.x }; val y = chars.minOf { it.y }
        val size = chars.map { it.size }.sorted()[chars.size / 2]
        var cx = x
        val flat = chars.map { c -> PdfChar(c.text, cx, y + size, size * 0.6, size, c.font, c.color, 0.0, c.invisible, c.isSpace).also { cx += size * 0.6 } }
        return Line(flat, y + size)
    }

    // ---- runs -------------------------------------------------------------------

    /** A line's text as styled runs, spaces put where the gaps are. */
    private fun runs(line: Line, rulings: List<Ruling>, out: MutableList<ConvRun>, rtl: Boolean = false) {
        val from = out.size
        // An underline: a thin line just below the baseline, no longer than the text (a cell's border isn't one).
        val underlines = rulings.filter {
            it.horizontal && it.y0 > line.baseline && it.y0 < line.baseline + line.size * 0.3 && it.width < line.size * 0.2 &&
                it.x0 >= line.x0 - line.size * 0.6 && it.x1 <= line.x1 + line.size * 0.6
        }
        var prev: PdfChar? = null
        val sb = StringBuilder()
        var style: ConvRun? = null
        // In a standard face standing in for the PDF's font: its width there and in the PDF, scaled to match.
        var pdfWidth = 0.0; var faceWidth = 0.0
        fun flush() {
            style?.let { s ->
                val fit = if (faceWidth > 0) pdfWidth / faceWidth else 1.0
                val r = if ((s.font in STANDARD || s.font in FULL_EM) && faceWidth > 0 && fit in 0.6..1.4) ConvRun(s.text, s.font, s.size, s.bold, s.italic, s.underline, s.color, s.script, s.field, s.spacing, roundHalfUp(fit * 100).toInt(), s.mono, s.serif, s.rtl, s.csFont) else s
                if (sb.isNotEmpty()) out += r.copyText(sb.toString())
            }
            sb.clear(); pdfWidth = 0.0; faceWidth = 0.0
        }
        for (c in line.chars) {
            // (Spaces in a monospaced line line things up: each one stays.)
            if (c.isSpace || c.text.isBlank()) { if (sb.isNotEmpty() && (sb.last() != ' ' || c.font.monospace)) sb.append(' '); prev = c; continue }
            val script = when {
                c.size < line.size * 0.85 && c.y < line.baseline - line.size * 0.15 -> 1
                c.size < line.size * 0.85 && c.y > line.baseline + line.size * 0.08 -> -1
                else -> 0
            }
            val under = underlines.any { u -> u.x0 <= c.x + c.width * 0.5 && u.x1 >= c.x + c.width * 0.5 }
            val size = if (script != 0) line.size else roundHalfUp(c.size * 2) / 2.0
            // Sizes go in half points: the width they lose or gain is scaled back, with the PDF's own scaling.
            val scale = if (script != 0) 100 else roundHalfUp(c.hScale * c.size / size * 100).toInt().coerceIn(50, 200)
            // Complex scripts (Arabic, Hebrew, Thai, Indic) in the PDF's own font: the standard faces put in for Latin may lack them.
            val cs = if (c.text.isNotEmpty() && isComplex(c.text[0]) && c.font.family.isNotEmpty()) c.font.family else null
            val s = ConvRun("", c.substitute ?: c.font.family, size, c.font.bold, c.font.italic || c.slanted, under, c.color and 0xFFFFFF or (0xFF shl 24), script,
                spacing = roundHalfUp(c.tracking * 20) / 20.0, scale = scale, mono = c.font.monospace, serif = c.font.serif, csFont = cs)
            val p = prev
            if (p != null && sb.isNotEmpty() && sb.last() != ' ') {
                val gap = c.x - (p.x + p.width)
                if (gap > min(p.size, c.size) * 0.18) sb.append(' ')
            }
            if (style == null || !same(style, s)) {
                // A space before a style change stays with the earlier run.
                flush(); style = s
            }
            sb.append(c.text)
            when (val sub = c.substitute) {
                null -> {}
                in FULL_EM -> if (c.text.length == 1 && isCjk(c.text[0])) { faceWidth += size; pdfWidth += c.glyphWidth }
                else -> StandardWidths.width(sub, c.font.bold, c.font.italic, c.text)?.let { faceWidth += it * size / 1000; pdfWidth += c.glyphWidth }
            }
            prev = c
        }
        flush()
        // Arabic and Hebrew were read as drawn, left to right: put in the order they're read.
        val mine = out.subList(from, out.size)
        if (mine.any { PdfScripts.hasRtl(it.text) }) {
            val drawn = mine.toList()
            mine.clear()
            for ((t, i, odd) in PdfScripts.logical(drawn.map { it.text }, rtl)) out += drawn[i].copyText(t, rtl = odd || PdfScripts.hasRtl(t))
        }
    }

    /** Hebrew, Arabic, Syriac, Thaana, the Indic scripts, Thai, Lao, Tibetan, Myanmar, Khmer: set in a word processor's complex-script font. */
    private fun isComplex(ch: Char) = ch in '\u0590'..'\u08FF' || ch in '\u0900'..'\u109F' || ch in '\u1780'..'\u17FF' || ch in '\uFB1D'..'\uFDFF' || ch in '\uFE70'..'\uFEFF'

    private fun same(a: ConvRun, b: ConvRun) = a.font == b.font && a.size == b.size && a.bold == b.bold && a.italic == b.italic &&
        a.underline == b.underline && a.color == b.color && a.script == b.script && a.spacing == b.spacing && a.scale == b.scale && a.csFont == b.csFont

    /**
     * Letter spacing, per font and size on the page: how much further on than its width
     * each character's neighbor starts, as the tighter lines have it (justified lines
     * spread wider, kerned pairs come closer). Within a tenth of an em; more is a font
     * whose widths are wrong, not spacing.
     */
    private fun tracking(lines: List<Line>) {
        val gaps = HashMap<Pair<PdfFont, Long>, MutableList<Double>>()
        for (l in lines) for (i in 0 until l.chars.size - 1) {
            val a = l.chars[i]; val b = l.chars[i + 1]
            if (a.isSpace || b.isSpace || a.text.isBlank() || b.text.isBlank() || a.font !== b.font || a.size != b.size || abs(a.angle) >= 3 || a.font.family.isEmpty()) continue
            val d = (b.x - a.x - a.glyphWidth) / a.size
            if (d > -0.3 && d < 0.3) gaps.getOrPut(a.font to roundHalfUp(a.size * 100)) { ArrayList() } += d
        }
        val found = gaps.mapValues { (_, v) -> if (v.size < 20) 0.0 else v.sorted()[v.size / 4].takeIf { abs(it) in 0.01..0.1 } ?: 0.0 }
        for (l in lines) for (c in l.chars) found[c.font to roundHalfUp(c.size * 100)]?.let { c.tracking = it * c.size }
        // A font readers seldom have, setting no CJK text here, is set in the standard face like it.
        val cjk = HashSet<PdfFont>()
        for (l in lines) for (c in l.chars) if (c.text.any { it in '\u1100'..'\u11FF' || it in '\u2E80'..'\u9FFF' || it in '\uAC00'..'\uD7AF' || it in '\uF900'..'\uFAFF' || it in '\uFF00'..'\uFFEF' }) cjk += c.font
        // One setting Korean (or other CJK) text that readers seldom have, or that has no name (Type 3),
        // is set in Windows' own: their Hangul is a full em wide, so it's fitted the same way.
        val standard: MutableMap<PdfFont, String?> = HashMap()
        for (l in lines) for (c in l.chars) c.substitute = standard.getOrPut(c.font) {
            val f = c.font
            when {
                f in cjk -> if (f.family.isNotEmpty() && PdfFont.installed(f.family)) null else if (f.monospace) "굴림체" else if (f.serif) "바탕" else "맑은 고딕"
                f.family.isEmpty() || PdfFont.installed(f.family) || f.family in STANDARD -> null
                else -> if (f.monospace) "Courier New" else if (f.serif) "Times New Roman" else "Arial"
            }
        }
    }

    private val STANDARD = setOf("Arial", "Times New Roman", "Courier New")
    /** Windows' Korean faces, every Hangul syllable and Han character a full em wide. */
    private val FULL_EM = setOf("맑은 고딕", "바탕", "굴림체")

    private fun isCjk(ch: Char) = ch in '\u1100'..'\u11FF' || ch in '\u2E80'..'\u9FFF' || ch in '\uAC00'..'\uD7AF' || ch in '\uF900'..'\uFAFF'

    // ---- blocks and reading order ----------------------------------------------

    private sealed class Item {
        abstract val x0: Double; abstract val y0: Double; abstract val x1: Double; abstract val y1: Double
        class Text(val lines: List<Line>) : Item() {
            override val x0 = lines.minOf { it.x0 }; override val y0 = lines.minOf { it.top }
            override val x1 = lines.maxOf { it.x1 }; override val y1 = lines.maxOf { it.bottom }
        }
        class Grid(val table: TableGrid) : Item() {
            override val x0 = table.x0; override val y0 = table.y0; override val x1 = table.x1; override val y1 = table.y1
        }
        class Picture(val picture: ConvImage) : Item() {
            override val x0 = picture.x; override val y0 = picture.y; override val x1 = picture.x + picture.width; override val y1 = picture.y + picture.height
        }
        /** Parts standing side by side, left to right, each in reading order. */
        class Columns(val parts: List<List<Item>>) : Item() {
            override val x0 = parts.first().minOf { it.x0 }; override val y0 = parts.minOf { p -> p.minOf { it.y0 } }
            override val x1 = parts.last().maxOf { it.x1 }; override val y1 = parts.maxOf { p -> p.maxOf { it.y1 } }
        }
    }

    /** Lines into blocks: each line joins the block above it when close below it, overlapping it and of about its size. */
    private fun blocks(lines: List<Line>): List<List<Line>> {
        val blocks = ArrayList<MutableList<Line>>()
        val byY = lines.sortedBy { it.baseline }
        val rank: MutableMap<Line, Int> = HashMap<Line, Int>().also { m -> byY.forEachIndexed { i, l -> m[l] = i } }
        val textRight = lines.maxOfOrNull { it.x1 } ?: 0.0
        // The gutter between columns: what's left of the gap between [a] and [b] beside
        // the lines near [l] (up to a line across it, a heading over both columns),
        // still half an em wide, with lines on both sides.
        fun gutter(l: Line, a: Double, b: Double): Boolean {
            val i0 = rank.getValue(l)
            // Each way on its own (a title above both columns narrows nothing below).
            return intArrayOf(-1, 1).any { dir ->
                var lo = a; var hi = b
                var left = 0; var right = 0
                var i = i0 + dir
                while (i in byY.indices && abs(byY[i].baseline - l.baseline) < l.size * 6) {
                    val o = byY[i]
                    i += dir
                    when {
                        o.x1 <= lo -> left++
                        o.x0 >= hi -> right++
                        o.x0 < lo && o.x1 < hi -> { lo = o.x1; left++ }
                        o.x0 > lo && o.x1 > hi -> { hi = o.x0; right++ }
                        else -> break
                    }
                }
                hi - lo > l.size * 0.5 && left >= 2 && right >= 2
            }
        }
        // Lines come in baseline order, so a block whose last line is far above can't take another:
        // only the blocks near enough are looked at, and each block's extent is kept as it grows.
        val maxSize = lines.maxOfOrNull { it.size } ?: 0.0
        val reach = maxSize * 4 + 1
        val active = ArrayList<MutableList<Line>>()
        // Per block: least x0, greatest x1, least and greatest center, greatest x0.
        val ext: MutableMap<Line, DoubleArray> = HashMap() // by the block's first line
        fun grow(b: MutableList<Line>, l: Line) {
            val c = (l.x0 + l.x1) / 2
            val e = ext.getOrPut(b.first()) { doubleArrayOf(l.x0, l.x1, c, c, l.x0) }
            e[0] = min(e[0], l.x0); e[1] = max(e[1], l.x1); e[2] = min(e[2], c); e[3] = max(e[3], c); e[4] = max(e[4], l.x0)
        }
        for (l in lines.sortedWith(compareBy<Line> { it.baseline }.thenBy { it.x0 })) {
            var target: MutableList<Line>? = null
            active.removeAll { it.last().baseline < l.baseline - reach }
            for (b in active.asReversed()) {
                val last = b.last()
                val e = ext.getValue(b.first())
                val gap = l.top - last.bottom
                val overlap = min(l.x1, e[1]) - max(l.x0, e[0])
                val sizeOk = l.size / last.size in 0.7..1.43
                // Another piece of a line in this block (after a wide gap, a tab) joins it, but not a
                // column's line beside the other column's (a bullet or a number beside its text leaves a
                // gap down the list too, but has no column on its left). Far apart, only after a short
                // piece (a table's rows without rulings) or up to the text's right edge (a right tab
                // stop), not after a paragraph's line (a caption beside it).
                // (The block's lines are in baseline order: only those at its end can share this line's row.)
                val sameRow = b.asReversed().asSequence().takeWhile { o -> o.baseline > l.baseline - maxSize * 0.3 - 1 }.any { o ->
                    abs(o.baseline - l.baseline) < o.size * 0.3 && o.x1 <= l.x0 + o.size && run {
                        val far = l.x0 - o.x1 >= max(o.size, l.size) * 6
                        (!far || o.x1 - o.x0 < o.size * 15 || l.x1 > textRight - l.size) &&
                            !((far || max(l.x1 - l.x0, o.x1 - o.x0) > l.size * 15 && o.x1 - o.x0 > o.size * 4) && gutter(l, o.x1, l.x0))
                    }
                }
                if (sameRow) { target = b; break }
                if (abs(l.baseline - last.baseline) < last.size * 0.3) continue
                // A line under a row of separate labels (under pictures), reaching under another of them, follows none
                // (raised or lowered pieces of a formula, smaller than the line, aren't labels).
                fun underRow() = last.size > l.size * 0.8 &&
                    active.any { o -> o !== b && abs(o.last().baseline - last.baseline) < last.size * 0.3 && l.x0 < o.last().x1 && l.x1 > o.last().x0 }
                // Left-aligned text under centered lines (an author's name and address) starts another block: a line
                // off the block's center, starting well left of it, or under lines centered on one another.
                val bx0 = e[0]; val bx1 = e[1]
                val stacked = b.size >= 2 && e[3] - e[2] < l.size * 0.5 && e[4] - bx0 > l.size
                val offCenter = abs((l.x0 + l.x1) / 2 - (bx0 + bx1) / 2) > l.size
                val outLeft = offCenter && (stacked || l.x0 < bx0 - l.size * 2)
                if (gap < max(l.size, last.size) * 1.0 && gap > -last.size * 0.5 && overlap > -l.size * 0.5 && sizeOk && !outLeft && !underRow()) { target = b; break }
            }
            if (target == null) { target = mutableListOf(l); blocks += target; active += target } else target += l
            grow(target, l)
        }
        // Lines in rows (pieces of one line, after a gap, share its row), each row in x order.
        return blocks.map { b ->
            val sorted = b.sortedBy { it.baseline }
            var row = 0
            val rowOf: MutableMap<Line, Int> = HashMap()
            for ((i, l) in sorted.withIndex()) {
                if (i > 0 && l.baseline - sorted[i - 1].baseline > min(l.size, sorted[i - 1].size) * 0.3) row++
                rowOf[l] = row
            }
            sorted.sortedWith(compareBy<Line> { rowOf[it] }.thenBy { it.x0 })
        }
    }

    /**
     * Reading order: cut the region along an empty vertical band crossing it all
     * (columns, kept side by side as one [Item.Columns]), else along its widest
     * empty horizontal band (read top to bottom), and so on in each part.
     */
    private fun order(items: List<Item>, depth: Int = 0): List<Item> {
        if (items.size <= 1 || depth > 40) return items.sortedBy { it.y0 }
        // Vertical cut: the widest x gap crossing all items.
        val byX = items.sortedBy { it.x0 }
        var reach = byX[0].x1
        var best: Pair<Int, Double>? = null
        for (i in 1 until byX.size) {
            val gap = byX[i].x0 - reach
            if (best == null || gap > best.second) best = i to gap
            reach = max(reach, byX[i].x1)
        }
        /** The parts either side of the vertical cut, side by side, if they run side by side. */
        fun columns(): List<Item>? {
            val l = byX.subList(0, best!!.first); val r = byX.subList(best.first, byX.size)
            // Columns run side by side: most of the smaller side's items share heights with the other's.
            // Items to the right of others but stacked between them (labels and their formulas) aren't columns.
            val (small, big) = if (l.size <= r.size) l to r else r to l
            val beside = small.count { s -> big.any { b -> min(s.y1, b.y1) - max(s.y0, b.y0) > 0 } }
            if (l.isEmpty() || r.isEmpty() || beside < small.size * 0.5) return null
            fun parts(side: List<Item>) = order(side, depth + 1).let { (it.singleOrNull() as? Item.Columns)?.parts ?: listOf(it) }
            return listOf(Item.Columns(parts(l) + parts(r)))
        }
        // Text needs a clear gap; pictures alone may touch (a row of them).
        val minGap = if (items.all { it is Item.Picture }) -2.0 else 9.0
        if (best != null && best.second > minGap) columns()?.let { return it }
        val byY = items.sortedBy { it.y0 }
        var bottom = byY[0].y1
        var bestY: Pair<Int, Double>? = null
        for (i in 1 until byY.size) {
            val gap = byY[i].y0 - bottom
            if (gap > 0 && (bestY == null || gap > bestY.second)) bestY = i to gap
            bottom = max(bottom, byY[i].y1)
        }
        if (bestY != null) {
            val cut = byY[bestY.first].y0
            val (t, b) = items.partition { it.y1 <= cut + 0.01 }
            if (t.isNotEmpty() && b.isNotEmpty()) return order(t, depth + 1) + order(b, depth + 1)
        }
        // Neither cut: parts that only touch (a line running up to the next column) still stand side by side,
        // or else one above the other.
        if (best != null && best.second > -2.0) columns()?.let { return it }
        var reachY = byY[0].y1
        var touch: Pair<Int, Double>? = null
        for (i in 1 until byY.size) {
            val gap = byY[i].y0 - reachY
            if (gap > -2.0 && (touch == null || gap > touch.second)) touch = i to gap
            reachY = max(reachY, byY[i].y1)
        }
        if (touch != null) return order(byY.subList(0, touch.first), depth + 1) + order(byY.subList(touch.first, byY.size), depth + 1)
        return byY
    }

    // ---- paragraphs -----------------------------------------------------------

    /** A line's text with a space where a gap was left for one. */
    private fun spaced(l: Line): String {
        val sb = StringBuilder()
        var prev: PdfChar? = null
        for (c in l.chars) {
            if (prev != null && !c.isSpace && !prev.isSpace && c.x - (prev.x + prev.width) > c.size * 0.2) sb.append(' ')
            sb.append(c.text); prev = c
        }
        return sb.toString()
    }

    /** Where the text of a line opening with a list label (a bullet, "1.", "(a)") starts, past the label; null if it has none. */
    private fun textAfterLabel(row: List<Line>): Double? {
        val chars = row.flatMap { it.chars }
        val label = StringBuilder()
        var i = 0
        while (i < chars.size && label.length <= 5) {
            val c = chars[i]
            if (c.isSpace || c.text.isBlank()) break
            if (i > 0) { val p = chars[i - 1]; if (c.x - (p.x + p.width) > c.size * 0.25) break }
            label.append(c.text); i++
        }
        if (label.isEmpty() || !LABEL.matches(label)) return null
        while (i < chars.size && (chars[i].isSpace || chars[i].text.isBlank())) i++
        return chars.getOrNull(i)?.x
    }

    private val LABEL = Regex("([•●○◦▪■□◆◇▶▷►‣⁃∙·\\-–—※✓✔➢➤]|\\(?\\d{1,3}[.)]|\\(?[a-zA-Z가-힣ㄱ-ㅎ][.)]|[①-⑳]|[ⅰ-ⅹⅠ-Ⅹ][.)]?)")

    private val BULLET = Regex("^\\s*([•●○◦▪■□◆◇▶▷►‣⁃∙·\\-–—※✓✔➢➤]|\\(?\\d{1,3}[.)]|\\(?[a-zA-Z가-힣ㄱ-ㅎ][.)]|[①-⑳]|[ⅰ-ⅹⅠ-Ⅹ][.)]?)\\s")

    /**
     * A block's lines into paragraphs, each with the vertical range it covers.
     * A paragraph ends where the spacing grows, a line ends well short of the
     * block's right edge, the next line is indented, starts a list item, or its
     * size or weight changes.
     */
    /** A paragraph's line box: its baseline pitch, or for one line about the text's own height. */
    private fun lineBox(pitch: Double?, size: Double) = pitch ?: (size * 1.2)

    private fun paragraphs(
        lines: List<Line>, colLeft: Double, colRight: Double, rulings: List<Ruling>, wrapRight: Double = colRight,
        fills: List<io.github.baeseungwon1010.officecanvas.pdf.PdfRect> = emptyList(), hyphens: Hyphens? = null, inCell: Boolean = false
    ): List<Pair<ConvParagraph, Pair<Double, Double>>> {
        // Pieces of one line join it (the pieces of a line split at a wide gap, e.g. a tab).
        val rows = ArrayList<MutableList<Line>>()
        for (l in lines) {
            val r = rows.lastOrNull()
            if (r != null && abs(r.last().baseline - l.baseline) < l.size * 0.3) r += l else rows += mutableListOf(l)
        }
        // A table of contents' lines: the dots leading to the page number go, filling a right tab's space instead.
        val leaders = HashMap<List<Line>, Char>()
        for (i in rows.indices) leaderSplit(rows[i])?.let { (row, c) -> rows[i] = row; leaders[row] = c }
        val blockLeft = rows.minOf { r -> r.first().x0 }
        val blockRight = rows.maxOf { r -> r.last().x1 }
        val pitches = rows.zipWithNext { a, b -> b.first().baseline - a.first().baseline }.filter { it > 0 }
        val typicalPitch = pitches.sorted().getOrNull(pitches.size / 2)
        // Between the lines of a paragraph (in a block of short paragraphs most pitches are between them).
        val tightPitch = rows.zipWithNext { a, b -> b.first().baseline - a.first().baseline to a.first().size }.filter { (p, s) -> p >= s }.minOfOrNull { it.first }
        // No line comes near the right edge the text could have run to: the widest line is no measure,
        // and a line ending a sentence or a statement there (a listing's) ended where it was ended. (Text
        // in a box drawn without lines wraps at its unseen edge: those lines run on.)
        val unwrapped = rows.all { r -> wrapRight - r.last().x1 > r.last().size * 6 }
        val groups = ArrayList<MutableList<MutableList<Line>>>()
        for ((i, row) in rows.withIndex()) {
            val g = groups.lastOrNull()
            val prev = rows.getOrNull(i - 1)
            val start = g == null || prev == null || run {
                val first = row.first()
                val pf = prev.first()
                val pitch = first.baseline - pf.baseline
                val size = first.size
                val bigGap = typicalPitch != null && pitch > typicalPitch * 1.35 && pitch > size * 1.6 ||
                    // A little more space than between lines (spacing after a paragraph) after a sentence's end,
                    // neither line set taller by bigger text in it. (Not in a cell: its lines' pitch varies.)
                    !inCell && tightPitch != null && pitch > tightPitch + max(1.5, size * 0.15) &&
                    prev.last().text.trimEnd().lastOrNull()?.let { it in SENTENCE_END } == true &&
                    (prev + row).all { l -> l.chars.all { it.size <= size * 1.15 } }
                // The line before ended though this line's first word would have fitted after it.
                // (A word ends at a space drawn or at a gap left for one.)
                val word = ArrayList<PdfChar>()
                for (c in first.chars) {
                    if (c.isSpace || c.text.isBlank()) break
                    val p = word.lastOrNull()
                    if (p != null && c.x - (p.x + p.width) > c.size * 0.2) break
                    word += c
                }
                val firstWord = if (word.isEmpty()) size else word.last().x + word.last().width - word.first().x
                // Right to left, the same on the other side: a line starts at the right and ends short at the left.
                val rtl = rowRtl(row) && rowRtl(prev)
                val rtlWord = if (!rtl) 0.0 else {
                    val w = ArrayList<PdfChar>()
                    for (c in row.last().chars.asReversed()) {
                        if (c.isSpace || c.text.isBlank()) break
                        val n = w.lastOrNull()
                        if (n != null && n.x - (c.x + c.width) > c.size * 0.2) break
                        w += c
                    }
                    if (w.isEmpty()) size else w.first().x + w.first().width - w.last().x
                }
                val shortPrev = if (rtl) prev.first().x0 - colLeft > rtlWord + size * 0.6 && prev.first().x0 > blockLeft + size * 0.5 || prev.first().x0 > blockLeft + size * 4
                    else wrapRight - prev.last().x1 > firstWord + size * 0.6 && (prev.last().x1 < blockRight - size * 0.5 || unwrapped && (prev.last().text.trimEnd().lastOrNull()?.let { it in STATEMENT_END } == true || mathy(prev) || mathy(row))) ||
                    // Well short of the widest line, with room there for the next line's first word (a long one,
                    // as Korean words are, wrapped to the next line; one as long as a line, a link or a rule of
                    // underscores, says nothing).
                    blockRight - prev.last().x1 > if (firstWord > size * 8) size * 4 else max(size * 4, firstWord + size * 0.6)
                // A list item's next line starts under its text, past the label: still the item.
                val hangs = !rtl && textAfterLabel(prev)?.let { abs(first.x0 - it) <= size * 0.6 } == true
                val indented = if (rtl) row.last().x1 < blockRight - size * 0.8 && prev.last().x1 >= blockRight - size * 0.3
                    else !hangs && first.x0 > blockLeft + size * 0.8 && pf.x0 <= blockLeft + size * 0.3
                val bullet = BULLET.containsMatchIn(row.joinToString(" ") { spaced(it) })
                // Code doesn't wrap: each line of a monospaced listing is its own.
                val code = first.chars.first().font.monospace && pf.chars.first().font.monospace
                // A heading set bold over or under text that isn't: a line all bold beside one that isn't; or a
                // run-in heading, a line starting bold after a sentence's end. (Words made bold in a paragraph
                // go on from the line before.)
                val runIn = first.chars.first().font.bold && !pf.chars.first().font.bold && first.chars.count { it.font.bold } * 2 > first.chars.size &&
                    prev.last().text.trimEnd().lastOrNull()?.let { it in STATEMENT_END } == true
                val styleChange = abs(first.size - pf.size) > 0.6 || allBold(first)?.let { b -> allBold(pf)?.let { it != b } } == true || runIn
                bigGap || shortPrev || indented || bullet || styleChange || code || prev in leaders
            }
            if (start) groups += mutableListOf(row) else g!! += row
        }
        val out = ArrayList<Pair<ConvParagraph, Pair<Double, Double>>>()
        var prevBottom: Double? = null
        var prevBase: Double? = null
        for ((gi, g) in groups.withIndex()) {
            val runs = ArrayList<ConvRun>()
            val tabs = ArrayList<Double>()
            val rightTabs = ArrayList<Double>()
            val rtl = PdfScripts.mostlyRtl(g.joinToString("") { r -> r.joinToString("") { it.text } })
            for ((k, row0) in g.withIndex()) {
                // Right to left, the pieces of a line are read from the right.
                val row = if (rtl) row0.asReversed() else row0
                if (k > 0) {
                    // Lines of one paragraph join with a space (a hyphen at a line's end joins the word).
                    val last = runs.lastOrNull()
                    if (last != null) {
                        val t = last.text
                        val narrow = blockRight - blockLeft < row.first().size * 4
                        if (t.endsWith("-") && t.length > 1 && t[t.length - 2].isLetter() && row.first().text.firstOrNull()?.isLowerCase() == true) {
                            // (Unless it is the word's own: then it stays, the words joined at it.)
                            val left = t.dropLast(1).takeLastWhile { it.isLetter() }
                            val right = row.first().text.takeWhile { it.isLetter() }
                            if (hyphens?.drops(left, right) != false) runs[runs.size - 1] = last.copyText(t.dropLast(1))
                        }
                        // A column a few characters wide wraps between characters.
                        else if (narrow) {}
                        else if (!t.endsWith(" ")) runs[runs.size - 1] = last.copyText("$t ")
                    }
                }
                for ((j, piece) in row.withIndex()) {
                    if (j > 0) {
                        // A wide gap mid-line: a tab.
                        val last = runs.lastOrNull()
                        if (last != null) runs[runs.size - 1] = last.copyText(last.text.trimEnd() + "\t")
                        // The last piece ending at the column's edge is right-aligned there (at its end, the left, right to left).
                        if (rtl) {
                            if (j == row.size - 1 && piece.x0 < colLeft + piece.size * 0.5) rightTabs += colRight - max(piece.x0, colLeft)
                            else tabs += colRight - piece.x1
                        } else if (j == row.size - 1 && (piece.x1 > colRight - piece.size * 0.5 || row0 in leaders)) rightTabs += min(piece.x1, colRight) - colLeft
                        else tabs += piece.x0 - colLeft
                    }
                    runs(piece, rulings, runs, rtl)
                }
            }
            val firstRow = g.first(); val first = firstRow.first()
            val others = g.drop(1)
            // Where the text starts: spaces before it (code indented with them) are dropped, so they indent it.
            fun start(l: Line) = l.chars.firstOrNull { !it.isSpace && it.text.isNotBlank() }?.x ?: l.x0
            val left = (if (others.isNotEmpty()) others.minOf { start(it.first()) } else start(first)) - colLeft
            val firstLine = start(first) - colLeft - left
            val rights = g.map { it.last().x1 }
            val lefts = g.map { start(it.first()) }
            val colW = colRight - colLeft
            val center = (lefts.first() + rights.first()) / 2
            val align = if (rtl) rtlAlign(g, colLeft, colRight) else when {
                g.size == 1 && abs(center - (colLeft + colRight) / 2) < first.size * 1.5 && lefts.first() - colLeft > first.size * 2 -> ConvAlign.CENTER
                g.size == 1 && colRight - rights.first() < first.size * 1.0 && lefts.first() - colLeft > colW * 0.3 -> ConvAlign.RIGHT
                g.size > 1 && g.all { r -> abs((r.first().x0 + r.last().x1) / 2 - center) < first.size } && lefts.distinct().size > 1 && lefts.first() - colLeft > first.size * 2 -> ConvAlign.CENTER
                g.size > 2 && rights.dropLast(1).let { rs -> rs.max() - rs.min() < first.size * 0.5 } -> ConvAlign.JUSTIFY
                else -> ConvAlign.LEFT
            }
            // A fill behind the paragraph's text (a bar, a band) shades it.
            val textX0 = g.minOf { it.first().x0 }; val textX1 = g.maxOf { it.last().x1 }
            // (One box may hold several paragraphs: a code block, a note.)
            val lastBase = g.last().first().baseline
            val shade = fills.filter { f -> f.x <= textX0 + 1 && f.x + f.w >= textX1 - 1 && f.y <= first.baseline - first.size * 0.5 && f.y + f.h >= lastBase }
                .minByOrNull { it.w * it.h }
            // A shaded line on its own the usual pitch from the one before or after, on a band that tall (a code
            // listing's), is as tall as that pitch, not set apart by space before it, which the shading wouldn't fill.
            val steps = listOfNotNull(prevBase?.let { first.baseline - it }, groups.getOrNull(gi + 1)?.let { it.first().first().baseline - g.last().first().baseline })
            val pitch = g.zipWithNext { a, b -> b.first().baseline - a.first().baseline }.filter { it > 0 }.sorted().let { it.getOrNull(it.size / 2) }
                ?: typicalPitch?.takeIf { t -> shade != null && shade.h > t * 0.9 && steps.any { abs(it - t) < t * 0.08 } && t < first.size * 2.5 }
            val box = lineBox(pitch, g.maxOf { r -> r.maxOf { it.size } })
            // The paragraph's box: its first baseline at 80 % of its first line box, its last 20 % above the bottom.
            val boxTop = first.baseline - box * 0.8
            val boxBottom = g.last().first().baseline + box * 0.2
            val spaceBefore = prevBottom?.let { (boxTop - it).coerceAtLeast(0.0) } ?: 0.0
            // Shading starts at the indent: a shaded line indented in its box starts at the box, its text a first-line indent in.
            val shadeLeft = shade?.let { it.x - colLeft }?.takeIf { g.size == 1 && it < left && align == ConvAlign.LEFT }
            // Right to left, the indents are from the right: the paragraph's start.
            val rtlStart = if (rtl) (if (others.isNotEmpty()) others.minOf { colRight - it.last().x1 } else colRight - firstRow.last().x1) else 0.0
            val para = if (rtl) ConvParagraph(
                runs.filter { it.text.isNotEmpty() }.let { trimEnd(it) },
                align,
                leftIndent = if (align == ConvAlign.CENTER || align == ConvAlign.RIGHT) 0.0 else rtlStart.coerceIn(0.0, colW * 0.5),
                rightIndent = if (align == ConvAlign.RIGHT) (g.minOf { it.first().x0 } - colLeft).coerceIn(0.0, colW * 0.5) else 0.0,
                firstLine = if (align == ConvAlign.CENTER || align == ConvAlign.RIGHT) 0.0 else (colRight - firstRow.last().x1) - rtlStart,
                spaceBefore = spaceBefore,
                lineHeight = box,
                tabs = tabs.map { roundHalfUp(it * 2) / 2.0 }.distinct().sorted(),
                shading = shade?.color,
                rightTabs = rightTabs.map { roundHalfUp(it * 2) / 2.0 }.distinct().sorted(),
                rtl = true
            ) else ConvParagraph(
                runs.filter { it.text.isNotEmpty() }.let { trimEnd(it) },
                align,
                // A centered or right-aligned paragraph is placed by its alignment, not an indent.
                leftIndent = if (align == ConvAlign.CENTER || align == ConvAlign.RIGHT) 0.0 else (shadeLeft ?: left).coerceAtLeast(-colLeft),
                rightIndent = if (align == ConvAlign.RIGHT) (colRight - rights.max()).coerceIn(0.0, colW * 0.5) else 0.0,
                firstLine = if (align == ConvAlign.CENTER || align == ConvAlign.RIGHT) 0.0 else firstLine + (shadeLeft?.let { left - it.coerceAtLeast(-colLeft) } ?: 0.0),
                spaceBefore = spaceBefore,
                lineHeight = box,
                tabs = tabs.map { roundHalfUp(it * 2) / 2.0 }.distinct().sorted(),
                shading = shade?.color,
                rightTabs = rightTabs.map { roundHalfUp(it * 2) / 2.0 }.distinct().sorted(),
                leader = g.firstNotNullOfOrNull { leaders[it] }
            )
            para.runsOn = !rtl && g.last().last().x1 >= blockRight - g.last().last().size * 0.5
            out += para to (boxTop to boxBottom)
            prevBottom = boxBottom
            prevBase = g.last().first().baseline
        }
        return out
    }

    private fun trimEnd(runs: List<ConvRun>): List<ConvRun> {
        if (runs.isEmpty()) return runs
        val last = runs.last()
        return runs.dropLast(1) + last.copyText(last.text.trimEnd())
    }

    /**
     * [row] without the dots leading to the page number it ends in (a table of contents' line), the
     * number a piece of its own, and the character the dots were; null for another line. The number
     * is short and has a digit or is a roman one; the dots run three times the text's size at least.
     */
    private fun leaderSplit(row: List<Line>): Pair<MutableList<Line>, Char>? {
        if (rowRtl(row)) return null
        val chars = row.flatMap { it.chars }
        fun dot(c: PdfChar) = c.text.isNotEmpty() && c.text.all { it in LEADER_DOTS }
        var end = chars.size
        while (end > 0 && chars[end - 1].text.isBlank()) end--
        var k = end
        while (k > 0 && end - k < 8 && chars[k - 1].text.isNotBlank() && !dot(chars[k - 1])) k--
        val number = chars.subList(k, end).joinToString("") { it.text }
        if (number.isEmpty() || !(number.any { it.isDigit() } || ROMAN.matches(number))) return null
        val numStart = k
        var dots = 0
        while (k > 0 && (dot(chars[k - 1]) || chars[k - 1].text.isBlank())) { if (dot(chars[k - 1])) dots++; k-- }
        if (dots < 4 || k == 0) return null
        val first = chars.subList(k, numStart).first { dot(it) }
        if (chars[numStart].x - (chars[k - 1].x + chars[k - 1].width) < first.size * 3) return null
        val kept = chars.subList(0, k).toHashSet()
        val out = row.mapNotNull { l -> l.chars.filter { it in kept }.takeIf { it.isNotEmpty() }?.let { Line(it, l.baseline) } }.toMutableList()
        out += Line(chars.subList(numStart, end), row.last().baseline)
        return out to (if (first.text.first() in "·∙") '·' else '.')
    }

    /** A line that is a formula, or mostly one (three words at most beside it): one line of a derivation
     *  is set on a line of its own. (Prose with a sign in it goes on.) */
    private fun mathy(row: List<Line>): Boolean {
        val text = row.joinToString(" ") { it.text }
        return text.any { it in MATH_SIGNS } && text.split(' ').count { w -> w.count { it.isLetter() } >= 3 } <= 3
    }

    private fun rowRtl(row: List<Line>) = PdfScripts.mostlyRtl(row.joinToString("") { it.text })

    /**
     * A right-to-left paragraph's alignment, by its start and end: [ConvAlign.LEFT] is flush
     * at the right (its start), [ConvAlign.RIGHT] flush at the left, as a word processor takes
     * left and right in such a paragraph.
     */
    private fun rtlAlign(g: List<List<Line>>, colLeft: Double, colRight: Double): ConvAlign {
        val size = g.first().first().size
        val lefts = g.map { it.first().x0 }; val rights = g.map { it.last().x1 }
        val center = (lefts.first() + rights.first()) / 2
        return when {
            g.size == 1 && abs(center - (colLeft + colRight) / 2) < size * 1.5 && colRight - rights.first() > size * 2 -> ConvAlign.CENTER
            g.size == 1 && lefts.first() - colLeft < size && colRight - rights.first() > (colRight - colLeft) * 0.3 -> ConvAlign.RIGHT
            g.size > 1 && g.all { r -> abs((r.first().x0 + r.last().x1) / 2 - center) < size } && rights.distinct().size > 1 && colRight - rights.first() > size * 2 -> ConvAlign.CENTER
            g.size > 2 && lefts.dropLast(1).let { ls -> ls.max() - ls.min() < size * 0.5 } -> ConvAlign.JUSTIFY
            else -> ConvAlign.LEFT
        }
    }

    private fun ConvRun.copyText(t: String, rtl: Boolean = this.rtl) = ConvRun(t, font, size, bold, italic, underline, color, script, field, spacing, scale, mono, serif, rtl, csFont)

    // ---- tables -----------------------------------------------------------------

    /** Indices i of the intervals [v[i], v[i + 1]] of ascending [v] that hold [x], ends included: one, or two on an edge. */
    internal fun span(v: List<Double>, x: Double): IntRange {
        var lo = 0; var hi = v.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (v[m] < x) lo = m + 1 else hi = m }
        if (lo == v.size || v.size < 2) return IntRange.EMPTY
        if (lo == 0) return if (v[0] == x) 0..0 else IntRange.EMPTY
        return (lo - 1)..(if (v[lo] == x && lo < v.size - 1) lo else lo - 1)
    }

    /** Lines by where they sit down the page, to find those in an area quickly. */
    private class LineIndex(lines: List<Line>) {
        private val byY = lines.withIndex().sortedBy { it.value.baseline - it.value.size * 0.3 }
        private val keys = DoubleArray(byY.size) { byY[it].value.baseline - byY[it].value.size * 0.3 }

        /** The lines whose middle is in [xa]..[xb] and whose body is in [ya]..[yb], in their original order. */
        fun within(xa: Double, xb: Double, ya: Double, yb: Double): List<Line> {
            var lo = 0; var hi = keys.size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (keys[m] < ya) lo = m + 1 else hi = m }
            val found = ArrayList<IndexedValue<Line>>()
            var i = lo
            while (i < keys.size && keys[i] <= yb) { val l = byY[i].value; if ((l.x0 + l.x1) / 2 in xa..xb) found += byY[i]; i++ }
            return found.sortedBy { it.index }.map { it.value }
        }
    }

    /** Most grid cells a ruled table may have; and fills times cells checked for cell shading. */
    private const val MAX_CELLS = 10_000
    private const val MAX_FILL_CHECKS = 20_000_000L
    /** Pieces of text the search for tables without rules may look at on a page. */
    private const val MAX_STREAM_WORK = 20_000_000L
    /** Word's own limit. */
    private const val MAX_COLUMNS = 63

    /** The last index i with v[i] <= x, or -1. */
    private fun lastAtMost(v: List<Double>, x: Double): Int {
        var lo = 0; var hi = v.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (v[m] <= x) lo = m + 1 else hi = m }
        return lo - 1
    }

    /** A ruled table found on the page: its grid lines and what falls in it. */
    class TableGrid(
        val xs: List<Double>, val ys: List<Double>, val hs: List<Ruling>, val vs: List<Ruling>, val fills: List<io.github.baeseungwon1010.officecanvas.pdf.PdfRect>,
        /** How far from each grid line a ruling may lie and still be on it (wider where two lines were made one). */
        val xTol: List<Double> = xs.map { 1.5 }, val yTol: List<Double> = ys.map { 1.5 }
    ) {
        val x0 = xs.first(); val x1 = xs.last(); val y0 = ys.first(); val y1 = ys.last()
        val lines = ArrayList<Line>()
        /** Tables inside this one's cells. */
        val children = ArrayList<TableGrid>()
        /** This table and those nested in it. */
        fun nested(): List<TableGrid> = listOf(this) + children.flatMap { it.nested() }
        fun encloses(o: TableGrid) = x0 <= o.x0 + 1 && x1 >= o.x1 - 1 && y0 <= o.y0 + 1 && y1 >= o.y1 - 1 && (x1 - x0) * (y1 - y0) > (o.x1 - o.x0) * (o.y1 - o.y0)
        val pictures = ArrayList<ConvImage>()

        fun build(colLeft: Double, colRight: Double, rulings: List<Ruling>, spaceBefore: Double, hyphens: Hyphens? = null): ConvTable {
            val nr = ys.size - 1; val nc = xs.size - 1
            // The rulings on each grid line, and the lines in each grid cell (a line on a
            // cell edge is in both cells), found once rather than for every cell.
            val vAt = xs.mapIndexed { k, x -> vs.filter { abs(it.x0 - x) < xTol[k] } }
            val hsByY = hs.withIndex().sortedBy { it.value.y0 }
            val hAt = ys.mapIndexed { k, y -> near(hsByY, y, yTol[k]) }
            val inCell: MutableMap<Int, MutableList<Int>> = HashMap()
            for ((i, l) in lines.withIndex()) {
                val cx = (l.x0 + l.x1) / 2; val cy = l.baseline - l.size * 0.3
                for (r in span(ys, cy)) for (c in span(xs, cx)) inCell.getOrPut(r * nc + c) { ArrayList(2) } += i
            }
            // Cells merge where the ruling between them is missing.
            fun vCovered(c: Int, ya: Double, yb: Double) = covered(vAt[c].map { it.y0 to it.y1 }, ya, yb)
            fun hCovered(r: Int, xa: Double, xb: Double) = covered(hAt[r].map { it.x0 to it.x1 }, xa, xb)
            val owner = Array(nr) { IntArray(nc) { -1 } }
            val cells = ArrayList<IntArray>() // r, c, rowSpan, colSpan
            for (r in 0 until nr) for (c in 0 until nc) {
                if (owner[r][c] >= 0) continue
                var cs = 1
                while (c + cs < nc && !vCovered(c + cs, ys[r], ys[r + 1]) && owner[r][c + cs] < 0) cs++
                var rs = 1
                while (r + rs < nr && (c until c + cs).all { k -> !hCovered(r + rs, xs[k], xs[k + 1]) && owner[r + rs][k] < 0 }) rs++
                for (rr in r until r + rs) for (cc in c until c + cs) owner[rr][cc] = cells.size
                cells += intArrayOf(r, c, rs, cs)
            }
            // Fills that could shade a cell: in the table and not wider than it. (So many against
            // so many cells is a crafted page; it goes unshaded.)
            val cellFills = fills.filter { f -> f.w < (x1 - x0) * 1.05 && f.x < x1 && f.x + f.w > x0 && f.y < y1 && f.y + f.h > y0 }
                .takeIf { it.size.toLong() * cells.size <= MAX_FILL_CHECKS }.orEmpty()
            val out = cells.map { (r, c, rs, cs) ->
                val cx0 = xs[c]; val cx1 = xs[c + cs]; val cy0 = ys[r]; val cy1 = ys[r + rs]
                val inside = HashSet<Int>().also { set -> for (rr in r until r + rs) for (cc in c until c + cs) inCell[rr * nc + cc]?.let { set += it } }.sorted().map { lines[it] }
                // Paragraphs and pictures in the cell, top to bottom.
                val placed = ArrayList<Pair<Double, ConvBlock>>()
                for (b in blocks(inside)) {
                    var first = true
                    for ((p, bounds) in paragraphs(b, cx0 + 1.5, cx1 - 1.5, rulings, hyphens = hyphens, inCell = true)) {
                        placed += bounds.first to (if (first) p.withSpaceBefore(0.0) else p).also { it.at = doubleArrayOf(cx0 + 1.5, bounds.first, cx1 - 1.5, bounds.second) }
                        first = false
                    }
                }
                for (p in pictures) if (p.x + p.width / 2 in cx0..cx1 && p.y + p.height / 2 in cy0..cy1) {
                    placed += p.y to ConvParagraph(emptyList(), ConvAlign.CENTER, image = ConvImage(p.data, p.png, p.pixelWidth, p.pixelHeight,
                        min(p.width, cx1 - cx0 - 2), p.height * min(1.0, (cx1 - cx0 - 2) / p.width), 0.0, 0.0))
                }
                // Tables in the cell, each built in it.
                for (t in children) if ((t.x0 + t.x1) / 2 in cx0..cx1 && (t.y0 + t.y1) / 2 in cy0..cy1) placed += t.y0 to t.build(cx0 + 1.5, cx1 - 1.5, rulings, 0.0, hyphens)
                val blocks = placed.sortedBy { it.first }.map { it.second }
                // Vertical position of the text in the cell.
                val textTop = inside.minOfOrNull { it.top }; val textBottom = inside.maxOfOrNull { it.bottom }
                val vAlign = if (textTop == null || textBottom == null) 0 else {
                    val above = textTop - cy0; val below = cy1 - textBottom
                    when { abs(above - below) < max(3.0, (cy1 - cy0) * 0.1) && above > 4 -> 1; below < above * 0.4 -> 2; else -> 0 }
                }
                val fill = cellFills.filter { f -> f.x <= cx0 + 2 && f.x + f.w >= cx1 - 2 && f.y <= cy0 + 2 && f.y + f.h >= cy1 - 2 && f.w < (x1 - x0) * 1.05 }
                    .minByOrNull { it.w * it.h }?.color?.takeIf { !isWhite(it) }
                fun border(found: Ruling?) = found?.takeIf { it.width > 0 }?.let { ConvBorder(it.width.coerceIn(0.25, 6.0), it.color) }
                fun hBorder(row: Int) = border(hAt[row].firstOrNull { it.x0 <= (cx0 + cx1) / 2 && it.x1 >= (cx0 + cx1) / 2 })
                fun vBorder(col: Int) = border(vAt[col].firstOrNull { it.y0 <= (cy0 + cy1) / 2 && it.y1 >= (cy0 + cy1) / 2 })
                ConvCell(r, c, rs, cs, blocks, fill, hBorder(r), hBorder(r + rs), vBorder(c), vBorder(c + cs), vAlign)
            }
            return ConvTable(x0 - colLeft, xs.zipWithNext { a, b -> b - a }, ys.zipWithNext { a, b -> b - a }, out, spaceBefore)
        }

        /** Rulings within [tol] of [y], in their order in [hs]; [sorted] is hs's indices by y. */
        private fun near(sorted: List<IndexedValue<Ruling>>, y: Double, tol: Double): List<Ruling> {
            var lo = 0; var hi = sorted.size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (sorted[m].value.y0 <= y - tol) lo = m + 1 else hi = m }
            val out = ArrayList<IndexedValue<Ruling>>()
            var i = lo
            while (i < sorted.size && sorted[i].value.y0 < y + tol) { if (abs(sorted[i].value.y0 - y) < tol) out += sorted[i]; i++ }
            return out.sortedBy { it.index }.map { it.value }
        }

        private fun covered(spans: List<Pair<Double, Double>>, a: Double, b: Double): Boolean {
            if (b - a <= 0) return true
            var have = 0.0
            for ((s, e) in spans) have += (min(e, b) - max(s, a)).coerceAtLeast(0.0)
            return have >= (b - a) * 0.6
        }
    }

    /**
     * Ruled tables: horizontal and vertical rulings that cross each other, in groups;
     * a group with at least two of each that holds text is a table whose columns and
     * rows are its distinct ruling positions.
     */
    private fun tables(rulings: List<Ruling>, lines: List<Line>, content: PdfPageContent): List<TableGrid> {
        val hs = merge(rulings.filter { it.horizontal }, true)
        val vs = merge(rulings.filter { !it.horizontal }, false)
        if (hs.size + vs.size > 20_000) return emptyList()
        if (vs.size < 2) {
            val open = if (hs.size >= 3) openTables(hs, lines, content) else emptyList()
            val taken = open.flatMapTo(HashSet()) { it.lines }
            return open + streamTables(lines.filter { it !in taken }, hs, content)
        }
        val linesIn = LineIndex(lines)::within
        // Union-find over crossings.
        val all = hs + vs
        val parent = IntArray(all.size) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        val tol = 2.0
        for ((i, h) in hs.withIndex()) for ((j, v) in vs.withIndex()) {
            if (v.x0 >= h.x0 - tol && v.x0 <= h.x1 + tol && h.y0 >= v.y0 - tol && h.y0 <= v.y1 + tol) {
                val a = find(i); val b = find(hs.size + j); if (a != b) parent[a] = b
            }
        }
        val boxed = joinCellBoxes(hs, vs, ::find) { a, b -> parent[a] = b }
        val groups = all.indices.groupBy { find(it) }
        val out = ArrayList<TableGrid>()
        for ((_, members) in groups) {
            val gh = members.filter { it < hs.size }.map { hs[it] }
            val gv = members.filter { it >= hs.size }.map { vs[it - hs.size] }
            if (gh.size < 2 || gv.size < 2) continue
            var xs = cluster(gv.map { it.x0 } + listOf(gh.minOf { it.x0 }, gh.maxOf { it.x1 }))
            var ys = cluster(gh.map { it.y0 } + listOf(gv.minOf { it.y0 }, gv.maxOf { it.y1 }))
            var xTol = xs.map { 1.5 }; var yTol = ys.map { 1.5 }
            // Cell boxes: the spaces between them closed up.
            if (members.any { it in boxed }) {
                val near = linesIn(xs.first(), xs.last(), ys.first(), ys.last())
                closeGaps(xs, near.map { (it.x0 + it.x1) / 2 }).let { (v, t) -> xs = v; xTol = t }
                closeGaps(ys, near.map { it.baseline - it.size * 0.3 }).let { (v, t) -> ys = v; yTol = t }
            }
            if (xs.size < 2 || ys.size < 2) continue
            val width = xs.last() - xs.first(); val height = ys.last() - ys.first()
            if (width < 20 || height < 8) continue
            // A grid of more cells than a word processor's table holds is a drawing (or a crafted page).
            if ((xs.size - 1).toLong() * (ys.size - 1) > MAX_CELLS || xs.size - 1 > MAX_COLUMNS) continue
            val inside = linesIn(xs.first(), xs.last(), ys.first(), ys.last())
            // A frame with nothing in it is a drawing, not a table.
            if (inside.isEmpty()) continue
            // Nor is a grid of mostly empty cells: a chart's gridlines, with a legend in one.
            val cells = (xs.size - 1) * (ys.size - 1)
            if (cells >= 12) {
                val used = inside.map { l ->
                    val cx = (l.x0 + l.x1) / 2; val cy = l.baseline - l.size * 0.3
                    lastAtMost(xs, cx) to lastAtMost(ys, cy)
                }.toSet().size
                if (used * 10 < cells) continue
            }
            val grid = TableGrid(xs, ys, gh, gv, content.rects, xTol, yTol)
            grid.lines += inside
            out += grid
        }
        // A frame around (most of) the page, if only divided across, is a page border;
        // a one-cell frame around a table is the table's box. A table inside another's
        // cell is built in that cell.
        val pageArea = content.width * content.height
        val kept = out.filter { t ->
            !(t.xs.size == 2 && ((t.x1 - t.x0) * (t.y1 - t.y0) > pageArea * 0.45 || t.ys.size == 2 && out.any { o -> o !== t && t.encloses(o) }))
        }
        // Each line in the smallest table around it.
        for (t in kept) t.lines.clear()
        val taken0: MutableMap<Line, Boolean> = HashMap()
        for (t in kept.sortedBy { (it.x1 - it.x0) * (it.y1 - it.y0) }) for (l in linesIn(t.x0, t.x1, t.y0, t.y1)) if (taken0.put(l, true) == null) t.lines += l
        // Each table under the smallest one around it.
        for (t in kept) kept.filter { o -> o !== t && o.encloses(t) }.minByOrNull { (it.x1 - it.x0) * (it.y1 - it.y0) }?.children?.add(t)
        for (t in kept) t.children.retainAll { c -> c.nested().any { it.lines.isNotEmpty() } }
        val ruled = kept.filter { t -> t.nested().any { it.lines.isNotEmpty() } && kept.none { o -> o !== t && o.encloses(t) } }
        val found = ruled + openTables(hs.filter { h -> ruled.none { t -> h.y0 >= t.y0 - 1 && h.y0 <= t.y1 + 1 && h.x0 >= t.x0 - 2 && h.x1 <= t.x1 + 2 } }, lines, content)
        val taken = HashSet<Line>().also { s -> for (t in found) for (n in t.nested()) s += n.lines }
        return found + streamTables(lines.filter { it !in taken }, hs, content)
    }

    /**
     * A table drawn as a box round each cell, the boxes a little apart (an HTML table's
     * cell spacing): the boxes don't cross, so each would be a table of its own. A box
     * (two rulings across and two down, closed) joins the box beside it when their facing
     * sides, within [CELL_SPACING] of each other, run alongside each other.
     */
    private fun joinCellBoxes(hs: List<Ruling>, vs: List<Ruling>, find: (Int) -> Int, union: (Int, Int) -> Unit): Set<Int> {
        val joined = HashSet<Int>()
        val members = (hs.indices + vs.indices.map { hs.size + it }).groupBy(find)
        // Rulings by position, to find those alongside a side quickly.
        val hByY = hs.indices.sortedBy { hs[it].y0 }; val hY = DoubleArray(hByY.size) { hs[hByY[it]].y0 }
        val vByX = vs.indices.sortedBy { vs[it].x0 }; val vX = DoubleArray(vByX.size) { vs[vByX[it]].x0 }
        fun from(keys: DoubleArray, k: Double): Int { var lo = 0; var hi = keys.size; while (lo < hi) { val m = (lo + hi) ushr 1; if (keys[m] < k) lo = m + 1 else hi = m }; return lo }
        fun overlap(a0: Double, a1: Double, b0: Double, b1: Double) = min(a1, b1) - max(a0, b0)
        // A neighbour's facing side starts and ends with this one, as cells in a row (or a
        // column) do. A frame round the whole table doesn't, nor does a box round this box.
        fun sameSpan(a0: Double, a1: Double, b0: Double, b1: Double) = abs(a0 - b0) <= 1.5 && abs(a1 - b1) <= 1.5
        for ((root, ms) in members) {
            if (ms.size != 4) continue
            val bh = ms.filter { it < hs.size }.map { hs[it] }; val bv = ms.filter { it >= hs.size }.map { vs[it - hs.size] }
            if (bh.size != 2 || bv.size != 2) continue
            val x0 = bv.minOf { it.x0 }; val x1 = bv.maxOf { it.x0 }; val y0 = bh.minOf { it.y0 }; val y1 = bh.maxOf { it.y0 }
            if (x1 - x0 < 4 || y1 - y0 < 4) continue
            // Closed: each side runs (nearly) the box's length.
            if (bh.any { overlap(it.x0, it.x1, x0, x1) < (x1 - x0) * 0.9 } || bv.any { overlap(it.y0, it.y1, y0, y1) < (y1 - y0) * 0.9 }) continue
            fun join(other: Int) { val a = find(root); val b = find(other); if (a != b) union(a, b); joined += ms }
            // Sides down: rulings down a little left of the left side or right of the right one.
            for ((x, dir) in listOf(x0 to -1, x1 to 1)) {
                var k = from(vX, x - CELL_SPACING)
                while (k < vX.size && vX[k] <= x + CELL_SPACING) {
                    val v = vs[vByX[k]]
                    if ((v.x0 - x) * dir > 0.3 && sameSpan(v.y0, v.y1, y0, y1)) join(hs.size + vByX[k])
                    k++
                }
            }
            for ((y, dir) in listOf(y0 to -1, y1 to 1)) {
                var k = from(hY, y - CELL_SPACING)
                while (k < hY.size && hY[k] <= y + CELL_SPACING) {
                    val h = hs[hByY[k]]
                    if ((h.y0 - y) * dir > 0.3 && sameSpan(h.x0, h.x1, x0, x1)) join(hByY[k])
                    k++
                }
            }
        }
        return joined
    }

    /**
     * Grid lines [v] with each gap narrower than [CELL_SPACING] that holds none of
     * [centers] made one line in its middle: the space between two cell boxes is no
     * row or column. With how far from each line its rulings may lie.
     */
    private fun closeGaps(v: List<Double>, centers: List<Double>): Pair<List<Double>, List<Double>> {
        val out = ArrayList<Double>(); val tol = ArrayList<Double>()
        var i = 0
        while (i < v.size) {
            if (i + 1 < v.size && v[i + 1] - v[i] < CELL_SPACING && centers.none { it > v[i] && it < v[i + 1] }) {
                out += (v[i] + v[i + 1]) / 2; tol += (v[i + 1] - v[i]) / 2 + 1.5; i += 2
            } else { out += v[i]; tol += 1.5; i++ }
        }
        return out to tol
    }

    /** Whether nearly all of a line's (a piece of one's) letters are bold, its first and last among them; null where
     *  it has none. (Signs are often set in another font, without its weight.) */
    private fun allBold(l: Line): Boolean? {
        val letters = l.chars.filter { c -> c.text.any { it.isLetterOrDigit() } }
        if (letters.isEmpty()) return null
        return letters.first().font.bold && letters.last().font.bold && letters.count { it.font.bold } * 10 >= letters.size * 9
    }

    /** Signs a formula is set with (not a hyphen or a slash: prose has those). */
    private const val MATH_SIGNS = "=≤≥≠≈→⇒∫∑∏√±∂∞"
    /** The characters a table of contents' leader is made of. */
    private const val LEADER_DOTS = ".·․‥…∙"
    private val ROMAN = Regex("[ivxlcdmIVXLCDM]{1,7}")
    /** What ends a sentence. */
    private const val SENTENCE_END = ".?!。！？다"
    /** What a line of prose or of code may end with where it ends by itself (Korean sentences end in 다, without a stop in lists). */
    private const val STATEMENT_END = ".;:!?{}()[]<>/。！？．다"

    /** Most space between the boxes of a table drawn a box a cell. */
    private const val CELL_SPACING = 4.0

    /**
     * Tables with no rules down and at most a rule or two across (one under the
     * heading): three or more columns of short pieces on shared baselines (two under
     * a rule), three or more rows deep. A line on its own close under a row continues one of that
     * row's cells.
     */
    private fun streamTables(lines: List<Line>, hs: List<Ruling>, content: PdfPageContent): List<TableGrid> {
        fun ink(l: Line) = l.chars.filter { !it.isSpace && it.text.isNotBlank() }
        // (Asked for again and again as runs of rows are tried: worked out once a line.)
        val inkEdges: MutableMap<Line, DoubleArray> = HashMap()
        fun edges(l: Line) = inkEdges.getOrPut(l) { ink(l).let { k -> doubleArrayOf(k.minOfOrNull { it.x } ?: l.x0, k.maxOfOrNull { it.x + it.width } ?: l.x1) } }
        fun inkX0(l: Line) = edges(l)[0]
        fun inkX1(l: Line) = edges(l)[1]
        val rows = ArrayList<MutableList<Line>>()
        for (l in lines.filter { l -> l.chars.all { abs(it.angle) < 3 } }.sortedBy { it.baseline }) {
            val last = rows.lastOrNull()
            if (last != null && abs(last[0].baseline - l.baseline) < min(last[0].size, l.size) * 0.3) last += l else rows += mutableListOf(l)
        }
        rows.forEach { r -> r.sortBy { it.x0 } }
        val out = ArrayList<TableGrid>()
        // Pieces looked at over all the runs tried: real pages use a small part of it.
        val budget = longArrayOf(MAX_STREAM_WORK)
        var i = 0
        while (i < rows.size && budget[0] > 0) {
            if (rows[i].size < 2) { i++; continue }
            val run = arrayListOf<List<Line>>(rows[i])
            var j = i + 1
            while (j < rows.size) {
                val prev = run.last(); val r = rows[j]
                val em = max(prev[0].size, r[0].size)
                val step = r[0].baseline - prev[0].baseline
                if (step > em * 2.6) break
                // A line on its own continues a cell: under the first column only if it ends before the second.
                val underFirst = inkX1(r[0]) < run[0][1].x0 - em
                if (r.size < 2 && (step > em * 1.5 || inkX0(r[0]) < run[0].minOf { inkX0(it) } + em && !underFirst)) break
                // Running text ends it.
                if (r.any { inkX1(it) - inkX0(it) > em * 18 } || run.size >= 200) break
                run += r; j++
            }
            // The rows that follow may be something else: the longest run that is a table.
            var end = run.size
            var table: TableGrid? = null
            while (end >= 3 && table == null && budget[0] > 0) { table = streamTable(run.subList(0, end), hs, content, ::inkX0, ::inkX1, budget); if (table == null) end-- }
            if (table == null) { i++; continue }
            out += table
            i += end
        }
        return out
    }

    private val LIST_MARK = Regex("[\\p{So}\\p{Sm}\\p{Pd}\\p{Po}•◦▪▫■□●○◆◇►▶➢✓✔-]|\\(?[0-9A-Za-z가-힣]{1,3}[.)]")

    private fun streamTable(run: List<List<Line>>, hs: List<Ruling>, content: PdfPageContent, inkX0: (Line) -> Double, inkX1: (Line) -> Double, budget: LongArray): TableGrid? {
        val multi = run.filter { it.size >= 2 }
        if (multi.size < 3) return null
        val pieces = run.flatten()
        budget[0] = budget[0] - pieces.size
        val em = pieces.map { it.size }.sorted()[pieces.size / 2]
        // Short pieces, not running text; and not a code listing.
        if (pieces.any { inkX1(it) - inkX0(it) > em * 18 }) return null
        if (pieces.sumOf { l -> l.chars.count { it.font.monospace } } * 2 > pieces.sumOf { it.chars.size }) return null
        val x0 = pieces.minOf { inkX0(it) }; val x1 = pieces.maxOf { inkX1(it) }
        // Columns: where no row's text is, an em or more wide.
        val bins = ((x1 - x0) * 2).toInt().coerceIn(1, 20_000)
        // How many rows have text over each half point: each row's pieces merged, then counted with a running sum.
        val diff = IntArray(bins + 1)
        for (r in multi) {
            val spans = r.map { l -> ((inkX0(l) - x0) * 2).toInt().coerceIn(0, bins - 1) to ((inkX1(l) - x0) * 2).toInt().coerceIn(0, bins - 1) }
                .filter { it.first <= it.second }.sortedBy { it.first }
            var s0 = -1; var e0 = -1
            for ((s, e) in spans) {
                if (s0 >= 0 && s <= e0 + 1) { e0 = max(e0, e); continue }
                if (s0 >= 0) { diff[s0]++; diff[e0 + 1]-- }
                s0 = s; e0 = e
            }
            if (s0 >= 0) { diff[s0]++; diff[e0 + 1]-- }
        }
        val cover = IntArray(bins)
        var running = 0
        for (b in 0 until bins) { running += diff[b]; cover[b] = running }
        val seps = ArrayList<Double>()
        var b = 0
        while (b < bins) {
            if (cover[b] == 0) {
                var e = b
                while (e + 1 < bins && cover[e + 1] == 0) e++
                // The boundary just before the next column's text, which then starts its cell.
                if (b > 0 && e < bins - 1 && e - b >= em * 2) seps += x0 + (e + 1) / 2.0 - 2
                b = e + 1
            } else b++
        }
        if (seps.isEmpty()) return null
        // More columns than a word processor's table holds is not one.
        if (seps.size + 1 > MAX_COLUMNS) return null
        val starts = listOf(x0 - 1) + seps
        fun column(l: Line) = lastAtMost(starts, (inkX0(l) + inkX1(l)) / 2)
        // No piece across a column boundary, and text in each column in most rows.
        if (pieces.any { l -> val k = lastAtMost(seps, inkX0(l)) + 1; k < seps.size && seps[k] > inkX0(l) && seps[k] < inkX1(l) }) return null
        // Bullets or numbers before text are a list.
        if (pieces.filter { column(it) == 0 }.all { LIST_MARK.matches(it.text.trim()) }) return null
        val rowsWith = IntArray(seps.size + 1)
        for (r in multi) for (c in r.mapTo(HashSet()) { column(it) }) if (c in rowsWith.indices) rowsWith[c]++
        if (rowsWith.any { it * 5 < multi.size * 3 }) return null
        // Rows: each row of several pieces starts one; a line on its own continues it.
        val bands = ArrayList<MutableList<Line>>()
        for (r in run) if (r.size >= 2 || bands.isEmpty()) bands += r.toMutableList() else bands.last() += r
        val tops = bands.map { r -> r.minOf { it.top } }; val bottoms = bands.map { r -> r.maxOf { it.bottom } }
        val across = hs.filter { h -> min(h.x1, x1) - max(h.x0, x0) > (x1 - x0) * 0.5 }
        fun rule(a: Double, b: Double) = across.filter { it.y0 in a..b }.minByOrNull { abs(it.y0 - (a + b) / 2) }
        val used = ArrayList<Ruling>()
        val ys = ArrayList<Double>()
        ys += rule(tops[0] - em * 1.2, tops[0])?.also { used += it }?.y0 ?: (tops[0] - 2)
        for (k in 1 until bands.size) ys += rule(bottoms[k - 1], tops[k])?.also { used += it }?.y0 ?: ((bottoms[k - 1] + tops[k]) / 2)
        ys += rule(bottoms.last(), bottoms.last() + em * 1.2)?.also { used += it }?.y0 ?: (bottoms.last() + 2)
        if (ys.zipWithNext().any { (a, c) -> c <= a }) return null
        // Two columns only under a rule across them (pairs of words otherwise are often just text).
        if (seps.size < 2 && used.isEmpty()) return null
        val left = min(x0 - 2, used.minOfOrNull { it.x0 } ?: x0); val right = max(x1 + 2, used.maxOfOrNull { it.x1 } ?: x1)
        val xs = listOf(left) + seps + listOf(right)
        // Invisible boundaries everywhere, so no cells merge; the rules found are drawn.
        val virtualH = ys.filter { y -> used.none { abs(it.y0 - y) < 0.5 } }.map { Ruling(left, it, right, it, 0.0, 0) }
        val virtualV = seps.flatMap { x -> ys.zipWithNext().map { (a, c) -> Ruling(x, a, x, c, 0.0, 0) } }
        val grid = TableGrid(xs, ys, used + virtualH, virtualV, content.rects)
        grid.lines += pieces
        return grid
    }

    /**
     * Tables ruled only across (a common Word style): a stack of horizontal rules of
     * one width makes the rows; the columns are where the text leaves the same gap
     * in most rows. Between cells there is an invisible boundary, except where a
     * row's text runs across it (the cells merge there).
     */
    private fun openTables(hs: List<Ruling>, lines: List<Line>, content: PdfPageContent): List<TableGrid> {
        val out = ArrayList<TableGrid>()
        // Rules at one height (a row's rule broken where a cell spans it) count as one.
        class Rule(val y: Double, val x0: Double, val x1: Double, val parts: List<Ruling>)
        val rules = ArrayList<Rule>()
        for (h in hs.sortedBy { it.y0 }) {
            val last = rules.lastOrNull()
            if (last != null && abs(last.y - h.y0) < 1.0) rules[rules.size - 1] = Rule(last.y, min(last.x0, h.x0), max(last.x1, h.x1), last.parts + h)
            else rules += Rule(h.y0, h.x0, h.x1, listOf(h))
        }
        val sorted = rules.filter { it.x1 - it.x0 > 40 }
        val used = HashSet<Rule>()
        val index = LineIndex(lines)
        for (start in sorted) {
            if (start in used) continue
            val group = arrayListOf(start)
            for (h in sorted) {
                if (h in used || h === start || h.y <= group.last().y + 1) continue
                if (h.y - group.last().y > 80) break
                val overlap = min(h.x1, start.x1) - max(h.x0, start.x0)
                if (overlap > (start.x1 - start.x0) * 0.7 && overlap > (h.x1 - h.x0) * 0.7) group += h
            }
            if (group.size < 3) continue
            val allYs = cluster(group.map { it.y })
            if (allYs.size < 3) continue
            val x0 = group.minOf { it.x0 }; val x1 = group.maxOf { it.x1 }
            val all = index.within(x0, x1, allYs.first(), allYs.last())
            if (all.size < 4) continue
            // Tables one under another, an empty paragraph between: a band with no text
            // between two rows with some, across the whole width, is the gap between them
            // (several empty rows in a row are a form's, and stay).
            val filled = BooleanArray(allYs.size - 1)
            for (l in all) for (r in span(allYs, l.baseline - l.size * 0.3)) filled[r] = true
            val cuts = (1 until allYs.size - 2).filter { r ->
                !filled[r] && filled[r - 1] && filled[r + 1] &&
                    group.filter { abs(it.y - allYs[r]) < 2.5 || abs(it.y - allYs[r + 1]) < 2.5 }.let { b -> b.isNotEmpty() && b.all { it.x0 <= x0 + 2 && it.x1 >= x1 - 2 } }
            }
            val bounds = listOf(-1) + cuts + listOf(allYs.size - 1)
            // (Rules that made no table may start one further down; too many cells, none.)
            var tooMany = false
            for ((from, to) in bounds.zipWithNext()) {
                val ys = allYs.subList(from + 1, to + 1)
                if (ys.size < 2) continue
                val pieces = if (cuts.isEmpty()) all else all.filter { l -> (l.baseline - l.size * 0.3) in ys.first()..ys.last() }
                if (pieces.size < 2) continue
                val parts = group.filter { it.y >= ys.first() - 2.5 && it.y <= ys.last() + 2.5 }
                openGrid(ys, x0, x1, pieces, parts.flatMap { it.parts }, content) { tooMany = true }?.let { out += it; used += parts }
            }
            if (tooMany) used += group
        }
        return out
    }

    /** An open table's grid over the rows between [ys]: columns where the text leaves the same gap in most rows. */
    private fun openGrid(ys: List<Double>, x0: Double, x1: Double, pieces: List<Line>, rulings: List<Ruling>, content: PdfPageContent, tooMany: () -> Unit): TableGrid? {
        // How many rows' text covers each half point across.
        val rows = ys.size - 1
        // Each row's pieces (a piece on a rule is in both rows), found once.
        val inRow = Array(rows) { ArrayList<Line>() }
        for (l in pieces) for (r in span(ys, l.baseline - l.size * 0.3)) inRow[r] += l
        val bins = ((x1 - x0) * 2).toInt().coerceIn(1, 20_000)
        val cover = IntArray(bins)
        for (r in 0 until rows) {
            val hit = BooleanArray(bins)
            for (l in inRow[r]) {
                for (b in ((l.x0 - x0) * 2).toInt().coerceIn(0, bins - 1)..((l.x1 - x0) * 2).toInt().coerceIn(0, bins - 1)) hit[b] = true
            }
            for (b in 0 until bins) if (hit[b]) cover[b]++
        }
        val seps = ArrayList<Double>()
        var b = 0
        while (b < bins) {
            if (cover[b] <= rows / 5) {
                var e = b
                while (e + 1 < bins && cover[e + 1] <= rows / 5) e++
                // A gap at either edge is margin, not a boundary.
                if (b > 0 && e < bins - 1 && e - b >= 2) seps += x0 + (b + e + 1) / 4.0
                b = e + 1
            } else b++
        }
        if (seps.isEmpty()) return null
        // More cells than a word processor's table holds: not a table.
        if (seps.size + 1 > MAX_COLUMNS || (seps.size + 1).toLong() * rows > MAX_CELLS) { tooMany(); return null }
        val xs = listOf(x0) + seps + listOf(x1)
        val virtual = ArrayList<Ruling>()
        for (x in seps) for (r in 0 until rows) {
            val crossed = inRow[r].any { l -> l.x0 < x - 0.5 && l.x1 > x + 0.5 }
            if (!crossed) virtual += Ruling(x, ys[r], x, ys[r + 1], 0.0, 0)
        }
        val grid = TableGrid(xs, ys, rulings, virtual, content.rects)
        grid.lines += pieces
        return grid
    }

    /** Collinear rulings that touch, joined. */
    private fun merge(rs: List<Ruling>, horizontal: Boolean): List<Ruling> {
        fun at(r: Ruling) = if (horizontal) r.y0 else r.x0
        fun from(r: Ruling) = if (horizontal) r.x0 else r.y0
        fun to(r: Ruling) = if (horizontal) r.x1 else r.y1
        val out = ArrayList<Ruling>()
        // Rulings less than a point apart across, in runs; in a run, those end to end or
        // overlapping along are one. (Two tables' rules a little apart, one above the
        // other, aren't: one table's rule down would take the other's place.)
        val sorted = rs.sortedBy { at(it) }
        var i = 0
        while (i < sorted.size) {
            var j = i + 1
            while (j < sorted.size && at(sorted[j]) - at(sorted[j - 1]) < 1.0) j++
            var last: Ruling? = null
            for (r in sorted.subList(i, j).sortedBy { from(it) }) {
                val l = last
                last = if (l != null && from(r) <= to(l) + 2 && abs(at(r) - at(l)) < 1.0) {
                    if (horizontal) Ruling(l.x0, l.y0, max(l.x1, r.x1), l.y1, max(l.width, r.width), l.color)
                    else Ruling(l.x0, l.y0, l.x1, max(l.y1, r.y1), max(l.width, r.width), l.color)
                } else { l?.let { out += it }; r }
            }
            last?.let { out += it }
            i = j
        }
        return out
    }

    /** Positions within 2 points of each other as one, sorted. */
    private fun cluster(vals: List<Double>): List<Double> {
        val out = ArrayList<MutableList<Double>>()
        for (v in vals.sorted()) {
            val last = out.lastOrNull()
            if (last != null && v - last.last() < 2.5) last += v else out += mutableListOf(v)
        }
        return out.map { it.average() }
    }
}
