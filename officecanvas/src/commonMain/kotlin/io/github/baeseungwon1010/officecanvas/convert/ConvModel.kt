package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.base.Digest
import io.github.baeseungwon1010.officecanvas.base.hex2
import io.github.baeseungwon1010.officecanvas.metafile.Metafile

/**
 * A document rebuilt from a PDF's pages, for the writers (DOCX, HWPX, HWP):
 * paragraphs of styled runs, tables and pictures in reading order, page by page.
 * Lengths are in points; x positions are from the page's left margin.
 */
internal class ConvDocument(val pages: List<ConvPage>)

internal class ConvPage(
    val width: Double, val height: Double,
    val marginLeft: Double, val marginRight: Double, val marginTop: Double, val marginBottom: Double,
    val blocks: List<ConvBlock>,
    /** Pictures behind the text (backgrounds, ones the text runs over), placed from the page's top left. */
    val floating: List<ConvImage> = emptyList(),
    /** Text repeated at the top and bottom of the pages, and how far it is from the page's edge. */
    val header: List<ConvParagraph> = emptyList(), val headerTop: Double = 0.0,
    val footer: List<ConvParagraph> = emptyList(), val footerBottom: Double = 0.0,
    /** Each block set where [ConvBlock.at] says rather than one after another (a page that wouldn't fit flowing). */
    val fixed: Boolean = false,
    /** It goes on from the page before (a paragraph run onto it was joined to that page's): no page break before it. */
    val continues: Boolean = false,
    /** The page number the document starts over at on this page (a new section starts here); null where numbering goes on. */
    val restart: Int? = null
)

internal enum class ConvAlign { LEFT, CENTER, RIGHT, JUSTIFY }

internal sealed class ConvBlock {
    /** Where it lies on the page (left, top, right, bottom), for a page set at fixed places ([ConvPage.fixed]). */
    var at: DoubleArray? = null
}

internal class ConvParagraph(
    val runs: List<ConvRun>,
    val align: ConvAlign = ConvAlign.LEFT,
    /** From the column's left edge, the lines after the first. */
    val leftIndent: Double = 0.0,
    val rightIndent: Double = 0.0,
    /** The first line's start relative to [leftIndent] (negative: it hangs to the left). */
    val firstLine: Double = 0.0,
    val spaceBefore: Double = 0.0,
    /** Baseline to baseline, set exactly (each line's box; the baseline at 80 % of it); null: single spacing. */
    val lineHeight: Double? = null,
    /** A picture standing alone in the paragraph, in place of text. */
    val image: ConvImage? = null,
    /** Left tab stops, from the column's left edge, for the tabs in [runs]. */
    val tabs: List<Double> = emptyList(),
    /** A color filling the paragraph's box (a bar behind a heading, a band behind a formula). */
    val shading: Int? = null,
    /** Right tab stops (the text after the tab ends there), from the column's left edge. */
    val rightTabs: List<Double> = emptyList(),
    /**
     * Read right to left (Arabic, Hebrew): [align], the indents and the tab stops then go by its
     * start and end, the right and the left, as a word processor takes them in such a paragraph.
     */
    val rtl: Boolean = false,
    /** What fills the space up to a right tab stop (a table of contents' dots); null: nothing. */
    val leader: Char? = null
) : ConvBlock() {
    val text: String get() = runs.joinToString("") { it.text }

    /** Its last line fills the measure: on a page's last line, it may go on at the top of the next page. */
    var runsOn: Boolean = false

    /** Runs that began a page in the PDF (the paragraph ran over a page break before them). */
    var pageBreaks: List<Int> = emptyList()

    /** The size most of the text is set in: what the line pitch is held to (one outsize initial letter doesn't count). */
    val textSize: Double get() = runs.filter { it.text.isNotBlank() }.groupBy { it.size }.maxByOrNull { (_, rs) -> rs.sumOf { it.text.length } }?.key
        ?: runs.maxOfOrNull { it.size } ?: 10.0

    fun withSpaceBefore(v: Double) = ConvParagraph(runs, align, leftIndent, rightIndent, firstLine, v, lineHeight, image, tabs, shading, rightTabs, rtl, leader).also { it.runsOn = runsOn; it.pageBreaks = pageBreaks }
}

internal class ConvRun(
    val text: String,
    val font: String,
    val size: Double,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val color: Int = 0xFF000000.toInt(),
    /** 1 superscript, -1 subscript. */
    val script: Int = 0,
    /** A field standing for [text] ("PAGE": the page number). */
    val field: String? = null,
    /** Points added after each character (letter spacing), and the width in percent of the characters' own. */
    val spacing: Double = 0.0,
    val scale: Int = 100,
    /** What the font is like, for a reader without it to pick a like one. */
    val mono: Boolean = false,
    val serif: Boolean = false,
    /** Right-to-left text (in reading order). */
    val rtl: Boolean = false,
    /** The font for complex scripts (Arabic, Hebrew, Thai, Indic), when it isn't [font]. */
    val csFont: String? = null,
    /** A picture set in the line like a character ([text] is one object character then). */
    val image: ConvImage? = null
)

internal class ConvBorder(val width: Double, val color: Int)

internal class ConvCell(
    val row: Int, val col: Int, val rowSpan: Int, val colSpan: Int,
    val blocks: List<ConvBlock>,
    val fill: Int? = null,
    val top: ConvBorder? = null, val bottom: ConvBorder? = null, val left: ConvBorder? = null, val right: ConvBorder? = null,
    /** 0 top, 1 middle, 2 bottom. */
    val vAlign: Int = 0
)

internal class ConvTable(
    /** From the column's left edge. */
    val x: Double,
    val colWidths: List<Double>,
    val rowHeights: List<Double>,
    val cells: List<ConvCell>,
    val spaceBefore: Double = 0.0
) : ConvBlock() {
    /** The rest of a table the page before broke (its first [repeatedRows] rows the header again): it may join that one. */
    var continued: Boolean = false
    var repeatedRows: Int = 0
}

/** A picture: PNG, JPEG or Windows metafile (EMF, placeable WMF) data, its size on the page, and where it sits. */
internal class ConvImage(
    val data: ByteArray, val png: Boolean, val pixelWidth: Int, val pixelHeight: Int,
    val width: Double, val height: Double,
    /** From the page's top left (floating) or the column's left edge (in the flow). */
    val x: Double, val y: Double,
    /** Floats where it was, taking no room in the flow: text set as a picture, a logo on every page. */
    val floats: Boolean = false
) {
    /** The file extension its data is stored under. */
    val ext: String by lazy {
        when {
            Metafile.isEmf(data) -> "emf"
            Metafile.isPlaceableWmf(data) -> "wmf"
            png -> "png"
            else -> "jpg"
        }
    }

    /** What the picture is (its kind and a digest of its bytes): one placed many times is stored once. */
    val key: String by lazy {
        val d = Digest.of("SHA-256").digest(data)
        (if (png) "p" else "j") + d.joinToString("") { hex2(it.toInt() and 0xFF).lowercase() }
    }
}
