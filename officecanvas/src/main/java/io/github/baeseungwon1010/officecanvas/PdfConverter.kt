package io.github.baeseungwon1010.officecanvas

import io.github.baeseungwon1010.officecanvas.convert.ConvImage
import io.github.baeseungwon1010.officecanvas.convert.ConvPage
import io.github.baeseungwon1010.officecanvas.convert.DocxWriter
import io.github.baeseungwon1010.officecanvas.convert.HwpWriter
import io.github.baeseungwon1010.officecanvas.convert.HwpxWriter
import io.github.baeseungwon1010.officecanvas.convert.PageSink
import io.github.baeseungwon1010.officecanvas.convert.PdfFit
import io.github.baeseungwon1010.officecanvas.convert.PdfLayout
import io.github.baeseungwon1010.officecanvas.convert.PageRuns
import io.github.baeseungwon1010.officecanvas.pdf.PdfCrypt
import io.github.baeseungwon1010.officecanvas.pdf.PdfDocument
import io.github.baeseungwon1010.officecanvas.pdf.PdfPageReader
import io.github.baeseungwon1010.officecanvas.util.Limits
import java.io.File
import java.io.OutputStream

/** The document formats [PdfConverter] writes. */
enum class ConvertFormat {
    /** Word (.docx). */
    DOCX,

    /** Hangul (.hwpx, OWPML). */
    HWPX,

    /** Hangul 5.0 binary (.hwp). */
    HWP
}

/**
 * Turns a PDF into an editable document: its text read with each font's encoding,
 * rebuilt into paragraphs (alignment, indents, spacing, fonts, sizes, weights and
 * colors), tables (from the PDF's rulings, with merged cells, borders and shading),
 * and pictures, page by page in reading order. Scanned pages without a text layer
 * come out as their pictures.
 *
 * ```
 * PdfConverter.convert(pdf, File(dir, "out.docx"), ConvertFormat.DOCX)
 * ```
 *
 * Conversion runs on the calling thread. Android's graphics draw the PDF's drawings as
 * pictures and lay the document out once more to keep each PDF page to one page;
 * without them (a plain JVM) both are left out.
 */
object PdfConverter {

    /** Documents longer than this are converted up to this many pages. */
    const val MAX_PAGES = Limits.MAX_PAGES

    /** Documents up to this long are laid out again to keep each PDF page to one page. */
    private const val MAX_FIT_PAGES = 300

    /**
     * Converts [pdf] into [output] in [format].
     *
     * @return the number of pages converted.
     * @throws OfficeCanvasException if the file isn't a PDF, needs a password, or is damaged beyond reading.
     */
    @JvmStatic
    fun convert(pdf: File, output: File, format: ConvertFormat): Int {
        val tmp = File(output.parentFile, output.name + ".part")
        try {
            val pages = tmp.outputStream().buffered().use { convert(pdf, it, format) }
            if (output.exists()) output.delete()
            if (!tmp.renameTo(output)) { tmp.copyTo(output, overwrite = true); tmp.delete() }
            return pages
        } finally {
            tmp.delete()
        }
    }

