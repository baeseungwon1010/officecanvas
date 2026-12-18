package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.pdf.PdfImages
import io.github.baeseungwon1010.officecanvas.ConvertFormat
import io.github.baeseungwon1010.officecanvas.base.ByteSink
import io.github.baeseungwon1010.officecanvas.base.ByteSource
import io.github.baeseungwon1010.officecanvas.pdf.PdfDocument
import io.github.baeseungwon1010.officecanvas.pdf.PdfPageReader
import io.github.baeseungwon1010.officecanvas.util.Limits
import io.github.baeseungwon1010.officecanvas.base.roundHalfUp
import kotlin.math.abs

/**
 * A PDF turned into an editable document (what PdfConverter does on Android, and the web
 * build in the browser): read page by page, laid out, and written as Word or Hangul.
 */
internal object PdfConversion {

    /** Documents longer than this are converted up to this many pages. */
    const val MAX_PAGES = Limits.MAX_PAGES

    /** Documents up to this long are laid out again to keep each PDF page to one page. */
    private const val MAX_FIT_PAGES = 300

    /** A white pixel as PNG: what a picture is while the document is laid out only to be measured. */
    private val PLACEHOLDER: ByteArray by lazy { PdfImages.png(byteArrayOf(-1, -1, -1), 1, 1, false) }

    class NoPagesException : Exception("the PDF has no pages")

