package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.ConvertFormat
import io.github.baeseungwon1010.officecanvas.base.ByteSink
import io.github.baeseungwon1010.officecanvas.base.ByteSource
import io.github.baeseungwon1010.officecanvas.base.Pixels
import io.github.baeseungwon1010.officecanvas.base.ZipArchive
import io.github.baeseungwon1010.officecanvas.base.decodePicture
import io.github.baeseungwon1010.officecanvas.base.encodeJpeg
import io.github.baeseungwon1010.officecanvas.base.rasterize
import io.github.baeseungwon1010.officecanvas.docx.DocxParser
import io.github.baeseungwon1010.officecanvas.hwp.HwpParser
import io.github.baeseungwon1010.officecanvas.hwp.HwpmlParser
import io.github.baeseungwon1010.officecanvas.hwpx.DrawingKind
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxDoc
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxPage
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxParser
import io.github.baeseungwon1010.officecanvas.hwpx.ImageCrop
import io.github.baeseungwon1010.officecanvas.hwpx.ParaAlign
import io.github.baeseungwon1010.officecanvas.hwpx.Span
import io.github.baeseungwon1010.officecanvas.hwpx.TableCell
import io.github.baeseungwon1010.officecanvas.hwpx.at
import io.github.baeseungwon1010.officecanvas.hwpx.extentHu
import io.github.baeseungwon1010.officecanvas.hwpx.pageTexts
import io.github.baeseungwon1010.officecanvas.hwpx.rasterizeEquation
import io.github.baeseungwon1010.officecanvas.hwpx.spanWidthHu
import io.github.baeseungwon1010.officecanvas.hwpx.widthHu
import io.github.baeseungwon1010.officecanvas.metafile.Metafile
import io.github.baeseungwon1010.officecanvas.metafile.TiffDecoder
import io.github.baeseungwon1010.officecanvas.ole.Ole2Reader
import io.github.baeseungwon1010.officecanvas.pdf.PdfImages
import io.github.baeseungwon1010.officecanvas.pdf.PdfShape
import io.github.baeseungwon1010.officecanvas.util.Limits

/**
 * A Word or Hangul document (.docx, .hwpx, .hwp) written as another of them. The document is
 * read as it is drawn, into pages of laid-out lines, tables and pictures, and those are put back
 * together into paragraphs: a paragraph's lines joined (the parsers mark each paragraph's last
 * line), its indents, line pitch and the space before it taken from where the lines lie, tables
 * cell for cell, pictures in the flow or floating where text runs past them, and what lies above
 * and below the body as the header and footer, the page number as a field. Each page of the
 * source starts a page, as a PDF's do in [PdfConversion], and the same writers write it.
 *
 * Not carried over yet: equations, shapes and lines, a text box's place (its text joins the flow),
 * footnotes as notes (they stay text at the page's foot), styles and numbering as such.
 */
internal object DocConversion {

    const val MAX_PAGES = Limits.MAX_PAGES

    class NotADocumentException(message: String) : Exception(message)

    /** A white pixel as PNG: a picture while the document is laid out only to be measured. */
    private val PLACEHOLDER: ByteArray by lazy { PdfImages.png(byteArrayOf(-1, -1, -1), 1, 1, false) }

    /** The parsed document and how to read its pictures' bytes; [close] closes the file under them. */
    class Source(val doc: HwpxDoc, val picture: (HwpxElement.ImageEl) -> ByteArray?, private val closer: AutoCloseable?) : AutoCloseable {
        override fun close() { closer?.close() }
    }

