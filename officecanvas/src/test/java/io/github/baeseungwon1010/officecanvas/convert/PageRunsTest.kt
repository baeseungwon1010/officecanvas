package io.github.baeseungwon1010.officecanvas.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRunsTest {

    private fun table(rows: List<List<String>>, widths: List<Double> = listOf(100.0, 200.0)) = ConvTable(
        0.0, widths, rows.map { 14.0 },
        rows.flatMapIndexed { r, row -> row.mapIndexed { c, t -> ConvCell(r, c, 1, 1, listOf(ConvParagraph(listOf(ConvRun(t, "Arial", 10.0))))) } }
    )

    private fun page(vararg blocks: ConvBlock, fixed: Boolean = false) = ConvPage(612.0, 792.0, 72.0, 72.0, 72.0, 72.0, blocks.toList(), fixed = fixed)

    private fun at(p: ConvParagraph, top: Double, bottom: Double) = p.also { it.at = doubleArrayOf(72.0, top, 540.0, bottom) }

    /** [p] set at the foot of its page, where the content of the document's pages goes down to (720). */
    private fun foot(p: ConvParagraph) = at(p, 704.0, 716.0)

    private fun join(prev: ConvPage, next: ConvPage) = PageRuns.join(prev, next, 720.0)

    @Test
    fun `tables, and pages set at fixed places, don't join`() {
        // A page break can't be kept inside a table: its rows would fall on other pages than the PDF's.
        val a = page(table(listOf(listOf("Name", "Value"), listOf("a", "1"))))
        assertNull(join(a, page(table(listOf(listOf("Name", "Value"), listOf("b", "2"))))))
        assertNull(join(page(foot(para("Full line and", runsOn = true)), fixed = true), page(para("goes on."))))
    }

    @Test
    fun `a paragraph that ends with room for a line below it, or where isn't known, doesn't join`() {
        val next = { page(at(para("goes on."), 72.0, 84.0)) }
        assertNull(join(page(at(para("Full line and", runsOn = true), 600.0, 612.0)), next()))
        // A one-line paragraph (a heading) always fills its measure: only where it ends tells.
        assertNull(join(page(para("Full line and", runsOn = true)), next()))
        assertNull(PageRuns.join(page(foot(para("Full line and", runsOn = true))), next()))
        val (p1, _) = join(page(foot(para("Full line and", runsOn = true))), next())!!
        // The joined paragraph is where its last part is, for a join onto the page after.
        assertEquals(84.0, p1.blocks.last().at!![3], 0.0)
    }

    private fun para(text: String, align: ConvAlign = ConvAlign.JUSTIFY, left: Double = 0.0, first: Double = 0.0, runsOn: Boolean = false) =
        ConvParagraph(listOf(ConvRun(text, "Arial", 10.0)), align, left, firstLine = first).also { it.runsOn = runsOn }

    @Test
    fun `a paragraph run onto the next page joins it`() {
        val (p1, p2) = join(page(foot(para("The first part of a sentence that fills its line and", runsOn = true))),
            page(para("goes on at the top of the next page."), para("Another paragraph.")))!!
        assertEquals("The first part of a sentence that fills its line and goes on at the top of the next page.", (p1.blocks.single() as ConvParagraph).text)
        assertEquals(listOf("Another paragraph."), p2.blocks.map { (it as ConvParagraph).text })
        assertTrue(p2.continues)
        // The page still breaks where it did, before the second part's text.
        assertEquals(listOf(1), (p1.blocks.single() as ConvParagraph).pageBreaks)
        // Chinese and Japanese lines join with no space; a full line guessed centered takes the next part's alignment.
        val (c1, _) = join(page(foot(para("中文的一行文字", ConvAlign.CENTER, runsOn = true))), page(para("接着写下去。", ConvAlign.LEFT, left = 36.0)))!!
        val joined = c1.blocks.single() as ConvParagraph
        assertEquals("中文的一行文字接着写下去。", joined.text)
        assertEquals(ConvAlign.LEFT to 36.0, joined.align to joined.leftIndent)
    }

    @Test
    fun `a paragraph that ends a sentence, or isn't full, or a next one indented, doesn't join`() {
        assertNull(join(page(foot(para("A sentence that ends at the end of the line.", runsOn = true))), page(para("New paragraph"))))
        assertNull(join(page(foot(para("A short last line"))), page(para("New paragraph"))))
        assertNull(join(page(foot(para("Full line and", runsOn = true))), page(para("an indented first line", first = 18.0))))
        // Nor one going on below the next page's top margin: the text after the break would start at the top.
        assertNull(join(page(foot(para("Full line and", runsOn = true))), page(para("goes on lower.").withSpaceBefore(36.0))))
    }
}