    /**
     * Converts the PDF in [source] (closed when done) into [output] in [format].
     * @return the number of pages converted.
     */
    fun convert(source: ByteSource, output: ByteSink, format: ConvertFormat): Int {
        PdfDocument.open(source).use { doc ->
            val pages = doc.pages.take(MAX_PAGES)
            if (pages.isEmpty()) throw NoPagesException()
            val reader = PdfPageReader(doc)
            // First: what repeats at the pages' tops and bottoms (headers and
            // footers, on at least two pages and most of them).
            // A line with a number repeats only when the number goes with the page's
            // (section numbers at the tops of pages don't), and a header stays where it
            // is (a line of the text that happens to begin each page doesn't).
            val seen = HashMap<String, MutableList<Pair<Int, List<Int>>>>()
            val heights: MutableMap<String, MutableList<Double>> = HashMap()
            // And pictures at one place on the pages (a logo, a banner): they float there.
            val placed: MutableMap<String, Int> = HashMap()
            for ((i, p) in pages.withIndex()) {
                val c = reader.read(p)
                for ((k, band) in PdfLayout.bandKeys(c)) {
                    seen.getOrPut(k) { ArrayList() } += i to band.numbers
                    heights.getOrPut(k) { ArrayList() } += band.baseline
                }
                for (key in c.pictures.map { PdfLayout.placeKey(it) }.toSet()) placed[key] = (placed[key] ?: 0) + 1
            }
            val decorations = placed.filterValues { it >= 2 && it >= pages.size * 0.4 }.keys
            fun mostly(values: List<Int>, of: Int) = values.isNotEmpty() && values.groupingBy { it }.eachCount().maxOf { it.value } >= of * 0.8
            val repeated = seen.filter { (k, occ) ->
                val ys = heights.getValue(k).sorted(); val median = ys[ys.size / 2]
                occ.size >= 2 && occ.size >= pages.size * 0.4 && ys.count { abs(it - median) <= 3 } >= ys.size * 0.8 &&
                    (0 until occ.maxOf { it.second.size }).all { n ->
                        // Each number in the line stays the same (a year) or goes with the page number.
                        val vals = occ.mapNotNull { (_, nums) -> nums.getOrNull(n) }
                        mostly(vals, occ.size) || mostly(occ.mapNotNull { (i, nums) -> nums.getOrNull(n)?.minus(i) }, occ.size)
                    }
            }.keys
            // Then where the content lies on each page (for one set of margins per
            // page size), and the commonest font.
            val margins = ArrayList<DoubleArray?>()
            val fonts: MutableMap<String, Int> = HashMap()
            var hangul = 0; var latin = 0; var serif = 0; var sans = 0
            // And the words, to tell a hyphen splitting a word at a line's end from the word's own.
            val hyphens = Hyphens()
            for ((i, p) in pages.withIndex()) {
                val c = reader.read(p)
                hyphens.scan(c.chars)
                margins += PdfLayout.margins(c, repeated, i + 1, decorations)
                for (ch in c.chars) if (ch.text.isNotBlank()) {
                    fonts[ch.font.family] = (fonts[ch.font.family] ?: 0) + 1
                    // (Digits and signs are in every script's fonts: letters decide.)
                    if (ch.text[0] in '\uAC00'..'\uD7A3') hangul++ else if (ch.text[0].isLetter()) latin++
                    if (ch.font.family.isEmpty()) { if (ch.font.serif) serif++ else sans++ }
                }
            }
            val sizes = pages.map { roundHalfUp(it.cropBox[2] - it.cropBox[0]) to roundHalfUp(it.cropBox[3] - it.cropBox[1]) }
            val shared: MutableMap<Pair<Long, Long>, DoubleArray> = HashMap()
            for ((i, m) in margins.withIndex()) {
                m ?: continue
                val key = sizes[i]
                val cur = shared[key]
                shared[key] = if (cur == null) m.copyOf() else DoubleArray(4) { k -> minOf(cur[k], m[k]) }
            }
            // Some room at the bottom: the fonts a word processor sets the text in
            // may run a little longer than the PDF's, and a page is never meant to
            // overflow into the next (each PDF page starts a page).
            // (How far down any page's content goes, before that: a paragraph runs onto the next
            // page only from there.)
            val lowest = shared.mapValues { it.value[3] }
            for (m in shared.values) m[3] = m[3] * 0.4
            // (Type 3 fonts and fonts named by number have no name to give: a Korean or Latin
            // default then, with serifs if theirs have them.)
            // A named font sets the rest only if it sets a good part of the text (not a title's alone).
            val total = fonts.values.sum()
            val font = fonts.filterKeys { it.isNotBlank() }.maxByOrNull { it.value }?.takeIf { it.value * 4 >= total }?.key ?: when {
                hangul > latin -> if (serif > sans) "바탕" else "맑은 고딕"
                else -> if (serif > sans) "Times New Roman" else "Arial"
            }
            // The pages as read for measuring, kept from one round of PdfFit to the next: their pictures
            // are placeholders, so they hold little, and reading a page is the slow part (above all in
            // the browser). The document itself is read again, with its pictures.
            val measured = HashMap<Int, ConvPage>()
            // Pages as laid out, [tight]er where that was needed, [mark]ed for PdfFit.
            fun writePages(sink: PageSink, tight: Map<Int, Int>, fixed: Set<Int>, mark: Boolean) {
                // A page is written once the next is read, so a paragraph run onto that one joins it
                // (not while fitting: the marks there are per PDF page).
                var pending: ConvPage? = null
                var pendingSize = 0L to 0L
                fun emit(page: ConvPage, size: Pair<Long, Long>) {
                    val prev = pending
                    val prevSize = pendingSize.also { pendingSize = size }
                    if (prev == null) { pending = page; return }
                    // (Only in a Word file: Hangul's can't break a page inside a paragraph, so the pages would shift.)
                    val joined = if (mark || format != ConvertFormat.DOCX) null else PageRuns.join(prev, page, lowest[prevSize]?.let { prev.height - it })
                    if (joined != null && joined.second.blocks.isEmpty() && joined.second.floating.isEmpty()) {
                        // A page that was all one paragraph: it may run on again.
                        pending = joined.first; return
                    }
                    sink.page(joined?.first ?: prev)
                    pending = joined?.second ?: page
                }
                fun read(i: Int, p: PdfDocument.Page): ConvPage {
                    val c = reader.read(p)
                    val pictures = c.pictures.mapNotNull { pic ->
                        // (Drawings float where they were: in the flow, a decoration or a box drawn round
                        // text would push the text along.)
                        // (Laid out only to be measured, a picture is a placeholder of its size: its bytes go unread.)
                        pic.image()?.let { img ->
                            val data = if (mark) PLACEHOLDER else img.data ?: return@let null
                            ConvImage(data, mark || img.png, img.width, img.height, pic.w, pic.h, pic.x, pic.y, img.text || pic.drawing || PdfLayout.placeKey(pic) in decorations)
                        }
                    }
                    return PdfLayout.page(c, pictures, shared[sizes[i]], repeated, i + 1, hyphens)
                }
                for ((i, p) in pages.withIndex()) {
                    var page = if (mark) measured.getOrPut(i) { read(i, p) } else read(i, p)
                    // A page that runs over however tight is set at fixed places in a Word file, as tight as it goes in Hangul's.
                    // A slide (a page much wider than tall) is a designed page: in a Word file its blocks stay where they are.
                    val slide = page.width > page.height * 1.2
                    if (slide && format == ConvertFormat.DOCX && !mark) page = PdfFit.fixed(page)
                    else if (i in fixed) page = if (format == ConvertFormat.DOCX) PdfFit.fixed(page) else PdfFit.tighten(page, PdfFit.STEPS)
                    else tight[i]?.let { step -> page = PdfFit.tighten(page, step) }
                    if (mark) page = PdfFit.marked(page, i)
                    emit(page, sizes[i])
                }
                pending?.let { sink.page(it) }
                sink.finish()
            }
            fun write(sink: PageSink, tight: Map<Int, Int>, fixed: Set<Int>, mark: Boolean) = try {
                writePages(sink, tight, fixed, mark)
            } catch (e: Throwable) {
                sink.abort()
                throw e
            }
            // Each PDF page should stay one page: laid out as a word processor would, pages whose
            // text runs onto the next are set tighter, a step at a time.
            val tight: MutableMap<Int, Int> = HashMap()
            var fixed = emptySet<Int>()
            if (pages.size <= MAX_FIT_PAGES) for (round in 0..PdfFit.STEPS) {
                val spill = PdfFit.spilling(font) { write(it, tight, emptySet(), mark = true) }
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
}