    /** Converts [pdf], writing the document to [output] (which is left open). */
    @JvmStatic
    fun convert(pdf: File, output: OutputStream, format: ConvertFormat): Int {
        try {
            PdfDocument.open(pdf).use { doc ->
                val pages = doc.pages.take(MAX_PAGES)
                if (pages.isEmpty()) throw OfficeCanvasException("${pdf.name} has no pages")
                val reader = PdfPageReader(doc)
                // First: what repeats at the pages' tops and bottoms (headers and
                // footers, on at least two pages and most of them).
                // A line with a number repeats only when the number goes with the page's
                // (section numbers at the tops of pages don't), and a header stays where it
                // is (a line of the text that happens to begin each page doesn't).
                val seen = HashMap<String, MutableList<Pair<Int, List<Int>>>>()
                val heights = HashMap<String, MutableList<Double>>()
                // And pictures at one place on the pages (a logo, a banner): they float there.
                val placed = HashMap<String, Int>()
                for ((i, p) in pages.withIndex()) {
                    val c = reader.read(p)
                    for ((k, band) in PdfLayout.bandKeys(c)) {
                        seen.getOrPut(k) { ArrayList() } += i to band.numbers
                        heights.getOrPut(k) { ArrayList() } += band.baseline
                    }
                    for (key in c.pictures.map { PdfLayout.placeKey(it) }.toSet()) placed.merge(key, 1, Int::plus)
                }
                val decorations = placed.filterValues { it >= 2 && it >= pages.size * 0.4 }.keys
                fun mostly(values: List<Int>, of: Int) = values.isNotEmpty() && values.groupingBy { it }.eachCount().maxOf { it.value } >= of * 0.8
                val repeated = seen.filter { (k, occ) ->
                    val ys = heights.getValue(k).sorted(); val median = ys[ys.size / 2]
                    occ.size >= 2 && occ.size >= pages.size * 0.4 && ys.count { Math.abs(it - median) <= 3 } >= ys.size * 0.8 &&
                        (0 until occ.maxOf { it.second.size }).all { n ->
                            // Each number in the line stays the same (a year) or goes with the page number.
                            val vals = occ.mapNotNull { (_, nums) -> nums.getOrNull(n) }
                            mostly(vals, occ.size) || mostly(occ.mapNotNull { (i, nums) -> nums.getOrNull(n)?.minus(i) }, occ.size)
                        }
                }.keys
                // Then where the content lies on each page (for one set of margins per
                // page size), and the commonest font.
                val margins = ArrayList<DoubleArray?>()
                val fonts = HashMap<String, Int>()
                var hangul = 0; var latin = 0; var serif = 0; var sans = 0
                for ((i, p) in pages.withIndex()) {
                    val c = reader.read(p)
                    margins += PdfLayout.margins(c, repeated, i + 1, decorations)
                    for (ch in c.chars) if (ch.text.isNotBlank()) {
                        fonts.merge(ch.font.family, 1, Int::plus)
                        // (Digits and signs are in every script's fonts: letters decide.)
                        if (ch.text[0] in '\uAC00'..'\uD7A3') hangul++ else if (ch.text[0].isLetter()) latin++
                        if (ch.font.family.isEmpty()) { if (ch.font.serif) serif++ else sans++ }
                    }
                }
                val sizes = pages.map { Math.round(it.cropBox[2] - it.cropBox[0]) to Math.round(it.cropBox[3] - it.cropBox[1]) }
                val shared = HashMap<Pair<Long, Long>, DoubleArray>()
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
                    for ((i, p) in pages.withIndex()) {
                        val c = reader.read(p)
                        val pictures = c.pictures.mapNotNull { pic ->
                            // (Drawings float where they were: in the flow, a decoration or a box drawn round
                            // text would push the text along.)
                            pic.image()?.let { ConvImage(it.data, it.png, it.width, it.height, pic.w, pic.h, pic.x, pic.y, it.text || pic.drawing || PdfLayout.placeKey(pic) in decorations) }
                        }
                        var page = PdfLayout.page(c, pictures, shared[sizes[i]], repeated, i + 1)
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
                val tight = HashMap<Int, Int>()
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
        } catch (e: OfficeCanvasException) {
            throw e
        } catch (e: PdfCrypt.PasswordException) {
            throw OfficeCanvasException("${pdf.name} needs a password to open", e)
        } catch (e: PdfDocument.ParseException) {
            throw OfficeCanvasException("${pdf.name} isn't a readable PDF: ${e.message}", e)
        } catch (e: Exception) {
            throw OfficeCanvasException("could not convert ${pdf.name}: ${e.message}", e)
        } catch (e: OutOfMemoryError) {
            throw OfficeCanvasException("ran out of memory converting ${pdf.name}", e)
        } catch (e: StackOverflowError) {
            throw OfficeCanvasException("${pdf.name} is nested too deeply to convert", e)
        }
    }
}
