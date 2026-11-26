package io.github.baeseungwon1010.officecanvas.convert

/**
 * A paragraph that runs over a page break comes out of a PDF as two, one at the foot of a
 * page and one at the top of the next. Each PDF page is converted on its own, so they are
 * joined here, as the pages are written, and the next page goes on from there with no page
 * break of its own; the page still breaks where it did, inside the paragraph.
 *
 * It runs on when its last line fills its measure, reaches as far down as the document's
 * pages go ([floor]) and doesn't end a sentence, and the next part is set the same way, at the
 * top of its page, and doesn't start indented.
 *
 * (Tables aren't joined: a page break can't be kept inside one, and the rows then fall on
 * other pages than the PDF's. Two tables of the same columns on facing pages are often two
 * tables, too.)
 */
internal object PageRuns {

    /** [prev] and [next] with what runs from one onto the other joined, or null when nothing does. */
    fun join(prev: ConvPage, next: ConvPage, floor: Double? = null): Pair<ConvPage, ConvPage>? {
        if (prev.fixed || next.fixed) return null
        val a = prev.blocks.lastOrNull() as? ConvParagraph ?: return null
        val b = next.blocks.firstOrNull() as? ConvParagraph ?: return null
        // (Where it ends isn't known, it isn't joined: a one-line paragraph always fills its measure.)
        val room = a.at?.let { at -> floor?.let { it - at[3] } } ?: return null
        if (room > b.textSize * 2) return null
        // Nor where the next page's text starts below its top margin: after a page break inside a
        // paragraph the text goes on at the very top, and that page's lines would all move up.
        if (b.spaceBefore > b.textSize * 0.6) return null
        val joined = joinParagraphs(a, b)?.also { it.at = b.at } ?: return null
        return prev.with(prev.blocks.dropLast(1) + joined, prev.continues) to next.with(next.blocks.drop(1), true)
    }

    private fun joinParagraphs(a: ConvParagraph, b: ConvParagraph): ConvParagraph? {
        if (!a.runsOn || a.image != null || b.image != null || a.rtl || b.rtl) return null
        val end = a.text.trimEnd().lastOrNull() ?: return null
        val start = b.text.trimStart().firstOrNull() ?: return null
        if (end in SENTENCE_END) return null
        if (Math.abs(b.firstLine) > 1.5 || Math.abs(a.textSize - b.textSize) > 0.6) return null
        // Full lines look the same left aligned, justified or centered, so a paragraph that is only
        // full lines (one at the foot of a page, say) was guessed centered: the next part tells.
        val guessed = a.align == ConvAlign.CENTER
        if (!guessed && (a.align != b.align && !(a.align == ConvAlign.JUSTIFY && b.align == ConvAlign.LEFT) || Math.abs(a.leftIndent - b.leftIndent) > 1.5)) return null
        if (a.runs.lastOrNull()?.font != b.runs.firstOrNull()?.font) return null
        // Lines join with a space, except between Chinese characters and kana; a hyphen at the end joins the word.
        val runs = ArrayList(a.runs)
        val last = runs.last()
        when {
            end == '-' && last.text.trimEnd().length > 1 && start.isLowerCase() -> runs[runs.size - 1] = last.copyText(last.text.trimEnd().dropLast(1))
            !(isIdeographic(end) && isIdeographic(start)) && !last.text.endsWith(" ") -> runs[runs.size - 1] = last.copyText(last.text + " ")
        }
        val align = if (guessed) b.align else a.align
        val left = if (guessed) b.leftIndent else a.leftIndent
        return ConvParagraph(runs + b.runs, align, left, if (guessed) b.rightIndent else a.rightIndent, if (guessed) 0.0 else a.firstLine,
            a.spaceBefore, a.lineHeight ?: b.lineHeight, null, a.tabs.ifEmpty { b.tabs }, a.shading, a.rightTabs, a.rtl)
            .also { it.runsOn = b.runsOn; it.pageBreaks = a.pageBreaks + a.runs.size + b.pageBreaks.map { i -> i + a.runs.size } }
    }

    private val SENTENCE_END = ".!?。！？:：;；)）」』\"”'’"

    private fun isIdeographic(c: Char): Boolean = Character.UnicodeScript.of(c.code).let {
        it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA
    } || c in "、。，．・ー"

    private fun ConvRun.copyText(t: String) = ConvRun(t, font, size, bold, italic, underline, color, script, field, spacing, scale, mono, serif, rtl, csFont)

    private fun ConvPage.with(blocks: List<ConvBlock>, continues: Boolean) = ConvPage(
        width, height, marginLeft, marginRight, marginTop, marginBottom, blocks, floating,
        header, headerTop, footer, footerBottom, fixed, continues
    )
}
