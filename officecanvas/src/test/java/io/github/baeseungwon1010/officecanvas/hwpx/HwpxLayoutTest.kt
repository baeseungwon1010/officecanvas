package io.github.baeseungwon1010.officecanvas.hwpx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A .hwpx some other writer saved without its lines (no <hp:linesegarray>; Hangul always
 * saves them) is laid out here: lines broken to the body's width at the paragraph's indents
 * and spacing, pages broken where the body is full or a paragraph asks, objects text goes
 * above and below set in the flow.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HwpxLayoutTest {

    private val head = """<hh:head xmlns:hh="http://www.hancom.co.kr/hwpml/2011/head" xmlns:hc="http://www.hancom.co.kr/hwpml/2011/core" xmlns:hp="http://www.hancom.co.kr/hwpml/2011/paragraph"><hh:refList>""" +
        """<hh:charProperties><hh:charPr id="0" height="1000" textColor="#000000"/></hh:charProperties>""" +
        """<hh:paraProperties><hh:paraPr id="0"><hh:align horizontal="LEFT"/></hh:paraPr>""" +
        // 20 pt in from the left (doubled in the <hp:default> older readers take), 200 % spacing.
        """<hh:paraPr id="1"><hh:align horizontal="JUSTIFY"/><hp:switch><hp:case hp:required-namespace="http://www.hancom.co.kr/hwpml/2016/HwpUnitChar"><hh:margin><hc:intent value="0"/><hc:left value="2000"/><hc:right value="0"/><hc:prev value="0"/><hc:next value="0"/></hh:margin><hh:lineSpacing type="PERCENT" value="200"/></hp:case>""" +
        """<hp:default><hh:margin><hc:intent value="0"/><hc:left value="4000"/><hc:right value="0"/><hc:prev value="0"/><hc:next value="0"/></hh:margin><hh:lineSpacing type="PERCENT" value="200"/></hp:default></hp:switch></hh:paraPr>""" +
        """</hh:paraProperties></hh:refList></hh:head>"""

    private fun doc(body: String): HwpxDoc {
        val f = File.createTempFile("laid", ".hwpx").apply { deleteOnExit() }
        java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            put("mimetype", "application/hwp+zip")
            put("Contents/content.hpf", """<opf:package xmlns:opf="http://www.idpf.org/2007/opf/"><opf:manifest><opf:item id="header" href="Contents/header.xml"/><opf:item id="s" href="Contents/section0.xml"/></opf:manifest><opf:spine><opf:itemref idref="s"/></opf:spine></opf:package>""")
            put("Contents/header.xml", head)
            put("Contents/section0.xml", """<hs:sec xmlns:hs="http://www.hancom.co.kr/hwpml/2011/section" xmlns:hp="http://www.hancom.co.kr/hwpml/2011/paragraph">""" +
                """<hp:p paraPrIDRef="0"><hp:run charPrIDRef="0"><hp:secPr><hp:pagePr width="59528" height="84186"><hp:margin left="8504" right="8504" top="5668" bottom="4252" header="4252" footer="4252" gutter="0"/></hp:pagePr></hp:secPr></hp:run></hp:p>""" +
                body + "</hs:sec>")
        }
        return HwpxParser.parse(f)
    }

    private fun p(text: String, para: Int = 0, pageBreak: Boolean = false) =
        """<hp:p paraPrIDRef="$para" pageBreak="${if (pageBreak) 1 else 0}"><hp:run charPrIDRef="0"><hp:t>$text</hp:t></hp:run></hp:p>"""

    private fun runs(page: HwpxPage) = page.elements.filterIsInstance<HwpxElement.TextRun>()

    @Test
    fun `a long paragraph is broken into lines that fit, at its indent and spacing`() {
        val text = "가나다라마바사 아자차카 타파하 ".repeat(40)
        val page = doc(p(text, para = 1)).pages.single()
        val lines = runs(page)
        assertTrue("${lines.size} lines", lines.size >= 5)
        val bodyWidth = 59528L - 2 * 8504
        for (l in lines) {
            assertEquals(2000L, l.xHu)
            assertTrue("a line ${l.xHu}+${l.widthHu} wide", l.xHu + l.widthHu <= bodyWidth)
            assertTrue(spanWidthHu(Span(l.text.trimEnd(), CharStyle())) <= l.widthHu + 1)
        }
        // 200 %: a line every two text heights.
        assertEquals(2000L, lines[1].yHu - lines[0].yHu)
        assertEquals(text.filterNot { it == ' ' }, lines.joinToString("") { it.text }.filterNot { it == ' ' })
    }

    @Test
    fun `pages break where the body is full and where a paragraph asks`() {
        val doc = doc((1..90).joinToString("") { p("paragraph $it") } + p("after the break", pageBreak = true))
        val pages = doc.pages.map { pg -> runs(pg).map { it.text } }
        assertTrue("${pages.size} pages", pages.size >= 3)
        assertEquals((1..90).map { "paragraph $it" } + "after the break", pages.flatten())
        assertEquals(listOf("after the break"), pages.last())
        val bodyHeight = 84186L - 5668 - 4252 - 4252 - 4252
        for (pg in doc.pages) for (r in runs(pg)) assertTrue(r.yHu + r.heightHu <= bodyHeight)
    }

    @Test
    fun `a table placed from its paragraph takes its room in the flow, its cells laid out too`() {
        val cell = """<hp:tc><hp:subList><hp:p paraPrIDRef="0"><hp:run charPrIDRef="0"><hp:t>in the cell</hp:t></hp:run></hp:p></hp:subList><hp:cellAddr colAddr="0" rowAddr="0"/><hp:cellSpan colSpan="1" rowSpan="1"/><hp:cellSz width="20000" height="5000"/></hp:tc>"""
        val table = """<hp:p paraPrIDRef="0"><hp:run charPrIDRef="0"><hp:tbl rowCnt="1" colCnt="1" textWrap="TOP_AND_BOTTOM"><hp:sz width="20000" height="5000"/><hp:pos treatAsChar="0" flowWithText="1" vertRelTo="PARA" horzRelTo="COLUMN" vertOffset="0" horzOffset="0"/><hp:tr>$cell</hp:tr></hp:tbl></hp:run></hp:p>"""
        val page = doc(p("before") + table + p("after")).pages.single()
        val t = page.elements.filterIsInstance<HwpxElement.Table>().single()
        assertEquals("in the cell", t.cells[0][0]!!.runs.single().text)
        val before = runs(page).single { it.text == "before" }
        val after = runs(page).single { it.text == "after" }
        assertTrue("table at ${t.yHu}, before at ${before.yHu}", t.yHu >= before.yHu + before.heightHu)
        // The table's paragraph has no text: its empty line sits under the table, and the
        // next paragraph starts at the table's bottom, as Hangul saves it.
        assertEquals(t.yHu + t.heightHu, after.yHu)
    }
}