    /** [source] read as a .docx, .hwpx or .hwp (binary or HWPML), by its contents. */
    fun read(source: ByteSource): Source {
        val n = minOf(source.size, 1024)
        val head = source.copy(0, n)
        fun starts(vararg b: Int) = n >= b.size && b.indices.all { head[it] == b[it].toByte() }
        if (starts(0x50, 0x4B, 0x03, 0x04)) {
            val zip = ZipArchive(source)
            try {
                if (zip.getEntry("Contents/content.hpf") != null) {
                    val doc = HwpxParser.parse(zip)
                    // (A picture names its BinData entry without the extension.)
                    val entries = zip.entries()
                    return Source(doc, { img ->
                        val name = img.zipEntry
                        img.bytes?.invoke() ?: name?.let { nm ->
                            entries.firstOrNull { it.name == "BinData/$nm" || it.name.startsWith("BinData/$nm.") }?.let { zip.readCapped(it, Limits.MAX_IMAGE_BYTES) }
                        }
                    }, zip)
                }
                if (zip.getEntry("word/document.xml") != null) return Source(DocxParser.parse(zip), { it.bytes?.invoke() }, zip)
            } catch (e: Throwable) {
                zip.close(); throw e
            }
            zip.close()
            throw NotADocumentException("a zip, but not a Word or Hangul document")
        }
        if (starts(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) {
            val ole = Ole2Reader(source)
            try {
                if (!HwpParser.isHwp(ole)) throw NotADocumentException("an OLE2 file, but not a Hangul document")
                val doc = HwpParser.parse(ole)
                return Source(doc, { it.bytes?.invoke() }, ole)
            } catch (e: Throwable) {
                ole.close(); throw e
            }
        }
        if (HwpmlParser.isHwpml(head, n)) {
            val doc = HwpmlParser.parse(source.copy(0, source.size))
            source.close()
            return Source(doc, { it.bytes?.invoke() }, doc.resources)
        }
        throw NotADocumentException("not a Word or Hangul document")
    }

    /**
     * Converts the document in [source] (closed when done) into [output] in [format].
     * @return the number of pages converted.
     */
    fun convert(source: ByteSource, output: ByteSink, format: ConvertFormat): Int {
        read(source).use { src ->
            val pages = src.doc.pages.take(MAX_PAGES)
            if (pages.isEmpty()) throw NotADocumentException("the document has no pages")
            val pitch = linePitch(pages)
            val font = commonFont(pages)
            val number = pageNumbers(pages)
            // The writers take one header and footer for the document: the commonest after the first page (which
            // may be a title page with its own, or none; hidden there then), the first page's if no other has one.
            fun commonest(keys: List<String>) = keys.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            fun common(keys: List<String>) = commonest(keys.drop(1)) ?: commonest(keys.take(1))
            val headerKeys = pages.map { bandKey(it, header = true) }; val footerKeys = pages.map { bandKey(it, header = false) }
            val header = common(headerKeys); val footer = common(footerKeys)
            // Where the document's numbering starts over (where the reader knows its numbers).
            val restart = pages.indices.map { i ->
                val n = pages[i].pageNumber; val before = if (i == 0) 0 else pages[i - 1].pageNumber
                n.takeIf { n > 0 && (if (i == 0) n != 1 else before > 0 && n != before + 1) }
            }
            // Which pages the text just ran onto (the page before was full), not a break the document made.
            val natural = BooleanArray(pages.size) { i -> i > 0 && restart[i] == null && naturalBreak(pages[i - 1], pages[i], pitch) }
            fun page(i: Int, mark: Boolean): ConvPage = PageBuilder(pages[i], pitch, if (mark) { _ -> PLACEHOLDER } else src.picture, mark, number[i],
                headerKeys[i] == header, footerKeys[i] == footer, restart[i]).build()
            fun writePages(sink: PageSink, tight: Map<Int, Int>, fixed: Set<Int>, mark: Boolean) {
                var pending: ConvPage? = null
                for (i in pages.indices) {
                    var p = page(i, mark)
                    if (i in fixed) p = if (format == ConvertFormat.DOCX) PdfFit.fixed(p) else PdfFit.tighten(p, PdfFit.STEPS)
                    else tight[i]?.let { step -> p = PdfFit.tighten(p, step) }
                    if (mark) p = PdfFit.marked(p, i)
                    val prev = pending
                    // Where the text only ran onto the next page, it goes on there without a break, for the
                    // word processor to break where its own layout fills a page: a table or a paragraph the
                    // page broke goes on as one. Where the document broke the page, it breaks.
                    if (prev != null && !mark && natural[i]) {
                        val joined = joinTable(prev, p) ?: joinRunOn(prev, p)
                        if (joined != null) {
                            // (A page that was all the rest of the table: what follows may join it too.)
                            if (joined.second.blocks.isEmpty() && joined.second.floating.isEmpty()) { pending = joined.first; continue }
                            sink.page(joined.first); pending = joined.second; continue
                        }
                        p = p.with(p.blocks, true)
                    }
                    prev?.let { sink.page(it) }
                    pending = p
                }
                pending?.let { sink.page(it) }
                sink.finish()
            }
            fun write(sink: PageSink, tight: Map<Int, Int>, fixed: Set<Int>, mark: Boolean) = try {
                writePages(sink, tight, fixed, mark)
            } catch (e: Throwable) {
                sink.abort(); throw e
            }
            // Each page the document breaks after stays one page: those whose text runs on are set tighter.
            fun breaksAfter(i: Int) = i == pages.size - 1 || !natural[i + 1]
            val tight: MutableMap<Int, Int> = HashMap()
            var fixed = emptySet<Int>()
            if (pages.size <= MAX_FIT_PAGES) for (round in 0..PdfFit.STEPS) {
                val spill = PdfFit.spilling(font) { write(it, tight, emptySet(), mark = true) }.filter { breaksAfter(it) }.toSet()
                if (spill.isEmpty()) break
                if (round == PdfFit.STEPS) fixed = spill
                else for (i in spill) tight[i] = (tight[i] ?: 0) + 1
            }
            val sink: PageSink = when (format) {
                ConvertFormat.DOCX -> DocxWriter(output, font)
                ConvertFormat.HWPX -> HwpxWriter(output, font)
                ConvertFormat.HWP -> HwpWriter(output, font)
            }
            write(sink, tight, fixed, mark = false)
            return pages.size
        }
    }

    private const val MAX_FIT_PAGES = 300

    /** Equations drawn at 4 pixels a point (about 300 dpi). */
    private const val EQUATION_PX_PER_HU = 0.04f

    /** [prev] and [next] with the table [prev] ends in going on with the rest of it, [next]'s first; null if it doesn't. */
    private fun joinTable(prev: ConvPage, next: ConvPage): Pair<ConvPage, ConvPage>? {
        if (prev.fixed || next.fixed) return null
        val a = prev.blocks.lastOrNull() as? ConvTable ?: return null
        val b = next.blocks.firstOrNull() as? ConvTable ?: return null
        if (!b.continued || a.colWidths.size != b.colWidths.size) return null
        val skip = b.repeatedRows.coerceIn(0, b.rowHeights.size)
        val shift = a.rowHeights.size - skip
        val joined = ConvTable(a.x, a.colWidths, a.rowHeights + b.rowHeights.drop(skip),
            a.cells + b.cells.filter { it.row >= skip }.map { c -> ConvCell(c.row + shift, c.col, c.rowSpan, c.colSpan, c.blocks, c.fill, c.top, c.bottom, c.left, c.right, c.vAlign) },
            a.spaceBefore).also { it.at = a.at; it.continued = a.continued; it.repeatedRows = a.repeatedRows }
        return prev.with(prev.blocks.dropLast(1) + joined, prev.continues) to next.with(next.blocks.drop(1), true)
    }

    private fun ConvPage.with(blocks: List<ConvBlock>, continues: Boolean) =
        ConvPage(width, height, marginLeft, marginRight, marginTop, marginBottom, blocks, floating, header, headerTop, footer, footerBottom, fixed, continues, restart)

    /** [prev] and [next] with the paragraph [prev] ends in (one the page broke) going on with [next]'s first; null if it doesn't. */
    private fun joinRunOn(prev: ConvPage, next: ConvPage): Pair<ConvPage, ConvPage>? {
        if (prev.fixed || next.fixed) return null
        val a = prev.blocks.lastOrNull() as? ConvParagraph ?: return null
        val b = next.blocks.firstOrNull() as? ConvParagraph ?: return null
        if (!a.runsOn || a.image != null || b.image != null) return null
        val joined = ConvParagraph(a.runs + b.runs, a.align, a.leftIndent, a.rightIndent, a.firstLine, a.spaceBefore, a.lineHeight ?: b.lineHeight,
            null, (a.tabs + b.tabs).distinct().sorted(), a.shading, a.rightTabs, a.rtl, a.leader ?: b.leader).also {
            it.runsOn = b.runsOn
            // (No page break in it: the text runs on as the word processor lays it out.)
            it.pageBreaks = a.pageBreaks + b.pageBreaks.map { k -> k + a.runs.size }
            it.at = a.at
        }
        return prev.with(prev.blocks.dropLast(1) + joined, prev.continues) to next.with(next.blocks.drop(1), true)
    }

    /**
     * Whether [b] holds what simply ran on from [a]: the rest of a paragraph or a table [a] broke, or
     * [a] full, its room left too little for [b]'s first line or row (and two lines more, for lines
     * kept together). A page the document broke (a page break, a new section) leaves room or changes setup.
     */
    private fun naturalBreak(a: HwpxPage, b: HwpxPage, pitchRatio: Double): Boolean {
        if (a.widthHu != b.widthHu || a.heightHu != b.heightHu || a.bodyXHu != b.bodyXHu || a.bodyYHu != b.bodyYHu) return false
        val bodyA = a.elements.filter { !outsideBody(a, it) }
        val bodyB = b.elements.filter { !outsideBody(b, it) }
        val first = bodyB.minByOrNull { it.yHu } ?: return false
        if (first is HwpxElement.Table && first.continued) return true
        if ((bodyA.lastOrNull { it is HwpxElement.TextRun } as? HwpxElement.TextRun)?.lastLine == false && first is HwpxElement.TextRun) return true
        if (a.bodyHeightHu <= 0) return false
        val end = bodyA.maxOfOrNull { it.yHu + it.extentHu } ?: return false
        val line = ((bodyA.lastOrNull { it is HwpxElement.TextRun }?.extentHu ?: 1000L) * pitchRatio).toLong()
        val need = when (first) {
            is HwpxElement.TextRun -> (first.heightHu * pitchRatio).toLong()
            is HwpxElement.Table -> first.rowHeightsHu.firstOrNull() ?: first.heightHu
            else -> first.extentHu
        }
        return a.bodyHeightHu - end < need + 2 * line
    }

    /**
     * The document's commonest line pitch for a line's height, from paragraphs of two lines or more: a
     * one-line paragraph gets it. (A line's height is its box in a Word file as laid out here, about 1;
     * the text's own height in a Hangul file, which adds the spacing between lines, often 1.6.)
     */
    private fun linePitch(pages: List<HwpxPage>): Double {
        val ratios = ArrayList<Double>()
        fun walk(els: List<HwpxElement>) {
            var prev: HwpxElement.TextRun? = null
            for (e in els) {
                when (e) {
                    is HwpxElement.TextRun -> {
                        val p = prev
                        if (p != null && !p.lastLine && e.yHu > p.yHu && p.heightHu > 0 && ratios.size < 20_000) ratios += (e.yHu - p.yHu).toDouble() / p.heightHu
                        prev = e
                    }
                    is HwpxElement.Table -> e.cells.flatten().filterNotNull().forEach { walk(it.elements) }
                    else -> {}
                }
            }
        }
        for (p in pages.take(50)) walk(p.elements)
        if (ratios.isEmpty()) return 1.0
        ratios.sort()
        return ratios[ratios.size / 2].coerceIn(0.8, 3.0)
    }

    /** The face most of the text is set in. */
    private fun commonFont(pages: List<HwpxPage>): String {
        val count = HashMap<String, Int>()
        fun walk(els: List<HwpxElement>) {
            for (e in els) when (e) {
                is HwpxElement.TextRun -> for (s in e.spans) fontOf(s)?.let { count[it] = (count[it] ?: 0) + s.text.length }
                is HwpxElement.Table -> e.cells.flatten().filterNotNull().forEach { walk(it.elements) }
                is HwpxElement.Drawing -> walk(e.content)
                else -> {}
            }
        }
        for (p in pages.take(50)) walk(p.elements)
        return count.maxByOrNull { it.value }?.key ?: "맑은 고딕"
    }

    /** A span's face: the Hangul one for text with Hangul (or Han), else the Latin one. */
    internal fun fontOf(s: Span): String? {
        val st = s.style
        val cjk = s.text.any { it in 'ᄀ'..'ᇿ' || it in '㄰'..'㆏' || it in '가'..'힣' || it in '一'..'鿿' }
        return (if (cjk) st.hangulFace ?: st.latinFace else st.latinFace ?: st.hangulFace)?.takeIf { it.isNotBlank() }
    }

    /**
     * For each page, the number shown as its page number where the header or footer shows one; null where none does.
     * Where the reader knows the pages' numbers: a line (its text, numbers aside) that shows its page's number on
     * every page it is on. Otherwise a number in the same line on the first pages that goes up a page at a time.
     */
    private fun pageNumbers(pages: List<HwpxPage>): List<Int?> {
        fun numbers(p: HwpxPage): List<Pair<String, Int>> = p.elements.filterIsInstance<HwpxElement.TextRun>()
            .filter { outsideBody(p, it) }
            .flatMap { r -> DIGITS.findAll(r.text).mapNotNull { m -> m.value.toIntOrNull()?.let { r.text.replace(DIGITS, "#") to it } } }
        if (pages.all { it.pageNumber > 0 }) {
            val shown = pages.map { numbers(it) }
            val lines = HashMap<String, Boolean>()
            for ((i, list) in shown.withIndex()) for (key in list.map { it.first }.toSet())
                lines[key] = (lines[key] ?: true) && list.any { it.first == key && it.second == pages[i].pageNumber }
            return pages.indices.map { i -> pages[i].pageNumber.takeIf { n -> shown[i].any { it.second == n && lines[it.first] == true } } }
        }
        if (pages.size < 2) return List(pages.size) { null }
        val a = numbers(pages[0]); val b = numbers(pages[1])
        for ((key, n) in a) {
            if (b.any { it.first == key && it.second == n + 1 }) {
                val start = n
                return pages.indices.map { i -> numbers(pages[i]).firstOrNull { it.first == key && it.second == start + i }?.second }
            }
        }
        return List(pages.size) { null }
    }

    /** How much of a page's bottom margin a converted page keeps. */
    private const val BOTTOM_KEPT = 0.85

    /** Pages with more parts than this keep their elements' order (ordering is quadratic). */
    private const val MAX_ORDERED_PARTS = 400
    /** How far a part may reach into the one below it and still be above it (overlapping borders). */
    private const val ORDER_SLACK_HU = 200L

    private val DIGITS = Regex("\\d+")

    /** The text of a page's header (or footer), numbers as #, to find the one most pages have. */
    private fun bandKey(p: HwpxPage, header: Boolean): String = p.elements.filter { e -> if (header) inHeader(e) else inFooter(p, e) }
        .flatMap { pageTexts(listOf(it)) }.joinToString("\n").replace(DIGITS, "#")

    // A header's or footer's: above or below the page's body, by its middle (a page number centered on an
    // empty footer area straddles the body's edge).
    private fun inHeader(e: HwpxElement) = e.yHu + e.extentHu / 2 < 0
    private fun inFooter(p: HwpxPage, e: HwpxElement) = !inHeader(e) && p.bodyHeightHu > 0 && e.yHu + e.extentHu / 2 >= p.bodyHeightHu
    private fun outsideBody(p: HwpxPage, e: HwpxElement): Boolean = inHeader(e) || inFooter(p, e)

    /**
     * The body's elements in reading order: as the document has them, except that of two parts in the same
     * column (overlapping across) the one wholly above comes first. Objects placed on the page are kept in
     * the order they were made, not where they sit; text in other columns keeps its order. A part is an
     * element, or lines running down in a row.
     */
    internal fun readingOrder(els: List<HwpxElement>): List<HwpxElement> {
        val parts = ArrayList<MutableList<HwpxElement>>()
        for (e in els) {
            val last = parts.lastOrNull()?.lastOrNull()
            if (e is HwpxElement.TextRun && last is HwpxElement.TextRun && e.yHu >= last.yHu) parts.last() += e else parts += mutableListOf(e)
        }
        if (parts.size < 2 || parts.size > MAX_ORDERED_PARTS) return els
        class Box(val part: List<HwpxElement>, val left: Long, val right: Long, val top: Long, val bottom: Long)
        val boxes = parts.mapTo(ArrayList()) { p ->
            Box(p, p.minOf { it.xHu }, p.maxOf { it.xHu + it.widthHu }, p.minOf { it.yHu }, p.maxOf { it.yHu + it.extentHu })
        }
        fun above(a: Box, b: Box) = a.bottom <= b.top + ORDER_SLACK_HU && a.left < b.right && b.left < a.right
        if (boxes.indices.none { i -> (i + 1 until boxes.size).any { j -> above(boxes[j], boxes[i]) } }) return els
        val out = ArrayList<HwpxElement>(els.size)
        while (boxes.isNotEmpty()) {
            // The first in document order with nothing left above it.
            val i = boxes.indices.firstOrNull { i -> boxes.none { it !== boxes[i] && above(it, boxes[i]) } } ?: 0
            out += boxes.removeAt(i).part
        }
        return out
    }

    /** One page put back together. */
    private class PageBuilder(
        val page: HwpxPage,
        /** Line pitch for a line's height, for one-line paragraphs. */
        val pitchRatio: Double,
        val picture: (HwpxElement.ImageEl) -> ByteArray?,
        val mark: Boolean,
        /** The page number the header or footer shows; null if none. */
        val number: Int?,
        /** Whether the page's header and footer are the document's. */
        val keepHeader: Boolean,
        val keepFooter: Boolean,
        /** The number the page's numbering starts over at; null if it goes on. */
        val restart: Int?,
    ) {
        val floating = ArrayList<ConvImage>()
        // Floating pictures go over one another as the page drew them (in its elements' order), not in
        // reading order: the place in that order of the element each came from.
        private val drawn = HashMap<Long, Int>().apply { page.elements.forEachIndexed { i, e -> put(e.serial, i) } }
        private var drawnAt = -1
        private val floatingAt = ArrayList<Int>()
        private fun float(img: ConvImage) { floating += img; floatingAt += drawnAt }
        val bodyX = page.bodyXHu / 100.0
        val bodyY = page.bodyYHu / 100.0

        fun build(): ConvPage {
            val w = page.widthHu / 100.0; val h = page.heightHu / 100.0
            val bodyW = (if (page.bodyWidthHu > 0) page.bodyWidthHu else
                page.elements.filterIsInstance<HwpxElement.TextRun>().maxOfOrNull { it.xHu + it.widthHu } ?: (page.widthHu - 2 * page.bodyXHu)).coerceAtLeast(1000)
            val bodyH = if (page.bodyHeightHu > 0) page.bodyHeightHu else page.heightHu - 2 * page.bodyYHu
            val header = page.elements.filter { inHeader(it) }
            val footer = page.elements.filter { inFooter(page, it) }
            val body = readingOrder(page.elements.filter { !outsideBody(page, it) })
            val blocks = blocks(body, bodyW, 0L, 0L, top = true)
            // (A header's and footer's lines from their own top: no space before them.)
            fun band(els: List<HwpxElement>): List<ConvParagraph> {
                val top = els.minOfOrNull { it.yHu } ?: return emptyList()
                return blocks(els.map { it.at(it.xHu, it.yHu - top) }, bodyW, 0L, top, top = false).filterIsInstance<ConvParagraph>().map { withPageField(it) }
            }
            drawnAt = -1
            val headerParas = if (keepHeader) band(header) else emptyList()
            val footerParas = if (keepFooter) band(footer) else emptyList()
            val headerTop = header.minOfOrNull { it.yHu }?.let { bodyY + it / 100.0 } ?: 0.0
            val footerBottom = footer.maxOfOrNull { it.yHu + it.extentHu }?.let { h - (bodyY + it / 100.0) } ?: 0.0
            val right = (w - bodyX - bodyW / 100.0).coerceAtLeast(0.0)
            // A little room at the bottom: the writer's fonts may set the text a little longer. (More room,
            // where text runs on, fits more on a page than the document did, and pages come out fewer.)
            val bottom = ((h - bodyY - bodyH / 100.0) * BOTTOM_KEPT).coerceAtLeast(0.0)
            val stacked = floating.indices.sortedBy { floatingAt[it] }.map { floating[it] }
            return ConvPage(w, h, bodyX, right, bodyY, bottom, blocks, stacked, headerParas, headerTop.coerceAtLeast(0.0), footerParas, footerBottom.coerceAtLeast(0.0), restart = restart)
        }

        /** The page's number in [p]'s text as a PAGE field. */
        fun withPageField(p: ConvParagraph): ConvParagraph {
            val n = number?.toString() ?: return p
            if (p.runs.none { n in it.text }) return p
            val runs = ArrayList<ConvRun>()
            var done = false
            for (r in p.runs) {
                val m = if (done) null else Regex("(?<!\\d)$n(?!\\d)").find(r.text)
                if (m == null) { runs += r; continue }
                done = true
                if (m.range.first > 0) runs += r.copy(r.text.substring(0, m.range.first))
                runs += ConvRun(n, r.font, r.size, r.bold, r.italic, r.underline, r.color, r.script, "PAGE", r.spacing, r.scale)
                if (m.range.last + 1 < r.text.length) runs += r.copy(r.text.substring(m.range.last + 1))
            }
            return ConvParagraph(runs, p.align, p.leftIndent, p.rightIndent, p.firstLine, p.spaceBefore, p.lineHeight, p.image, p.tabs, p.shading, p.rightTabs, p.rtl, p.leader)
        }

        /**
         * [els] (positioned from a box at [ox], [oy] in the body, [width] wide) as blocks: lines joined into
         * paragraphs, tables, pictures. [top]: the page's own body (pictures there may float on the page).
         */
        fun blocks(els: List<HwpxElement>, width: Long, ox: Long, oy: Long, top: Boolean, after: Long? = null): List<ConvBlock> {
            val out = ArrayList<ConvBlock>()
            // Where the last block ended, for the space before the next.
            var bottom: Long? = after
            val lines = ArrayList<HwpxElement.TextRun>()
            val textRows = els.filterIsInstance<HwpxElement.TextRun>().map { it.yHu to it.yHu + it.heightHu }
            fun flush(endsParagraph: Boolean) {
                if (lines.isEmpty()) return
                val para = paragraph(lines, width, ox, oy, bottom)
                para.runsOn = !endsParagraph
                out += para
                val last = lines.last()
                bottom = last.yHu + ((para.lineHeight ?: (last.heightHu * pitchRatio / 100)) * 100).toLong()
                lines.clear()
            }
            for (e in els) {
                if (top) drawnAt = drawn[e.serial] ?: drawnAt
                when (e) {
                    is HwpxElement.TextRun -> {
                        // (A line above the one before starts afresh: another column, a box's own text.)
                        val prev = lines.lastOrNull()
                        if (prev != null && e.yHu < prev.yHu) flush(true)
                        lines += e
                        if (e.lastLine && !e.lineBreak) flush(true)
                    }
                    is HwpxElement.Table -> {
                        flush(true)
                        out += table(e, ox, oy, bottom)
                        bottom = e.yHu + e.heightHu
                    }
                    is HwpxElement.ImageEl, is HwpxElement.Equation -> {
                        flush(true)
                        // In the flow unless text runs beside it; then it floats where it was.
                        val beside = textRows.any { (a, b) -> a < e.yHu + e.extentHu && b > e.yHu }
                        val img = picture(e, ox, oy, floats = beside) ?: continue
                        if (beside) float(img)
                        else {
                            val space = bottom?.let { (e.yHu - it).coerceAtLeast(0) } ?: e.yHu.coerceAtLeast(0)
                            val center = kotlin.math.abs((e.xHu + e.widthHu / 2) - width / 2) < width / 20
                            out += ConvParagraph(emptyList(), if (center) ConvAlign.CENTER else ConvAlign.LEFT, leftIndent = if (center) 0.0 else e.xHu / 100.0,
                                spaceBefore = space / 100.0, image = img).also { it.at = at(e, ox, oy) }
                            bottom = e.yHu + e.extentHu
                        }
                    }
                    is HwpxElement.Drawing -> {
                        // (A shape alone floats: a paragraph's shading or border drawn behind its lines doesn't end it.)
                        if (e.content.isNotEmpty()) flush(true)
                        // A text box's text goes in the flow where the box is; a shape floats where it was, drawn as a picture.
                        if (e.content.isNotEmpty()) {
                            // A text box's frame behind its text.
                            if (e.content.any { it is HwpxElement.TextRun }) drawing(e, ox, oy)?.let { float(it) }
                            // (Its lines where they lie in this box: the box's place sets their indents and the space before them.)
                            out += blocks(e.content.map { it.at(it.xHu + e.xHu, it.yHu + e.yHu) }, width, ox, oy, top = false, after = bottom)
                            // (What follows is spaced from where its text ends: the box's empty part comes off the flow,
                            // and a group of shapes, floating, takes none of it.)
                            val text = e.content.filter { it !is HwpxElement.Drawing }
                            if (text.isNotEmpty()) bottom = maxOf(bottom ?: 0L, e.yHu + text.maxOf { it.yHu + it.extentHu })
                        } else drawing(e, ox, oy)?.let { float(it) }
                    }
                }
            }
            flush(lines.lastOrNull()?.let { it.lastLine && !it.lineBreak } ?: true)
            return out
        }

        private fun at(e: HwpxElement, ox: Long, oy: Long) = doubleArrayOf(
            bodyX + (ox + e.xHu) / 100.0, bodyY + (oy + e.yHu) / 100.0,
            bodyX + (ox + e.xHu + e.widthHu) / 100.0, bodyY + (oy + e.yHu + e.extentHu) / 100.0
        )

        /** Lines of one paragraph (or the part of one on this page) as a paragraph. */
        fun paragraph(lines: List<HwpxElement.TextRun>, width: Long, ox: Long, oy: Long, bottom: Long?): ConvParagraph {
            val first = lines[0]
            val next = lines.getOrNull(1)
            val runs = ArrayList<ConvRun>()
            val tabs = ArrayList<Double>()
            val rightTabs = ArrayList<Double>()
            var leader: Char? = null
            fun add(r: ConvRun) {
                val last = runs.lastOrNull()
                if (last != null && sameStyle(last, r)) runs[runs.size - 1] = last.copy(last.text + r.text) else runs += r
            }
            for (l in lines) {
                var x = l.xHu.toDouble()
                // Where the line's last tab ends: what follows ending at the line's end was set by a right tab.
                val lastTab = l.spans.indexOfLast { it.text == "\t" }
                for ((k, s) in l.spans.withIndex()) {
                    val inline = s.inline
                    if (inline != null) {
                        // A picture or equation in a line of text stays in it, like a character.
                        picture(inline, 0, 0, floats = false)?.let { img -> run(s)?.let { r -> runs += r.copy(INLINE, img) } }
                        x += s.tabHu ?: inline.widthHu
                        continue
                    }
                    if (s.text == "\t") {
                        x += (s.tabHu ?: 0L)
                        val end = l.xHu + l.widthHu
                        val rest = if (k == lastTab && first.align != ParaAlign.CENTER && first.align != ParaAlign.RIGHT) l.spans.drop(k + 1).sumOf { (it.tabHu ?: it.inline?.widthHu)?.toDouble() ?: spanWidthHu(it).toDouble() } else -1.0
                        if (rest > 0 && kotlin.math.abs(x + rest - end) < 300) {
                            if (rightTabs.size < 5 && rightTabs.none { kotlin.math.abs(it - end / 100.0) < 0.5 }) rightTabs += end / 100.0
                            if (s.leader != null) leader = s.leader
                        } else if (tabs.size < 20 && tabs.none { kotlin.math.abs(it - x / 100.0) < 0.5 }) tabs += (x / 100.0)
                    } else if (s.text.isNotEmpty()) x += spanWidthHu(s)
                    run(s)?.let { add(it) }
                }
                // A line the text broke goes on in the same paragraph, on a new line;
                // (Hangul's lines drop the spaces they end in.)
                if (l.lineBreak && l !== lines.last()) runs.lastOrNull()?.let { add(it.copy("\n")) }
                else if (l.spaceAfter && !l.lastLine) runs.lastOrNull()?.let { add(it.copy(" ")) }
            }
            val size = runs.filter { it.text.isNotBlank() }.maxOfOrNull { it.size } ?: first.sizePt.toDouble()
            val pitch = if (next != null) lines.zipWithNext { a, b -> b.yHu - a.yHu }.filter { it > 0 }.sorted().let { it.getOrNull(it.size / 2) }?.div(100.0) else null
            val left = (next ?: first).xHu
            val right = width - ((next ?: first).xHu + (next ?: first).widthHu)
            val align = when (first.align) {
                ParaAlign.CENTER -> ConvAlign.CENTER
                ParaAlign.RIGHT -> ConvAlign.RIGHT
                ParaAlign.JUSTIFY, ParaAlign.DISTRIBUTE -> ConvAlign.JUSTIFY
                ParaAlign.LEFT -> ConvAlign.LEFT
            }
            val space = (first.yHu - (bottom ?: 0L)).coerceAtLeast(0)
            return ConvParagraph(
                runs, align, leftIndent = left / 100.0, rightIndent = right.coerceAtLeast(0) / 100.0,
                firstLine = (first.xHu - left) / 100.0, spaceBefore = space / 100.0,
                lineHeight = pitch ?: (first.heightHu * pitchRatio / 100).coerceAtLeast(size), tabs = tabs.sorted(), rightTabs = rightTabs,
                leader = leader
            ).also { p ->
                val l = lines.last()
                p.at = doubleArrayOf(bodyX + (ox + left) / 100.0, bodyY + (oy + first.yHu) / 100.0, bodyX + (ox + width - right.coerceAtLeast(0)) / 100.0, bodyY + (oy + l.yHu + l.heightHu) / 100.0)
            }
        }

        fun run(s: Span): ConvRun? {
            if (s.text.isEmpty()) return null
            val st = s.style
            val size = st.sizePt.toDouble().coerceIn(1.0, 400.0)
            return ConvRun(
                s.text, fontOf(s) ?: "", size, st.bold, st.italic, st.underline, st.colorArgb or (0xFF shl 24), st.script,
                spacing = st.spacingPercent / 100.0 * size, scale = st.widthPercent.coerceIn(50, 200)
            )
        }

        fun table(t: HwpxElement.Table, ox: Long, oy: Long, bottom: Long?): ConvTable {
            val cols = t.columnWidthsHu
            val cells = ArrayList<ConvCell>()
            for ((r, row) in t.cells.withIndex()) for ((c, cell) in row.withIndex()) {
                cell ?: continue
                val w = cols.drop(c).take(cell.colSpan.coerceAtLeast(1)).sum()
                val cx = cols.take(c).sum(); val cy = t.rowHeightsHu.take(r).sum()
                cells += ConvCell(r, c, cell.rowSpan.coerceAtLeast(1), cell.colSpan.coerceAtLeast(1), cellBlocks(cell, w, ox + t.xHu + cx, oy + t.yHu + cy),
                    cell.borderFill?.fillArgb, border(cell, 0), border(cell, 1), border(cell, 2), border(cell, 3), cell.vAlign)
            }
            val space = bottom?.let { (t.yHu - it).coerceAtLeast(0) } ?: t.yHu.coerceAtLeast(0)
            return ConvTable(t.xHu / 100.0, cols.map { it / 100.0 }, t.rowHeightsHu.map { it / 100.0 }, cells, space / 100.0).also {
                it.at = at(t, ox, oy); it.continued = t.continued; it.repeatedRows = t.repeatedRows
            }
        }

        /** A cell's blocks, indents from where its text starts (the writers give cells their own margins). */
        fun cellBlocks(cell: TableCell, width: Long, ox: Long, oy: Long): List<ConvBlock> {
            val runs = cell.elements.filterIsInstance<HwpxElement.TextRun>()
            val padL = runs.minOfOrNull { it.xHu }?.coerceAtLeast(0) ?: 0L
            val padR = runs.minOfOrNull { width - it.xHu - it.widthHu }?.coerceAtLeast(0) ?: 0L
            val inner = cell.elements.map { if (it is HwpxElement.TextRun) it.copy(xHu = it.xHu - padL) else it }
            val padTop = cell.elements.minOfOrNull { it.yHu }?.coerceAtLeast(0) ?: 0L
            return blocks(inner.map { if (it is HwpxElement.TextRun) it.copy(yHu = it.yHu - padTop) else it }, (width - padL - padR).coerceAtLeast(100), ox + padL, oy + padTop, top = false)
        }

        /** A side's line (0 top, 1 bottom, 2 left, 3 right); a cell without borders set has the thin grid. */
        fun border(cell: TableCell, side: Int): ConvBorder? {
            val bf = cell.borderFill ?: return ConvBorder(0.5, 0xFF000000.toInt())
            val b = when (side) { 0 -> bf.top; 1 -> bf.bottom; 2 -> bf.left; else -> bf.right } ?: return null
            return ConvBorder((b.widthHu / 100.0).coerceIn(0.25, 6.0), b.argb or (0xFF shl 24))
        }

        /** A drawn shape as a picture floating where it was (none where the platform can't draw). */
        fun drawing(d: HwpxElement.Drawing, ox: Long, oy: Long): ConvImage? {
            if (d.lineArgb == null && d.fillArgb == null) return null
            val lw = if (d.lineArgb != null) (d.lineWidthHu / 100.0).coerceIn(0.25, 20.0) else 0.0
            val pad = lw / 2 + 0.5
            val w = d.widthHu / 100.0; val h = d.heightHu / 100.0
            val bw = w + 2 * pad; val bh = h + 2 * pad
            val x = bodyX + (ox + d.xHu) / 100.0 - pad; val y = bodyY + (oy + d.yHu) / 100.0 - pad
            if (mark) return ConvImage(PLACEHOLDER, true, 1, 1, bw, bh, x, y, floats = true)
            // In the box's own points, from its corner (the padding included).
            val path: List<DoubleArray> = when (d.kind) {
                DrawingKind.ELLIPSE -> ellipse(pad, pad, w, h)
                DrawingKind.RECTANGLE -> rounded(pad, pad, w, h, minOf(w, h) * d.cornerPercent.coerceIn(0, 50) / 100.0)
                DrawingKind.LINE, DrawingKind.POLYGON -> d.points.map { (px, py) -> doubleArrayOf(pad + px / 100.0, pad + py / 100.0) }
            }
            if (path.size < 2) return null
            val closed = d.kind != DrawingKind.LINE
            val fill = if (closed) d.fillArgb else null
            val shape = PdfShape(listOf(if (closed) path + doubleArrayOf(path[0][0], path[0][1]) else path), emptyList(),
                fill?.let { it and 0xFFFFFF }, d.lineArgb?.let { it and 0xFFFFFF }, lw.coerceAtLeast(0.5), false, null,
                ((fill ?: 0) ushr 24).let { if (it == 0) 1.0 else it / 255.0 }, ((d.lineArgb ?: 0) ushr 24).let { if (it == 0) 1.0 else it / 255.0 })
            val scale = minOf(3.0, kotlin.math.sqrt(2_000_000.0 / (bw * bh))).coerceAtLeast(0.5)
            val pw = (bw * scale).toInt().coerceIn(1, 8000); val ph = (bh * scale).toInt().coerceIn(1, 8000)
            val px = rasterize(listOf(shape), pw, ph, scale, 0.0, 0.0) ?: return null
            return ConvImage(PdfImages.png(px), true, pw, ph, bw, bh, x, y, floats = true)
        }

        /** A picture or an equation (drawn as one) as a picture. */
        fun picture(e: HwpxElement, ox: Long, oy: Long, floats: Boolean): ConvImage? = when (e) {
            is HwpxElement.ImageEl -> image(e, ox, oy, floats)
            is HwpxElement.Equation -> {
                val w = e.widthHu / 100.0; val h = e.heightHu / 100.0
                val x = (if (floats) bodyX else 0.0) + (ox + e.xHu) / 100.0
                val y = (if (floats) bodyY else 0.0) + (oy + e.yHu) / 100.0
                if (mark) ConvImage(PLACEHOLDER, true, 1, 1, w, h, x, y, floats)
                else rasterizeEquation(e, EQUATION_PX_PER_HU)?.let { px -> ConvImage(PdfImages.png(px), true, px.width, px.height, w, h, x, y, floats) }
            }
            else -> null
        }

        /** A picture as PNG or JPEG (other kinds decoded where the platform can), placed from the page's top left if it [floats]. */
        fun image(e: HwpxElement.ImageEl, ox: Long, oy: Long, floats: Boolean): ConvImage? {
            val raw = try { picture(e) } catch (x: Exception) { null } ?: return null
            val (data, png, size) = (if (mark) null else e.crop?.let { cropped(raw, it) }) ?: pictureData(raw) ?: return null
            val w = e.widthHu / 100.0; val h = e.heightHu / 100.0
            val x = if (floats) bodyX + (ox + e.xHu) / 100.0 else (ox + e.xHu) / 100.0
            val y = if (floats) bodyY + (oy + e.yHu) / 100.0 else (oy + e.yHu) / 100.0
            return ConvImage(data, png, size.first, size.second, w, h, x, y, floats)
        }

        /** The part of the picture [c] leaves, as PNG (JPEG from a JPEG where it can be encoded); null where it can't be decoded. */
        private fun cropped(raw: ByteArray, c: ImageCrop): Triple<ByteArray, Boolean, Pair<Int, Int>>? {
            val px = decodePicture(raw, Limits.MAX_PIXELS) ?: return null
            val x0 = (c.left * px.width).toInt().coerceIn(0, px.width - 1); val y0 = (c.top * px.height).toInt().coerceIn(0, px.height - 1)
            val x1 = (px.width - c.right * px.width).toInt().coerceIn(x0 + 1, px.width); val y1 = (px.height - c.bottom * px.height).toInt().coerceIn(y0 + 1, px.height)
            val w = x1 - x0; val h = y1 - y0
            val out = Pixels(w, h, IntArray(w * h) { i -> px.argb[(y0 + i / w) * px.width + x0 + i % w] })
            if (jpegSize(raw) != null) encodeJpeg(out)?.let { return Triple(it, false, w to h) }
            return Triple(PdfImages.png(out), true, w to h)
        }

        private fun pictureData(raw: ByteArray): Triple<ByteArray, Boolean, Pair<Int, Int>>? {
            if (mark) return Triple(raw, true, 1 to 1)
            pngSize(raw)?.let { return Triple(raw, true, it) }
            jpegSize(raw)?.let { return Triple(raw, false, it) }
            // A metafile goes over as itself, a WMF with the header that gives its size.
            if (Metafile.isEmf(raw) || Metafile.isPlaceableWmf(raw)) return Triple(raw, false, 1 to 1)
            if (Metafile.isRawWmf(raw)) return Metafile.wmfFromRaw(raw)?.let { Triple(it, false, 1 to 1) }
            val bytes = if (raw.size > 4 && (raw[0] == 'I'.code.toByte() || raw[0] == 'M'.code.toByte()) && raw[1] == raw[0]) TiffDecoder.toBmp(raw) ?: return null else raw
            val px = decodePicture(bytes, Limits.MAX_PIXELS) ?: return null
            return Triple(PdfImages.png(px), true, px.width to px.height)
        }
    }

    /** An ellipse in [w] x [h] at [x], [y]: four Bézier quarters (start point, then ends with their controls). */
    private fun ellipse(x: Double, y: Double, w: Double, h: Double): List<DoubleArray> {
        val k = 0.5523; val cx = x + w / 2; val cy = y + h / 2; val rx = w / 2; val ry = h / 2
        return listOf(
            doubleArrayOf(cx + rx, cy),
            doubleArrayOf(cx, cy + ry, cx + rx, cy + ry * k, cx + rx * k, cy + ry),
            doubleArrayOf(cx - rx, cy, cx - rx * k, cy + ry, cx - rx, cy + ry * k),
            doubleArrayOf(cx, cy - ry, cx - rx, cy - ry * k, cx - rx * k, cy - ry),
            doubleArrayOf(cx + rx, cy, cx + rx * k, cy - ry, cx + rx, cy - ry * k),
        )
    }

    /** A rectangle with corners rounded by [r]. */
    private fun rounded(x: Double, y: Double, w: Double, h: Double, r: Double): List<DoubleArray> {
        if (r <= 0.01) return listOf(doubleArrayOf(x, y), doubleArrayOf(x + w, y), doubleArrayOf(x + w, y + h), doubleArrayOf(x, y + h))
        val k = r * (1 - 0.5523)
        return listOf(
            doubleArrayOf(x + r, y), doubleArrayOf(x + w - r, y), doubleArrayOf(x + w, y + r, x + w - k, y, x + w, y + k),
            doubleArrayOf(x + w, y + h - r), doubleArrayOf(x + w - r, y + h, x + w, y + h - k, x + w - k, y + h),
            doubleArrayOf(x + r, y + h), doubleArrayOf(x, y + h - r, x + k, y + h, x, y + h - k),
            doubleArrayOf(x, y + r), doubleArrayOf(x + r, y, x, y + k, x + k, y),
        )
    }

    private fun sameStyle(a: ConvRun, b: ConvRun) = a.image == null && b.image == null && a.font == b.font && a.size == b.size && a.bold == b.bold && a.italic == b.italic &&
        a.underline == b.underline && a.color == b.color && a.script == b.script && a.spacing == b.spacing && a.scale == b.scale && a.field == b.field

    private fun ConvRun.copy(text: String, image: ConvImage? = this.image) = ConvRun(text, font, size, bold, italic, underline, color, script, field, spacing, scale, mono, serif, rtl, csFont, image)

    /** The text of a run standing for a picture. */
    private const val INLINE = "\uFFFC"

    private fun pngSize(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 24 || b[0] != 0x89.toByte() || b[1] != 'P'.code.toByte() || b[2] != 'N'.code.toByte() || b[3] != 'G'.code.toByte()) return null
        fun be(i: Int) = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
        return (be(16) to be(20)).takeIf { it.first > 0 && it.second > 0 }
    }

    /** A JPEG's size from its frame header. */
    private fun jpegSize(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 9 < b.size) {
            if (b[i] != 0xFF.toByte()) { i++; continue }
            val m = b[i + 1].toInt() and 0xFF
            if (m == 0xFF) { i++; continue }
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                val h = ((b[i + 5].toInt() and 0xFF) shl 8) or (b[i + 6].toInt() and 0xFF)
                val w = ((b[i + 7].toInt() and 0xFF) shl 8) or (b[i + 8].toInt() and 0xFF)
                return (w to h).takeIf { w > 0 && h > 0 }
            }
            i += 2 + len
        }
        return null
    }
}
