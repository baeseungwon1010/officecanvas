package io.github.baeseungwon1010.officecanvas.hwpx

import io.github.baeseungwon1010.officecanvas.base.PerThread
import io.github.baeseungwon1010.officecanvas.ppt.bulletGlyph
import io.github.baeseungwon1010.officecanvas.util.Limits
import io.github.baeseungwon1010.officecanvas.util.SafeXml
import io.github.baeseungwon1010.officecanvas.xml.Document
import io.github.baeseungwon1010.officecanvas.xml.Element as DomElement
import io.github.baeseungwon1010.officecanvas.xml.Node
import io.github.baeseungwon1010.officecanvas.base.ZipArchive

/**
 * Reads a .hwpx into an [HwpxDoc] already split into pages.
 *
 * See [HwpxDoc]'s doc comment for why this can lean on Hangul's own saved layout
 * (<hp:lineseg>) instead of computing line breaks and page breaks itself. Paragraphs
 * saved without it are laid out here ([layParagraph]): a section with any such
 * paragraph at its top level is laid out whole, paged where the body is full.
 */
internal object HwpxParser {

    /** Set true while debugging; a per-section parse failure is otherwise swallowed
     *  on purpose so one bad section doesn't fail the whole document. */
    var DEBUG_LOG_ERRORS = false

    private const val HP = "http://www.hancom.co.kr/hwpml/2011/paragraph"
    private const val HH = "http://www.hancom.co.kr/hwpml/2011/head"
    private const val HC = "http://www.hancom.co.kr/hwpml/2011/core"
    private const val OPF = "http://www.idpf.org/2007/opf/"

    class ParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private class Header(
        val charStyles: Map<String, CharStyle>,
        val paraAligns: Map<String, ParaAlign> = emptyMap(),
        val borderFills: Map<String, BorderFill> = emptyMap(),
        val headings: Map<String, ParaHeading> = emptyMap(),
        val numberings: List<NumberingDef> = emptyList(),
        val bullets: List<BulletDef> = emptyList(),
        /** For paragraphs saved without their lines: how each paragraph shape sets them. */
        val paraShapes: Map<String, TextFlow.ParaShape> = emptyMap(),
        val tabStops: Map<String, List<TextFlow.TabStop>> = emptyMap()
    ) {
        fun styleOf(charPrIdRef: String?): CharStyle = charStyles[charPrIdRef] ?: CharStyle()
    }

    /** One page's worth of geometry, read from the first paragraph's <hp:secPr>
     *  (later sections reuse the last one seen if they omit their own). */
    /** [bottomHu]: bottom margin plus footer area, below the body. */
    private data class PageGeometry(
        val widthHu: Long, val heightHu: Long, val bodyXHu: Long = 0, val bodyYHu: Long = 0, val bottomHu: Long = 0,
        val rightHu: Long = 0, val bottomMarginHu: Long = 0, val headerHu: Long = 0, val footerHu: Long = 0
    )

    /** The document in [zip]; on Android `HwpxParser.parse(file)` opens the file. */
    fun parse(zip: ZipArchive): HwpxDoc = run {
        state.set(State())
        val contentDoc = zip.xml("Contents/content.hpf")
            ?: throw ParseException("not a .hwpx: Contents/content.hpf is missing")
        val manifest = contentDoc.first(OPF, "manifest")?.all(OPF, "item")
            ?.associate { it.getAttribute("id") to it.getAttribute("href") } ?: emptyMap()
        val spineIds = contentDoc.first(OPF, "spine")?.all(OPF, "itemref")
            ?.filter { it.getAttribute("linear") != "no" }
            ?.map { it.getAttribute("idref") } ?: emptyList()

        val headerPath = manifest["header"] ?: manifest.entries.firstOrNull { it.key.contains("header") }?.value
        val header = headerPath?.let { zip.xml(it) }?.let { parseHeader(it) } ?: Header(emptyMap())
        // Paragraph numbers count on from one section to the next.
        st.heads = ParaHead(header.numberings, header.bullets)

        val sectionPaths = spineIds.mapNotNull { manifest[it] }.ifEmpty {
            // Fall back to filename order if the spine is unreadable — same
            // fallback shape as pptx falling back to zip order, kept as a last
            // resort rather than the primary path because it can be wrong.
            zip.entries().asSequence().map { it.name }
                .filter { it.matches(Regex("Contents/section\\d+\\.xml")) }.sorted().toList()
        }

        val pages = mutableListOf<HwpxPage>()
        var lastGeometry = PageGeometry(59528, 84186) // A4, used only if a section's secPr is unreadable
        for (path in sectionPaths) {
            if (pages.size >= Limits.MAX_PAGES) break
            try {
                val doc = zip.xml(path) ?: continue
                parseSection(doc, header, lastGeometry).forEach { (geometry, page) ->
                    lastGeometry = geometry
                    if (pages.size < Limits.MAX_PAGES) pages += page
                }
            } catch (e: Exception) {
                // One unreadable section costs its own pages, not the whole document.
                if (DEBUG_LOG_ERRORS) e.printStackTrace()
            }
        }
        state.remove()
        HwpxDoc(pages)
    }

    /** Splits one section into pages by watching the top-level flow's vertpos: a
     *  reset to a smaller value than the previous line means Hangul started a new
     *  page when it saved this file (verified against a real 3-page document —
     *  see [HwpxDoc]). */
    private fun parseSection(doc: Document, header: Header, fallbackGeometry: PageGeometry): List<Pair<PageGeometry, HwpxPage>> {
        val root = doc.documentElement
        val paragraphs = root.all(HP, "p")
        val secPr = paragraphs.firstOrNull()?.run(HP, "run")?.child(HP, "secPr")
        secPr?.getAttribute("outlineShapeIDRef")?.toIntOrNull()?.let { st.outlineNumbering = it }
        val geometry = secPr?.let {
            val pagePr = it.child(HP, "pagePr")
            var w = pagePr?.longOrNull("width"); var h = pagePr?.longOrNull("height")
            // landscape="NARROWLY" is a sideways page: the saved size is the upright
            // one, and the lines are laid out across the long side (WIDELY is upright,
            // the default, despite its name).
            if (pagePr?.getAttribute("landscape") == "NARROWLY" && w != null && h != null && w < h) { val t = w; w = h; h = t }
            // Lineseg positions are relative to the body area, which starts after the
            // left margin (plus gutter) and below the top margin plus the header area.
            val margin = pagePr?.child(HP, "margin")
            val bodyX = (margin?.longOrNull("left") ?: 0L) + (margin?.longOrNull("gutter") ?: 0L)
            val bodyY = (margin?.longOrNull("top") ?: 0L) + (margin?.longOrNull("header") ?: 0L)
            val bottom = (margin?.longOrNull("bottom") ?: 0L) + (margin?.longOrNull("footer") ?: 0L)
            if (w != null && h != null && w > 0 && h > 0) {
                PageGeometry(w, h, bodyX, bodyY, bottom, margin?.longOrNull("right") ?: 0L, margin?.longOrNull("bottom") ?: 0L,
                    margin?.longOrNull("header") ?: 0L, margin?.longOrNull("footer") ?: 0L)
            } else null
        } ?: fallbackGeometry

        st.apply {
            bodyXHu = geometry.bodyXHu; bodyYHu = geometry.bodyYHu
            bodyWidthHu = (geometry.widthHu - geometry.bodyXHu - geometry.rightHu).coerceAtLeast(1)
        }

        val pg = PageDecor.Geometry(geometry.widthHu, geometry.heightHu, geometry.bodyXHu, geometry.bodyYHu,
            geometry.rightHu, geometry.bottomMarginHu, geometry.headerHu, geometry.footerHu)

        val bodyHeight = geometry.heightHu - geometry.bodyYHu - geometry.bottomHu
        val flow = PageFlow(bodyHeight)
        val decor = DecorTimeline()
        // The section's first page: numbers starting over (0: going on), and what it hides.
        secPr?.child(HP, "startNum")?.getAttribute("page")?.toIntOrNull()?.takeIf { it > 0 }?.let { decor.restart(0, it) }
        secPr?.child(HP, "visibility")?.let { v ->
            PageHiding(v.getAttribute("hideFirstHeader") == "1", v.getAttribute("hideFirstFooter") == "1", v.getAttribute("hideFirstPageNum") == "1")
        }?.takeIf { it.header || it.footer || it.pageNumber }?.let { decor.hide(0, it) }
        // Header, footer and page number controls apply from the page their
        // paragraph starts on; hiding applies to that page only.
        // Within one paragraph the first header (footer) for the same pages counts.
        fun controls(p: DomElement, startPage: Int) {
            val seen = HashSet<Pair<String, String>>()
            for (ctrl in p.all(HP, "run").flatMap { it.all(HP, "ctrl") }.flatMap { it.children() }) {
                if (ctrl.localName in setOf("header", "footer") && !seen.add(ctrl.localName.orEmpty() to ctrl.getAttribute("applyPageType"))) continue
                decorControl(ctrl, header)?.let { decor.change(startPage, it) }
                when (ctrl.localName) {
                    "pageHiding" -> decor.hide(startPage, PageHiding(
                        ctrl.getAttribute("hideHeader") == "1", ctrl.getAttribute("hideFooter") == "1", ctrl.getAttribute("hidePageNum") == "1"))
                    "newNum" -> if (ctrl.getAttribute("numType").let { it.isBlank() || it == "PAGE" })
                        ctrl.getAttribute("num").toIntOrNull()?.let { decor.restart(startPage, it) }
                }
            }
        }
        // A section some other writer saved without its lines (Hangul always saves
        // them) is laid out here: paragraphs one below another, pages broken where
        // the body is full or a paragraph asks.
        val laidHere = paragraphs.any { !hasLines(it) }
        var y = 0L
        for (p in paragraphs) {
            if (flow.full) break
            if (laidHere) {
                if (p.getAttribute("pageBreak") == "1") { flow.breakPage(); y = 0 }
                val laid = layParagraph(p, header, 0, st.bodyWidthHu)
                val (anchorY, next) = st.text.place(flow, laid.flow, y, bodyHeight)
                val page = st.text.anchorPage
                val first = laid.flow.lines.firstOrNull()
                for (f in laid.floats) {
                    val el = place(f, 0, anchorY, !laid.flow.empty, first?.extentHu ?: 0L)
                    flow.add(el, floating = true, takesLines = el in st.takingLines)
                }
                controls(p, page)
                y = next
                continue
            }
            // pageBreak="1": the paragraph starts a page even when its first line
            // sits as high as the previous page's last paragraph did.
            val forcedBreak = p.getAttribute("pageBreak") == "1"
            val firstLineY = p.child(HP, "linesegarray")?.child(HP, "lineseg")?.longOrNull("vertpos")
            var startPage = flow.pageFor(firstLineY, forcedBreak)
            val elements = parseParagraphFlow(p, header, 0)
            val noLine = elements.all { it in st.placedFloating }
            if (noLine && firstLineY != null) {
                flow.skipLine(firstLineY, forcedBreak)
                startPage = flow.page
            }
            for ((k, el) in elements.withIndex()) {
                flow.add(el, startsPage = k == 0 && forcedBreak && !noLine, startsLine = el in st.lineStarts,
                    floating = el in st.placedFloating, takesLines = el in st.takingLines,
                    movesWithText = el in st.fromParagraph)
                if (k == 0 && !noLine) startPage = flow.page
            }
            controls(p, startPage)
        }
        // Page numbers run on through the sections.
        val st = st
        return flow.finish().map { (index, elements) ->
            val number = decor.number(index, st.pageNumber).also { st.pageNumber = it }
            geometry to HwpxPage(geometry.widthHu, geometry.heightHu,
                decor.at(index).elements(number, pg, decor.hidingAt(index)) + elements.map { it.withPageNumber(number) },
                geometry.bodyXHu, geometry.bodyYHu, geometry.widthHu - geometry.bodyXHu - geometry.rightHu, geometry.heightHu - geometry.bodyYHu - geometry.bottomHu, number)
        }
    }

    /** A header, footer or page number control as a change to the page decoration. */
    private fun decorControl(ctrl: DomElement, header: Header): ((PageDecor) -> PageDecor)? = when (ctrl.localName) {
        "header", "footer" -> ctrl.child(HP, "subList")?.let { list ->
            val area = DecorArea(
                paragraphList(list.all(HP, "p"), header, 1, st.bodyWidthHu),
                when (list.getAttribute("vertAlign")) { "CENTER" -> 1; "BOTTOM" -> 2; else -> 0 }
            )
            val pages = when (ctrl.getAttribute("applyPageType")) { "EVEN" -> 1; "ODD" -> 2; else -> 0 }
            if (ctrl.localName == "header") { d: PageDecor -> d.withHeader(area, pages) } else { d: PageDecor -> d.withFooter(area, pages) }
        }
        "pageNum" -> {
            val pos = when (ctrl.getAttribute("pos")) {
                "TOP_LEFT" -> 1; "TOP_CENTER" -> 2; "TOP_RIGHT" -> 3
                "BOTTOM_LEFT" -> 4; "BOTTOM_CENTER" -> 5; "BOTTOM_RIGHT" -> 6
                else -> null
            }
            val side = ctrl.getAttribute("sideChar").trim()
            ({ d: PageDecor -> d.copy(pageNumberPosition = pos, pageNumberSide = side) })
        }
        else -> null
    }

    /** Marks an inline table/picture's spot in a paragraph's character stream —
     *  never a real character in the saved document, just a value outside the
     *  Unicode range HWPX text uses so it can share the same offset space as the
     *  actual run text without colliding. */
    private const val INLINE_OBJECT_MARKER = '￼'

    /**
     * A paragraph's runs are concatenated into one character stream (so a lineseg's
     * textpos range can be sliced out of it). A run that itself carries a table or
     * picture contributes one marker character to that stream instead of its text —
     * a table has its own internal paragraphs and coordinate space, not a place in
     * this paragraph's own text flow, but it still needs *a* position in the stream
     * so the lineseg that covers it (often the object's entire line) tells us where
     * Hangul actually placed it, rather than leaving it at a default of (0, 0) that
     * would misdraw its position and corrupt page-break detection (a table's y
     * would then look like it went backwards on every page that has one).
     */
    /** Per-document parsing state (the parser object is shared). */
    private class State {
        /** Elements that begin a line (see PageFlow.add); identity, not equality. */
        val lineStarts = ElementSet()
        /** Objects placed by offsets rather than in a line, before and after placing. */
        val floatingOf = ElementMap<Floating>()
        val placedFloating = ElementSet()
        /** Placed floating objects that text wraps above and below. */
        val takingLines = ElementSet()
        /** Placed floating objects positioned from their paragraph. */
        val fromParagraph = ElementSet()
        var bodyXHu = 0L
        var bodyYHu = 0L
        var bodyWidthHu = 42520L
        var heads = ParaHead(emptyList(), emptyList())
        /** The number of the last page so far. */
        var pageNumber = 0
        /** The numbering outline paragraphs use (the section's outlineShapeIDRef). */
        var outlineNumbering = 0
        /** Lays out paragraphs saved without their lines. */
        val text = TextFlow()
    }

    private val state = PerThread { State() }
    private val st: State get() = state.get()

    /** <hh:paraHead numFormat> values, in the order of Hangul's number shapes. */
    private val NUMBER_FORMATS = listOf(
        "DIGIT", "CIRCLED_DIGIT", "ROMAN_CAPITAL", "ROMAN_SMALL", "LATIN_CAPITAL", "LATIN_SMALL",
        "CIRCLED_LATIN_CAPITAL", "CIRCLED_LATIN_SMALL", "HANGUL_SYLLABLE", "CIRCLED_HANGUL_SYLLABLE",
        "HANGUL_JAMO", "CIRCLED_HANGUL_JAMO", "HANGUL_PHONETIC", "IDEOGRAPH", "CIRCLED_IDEOGRAPH"
    )

    /** <hp:pos>: references (PAPER, PAGE, PARA/COLUMN) and offsets; [takesLines]:
     *  text wraps above and below it; [keepsBelowAnchor] as in HwpParser (such an
     *  object that also moves with the text). */
    private class Floating(
        val vertRel: String, val horzRel: String, val vertOffset: Long, val horzOffset: Long,
        val takesLines: Boolean, val keepsBelowAnchor: Boolean
    )

    /** Records how [obj] is placed when its <hp:pos> doesn't treat it as a character. */
    private fun <T : HwpxElement> T.positionedBy(owner: DomElement): T {
        val pos = owner.child(HP, "pos") ?: return this
        if (pos.getAttribute("treatAsChar") == "1") return this
        val takesLines = owner.getAttribute("textWrap") == "TOP_AND_BOTTOM"
        st.floatingOf[this] = Floating(
            pos.getAttribute("vertRelTo"), pos.getAttribute("horzRelTo"), pos.long("vertOffset"), pos.long("horzOffset"),
            takesLines, takesLines && pos.getAttribute("flowWithText") == "1"
        )
        return this
    }

    /** An object at its line ([x], [y], [lineHeight]; [textFirstLine]: its
     *  paragraph's first, holding text), or by its offsets when it floats. */
    private fun place(obj: HwpxElement, x: Long, y: Long, textFirstLine: Boolean, lineHeight: Long): HwpxElement {
        val s = st
        val f = s.floatingOf[obj] ?: return obj.at(x, y)
        val px = when (f.horzRel) { "PAPER" -> f.horzOffset - s.bodyXHu; "PAGE" -> f.horzOffset; else -> x + f.horzOffset }
        val py = when (f.vertRel) {
            "PAPER" -> f.vertOffset - s.bodyYHu
            "PAGE" -> f.vertOffset
            else -> paragraphRelativeY(f.vertOffset, f.takesLines, f.keepsBelowAnchor, obj.extentHu, y, textFirstLine, lineHeight)
        }
        return obj.at(px, py).also {
            s.placedFloating += it
            if (f.takesLines) s.takingLines += it
            if (f.vertRel != "PAPER" && f.vertRel != "PAGE") s.fromParagraph += it
        }
    }

    /** An object's size from <hp:sz>, which may be a percentage (in 1/100 %) of
     *  the paragraph's or page's width or height instead of HWPUNIT. */
    private fun sizeOf(owner: DomElement): Pair<Long, Long>? {
        val sz = owner.child(HP, "sz") ?: return null
        val s = st
        fun dim(value: Long, rel: String, ref: Long) = if (rel.isBlank() || rel == "ABSOLUTE") value else value * ref / 10000
        val w = dim(sz.long("width"), sz.getAttribute("widthRelTo"), s.bodyWidthHu)
        val h = dim(sz.long("height"), sz.getAttribute("heightRelTo"), s.bodyWidthHu)
        // A straight line has no height (or width).
        return if (w >= 0 && h >= 0 && w + h > 0) w to h else null
    }

    private val SHAPES = setOf("rect", "ellipse", "line", "polygon", "container", "arc", "curve")

    /** A drawing object (<hp:rect>, <hp:line>, ...): one shape, or a group of them. */
    private fun parseDrawing(el: DomElement, header: Header, depth: Int): HwpxElement? {
        val (w, h) = sizeOf(el) ?: return null
        val members = drawingMembers(el, IDENTITY, header, depth, w, h)
        if (members.isEmpty()) return null
        val single = members.singleOrNull()
        return if (single != null && single.xHu == 0L && single.yHu == 0L) single
        else HwpxElement.Drawing(0, 0, w, h, DrawingKind.RECTANGLE, lineArgb = null, content = members)
    }

    /**
     * Shapes in the object's box: each maps its original-size coordinates through
     * its rendering matrices (translation, then scale and rotation pairs) into its
     * parent's, a group's members through the group's. A top-level shape whose
     * matrices leave it at its original size is stretched to the object's size.
     */
    private fun drawingMembers(el: DomElement, parent: DoubleArray, header: Header, depth: Int, boxW: Long, boxH: Long): List<HwpxElement.Drawing> {
        if (depth > Limits.MAX_NESTING) return emptyList()
        val info = el.child(HP, "renderingInfo")
        var m = parent
        for (mx in info?.children().orEmpty()) {
            val e = DoubleArray(6) { mx.getAttribute("e${it + 1}").toDoubleOrNull() ?: if (it == 0 || it == 4) 1.0 else 0.0 }
            if (e.all { it.isFinite() && kotlin.math.abs(it) < 1e7 }) m = multiply(m, e)
        }
        if (el.localName == "container") {
            return el.children().filter { it.localName in SHAPES }.flatMap { drawingMembers(it, m, header, depth + 1, boxW, boxH) }
        }
        val org = el.child(HP, "orgSz")
        val ow = (org?.long("width") ?: boxW).toDouble().coerceAtLeast(1.0)
        val oh = (org?.long("height") ?: boxH).toDouble().coerceAtLeast(1.0)
        if (depth == 0 && m.contentEquals(IDENTITY)) m = doubleArrayOf(boxW / ow, 0.0, 0.0, 0.0, boxH / oh, 0.0)
        fun mapped(pts: List<Pair<Double, Double>>) = pts.map { (x, y) -> (m[0] * x + m[1] * y + m[2]) to (m[3] * x + m[4] * y + m[5]) }
        val corners = listOf(0.0 to 0.0, ow to 0.0, ow to oh, 0.0 to oh)
        fun pt(name: String) = el.child(HC, name)?.let { it.long("x").toDouble() to it.long("y").toDouble() }
        val (kind, points) = when (el.localName) {
            "rect" -> DrawingKind.RECTANGLE to mapped(corners)
            "ellipse", "arc" -> DrawingKind.ELLIPSE to mapped(corners)
            "line" -> DrawingKind.LINE to mapped(listOfNotNull(pt("startPt"), pt("endPt")))
            "polygon", "curve" -> DrawingKind.POLYGON to mapped(el.all(HC, "pt").map { it.long("x").toDouble() to it.long("y").toDouble() })
            else -> return emptyList()
        }
        if (points.size < 2 && kind != DrawingKind.RECTANGLE) return emptyList()
        val minX = points.minOf { it.first }; val minY = points.minOf { it.second }
        val w = (points.maxOf { it.first } - minX).toLong().coerceAtLeast(1)
        val h = (points.maxOf { it.second } - minY).toLong().coerceAtLeast(1)
        val rel = points.map { (x, y) -> (x - minX).toLong() to (y - minY).toLong() }
        val line = el.child(HP, "lineShape")
        val lineArgb = line?.takeIf { it.getAttribute("style").let { s -> s.isNotBlank() && s != "NONE" } }?.getAttribute("color")?.let(::hexColor)
        val fill = el.child(HC, "fillBrush")?.child(HC, "winBrush")?.getAttribute("faceColor")?.let(::hexColor)
        // A text box: <hp:drawText> with margins and a list of paragraphs.
        val drawText = el.child(HP, "drawText")
        val margin = drawText?.child(HP, "textMargin")
        val list = drawText?.child(HP, "subList")
        val inner = (w - (margin?.long("left") ?: 0L) - (margin?.long("right") ?: 0L)).coerceAtLeast(500)
        val content = paragraphList(list?.all(HP, "p").orEmpty(), header, depth + 1, inner)
            .map { it.at(it.xHu + (margin?.long("left") ?: 0L), it.yHu + (margin?.long("top") ?: 0L)) }
        val axisAligned = kind != DrawingKind.RECTANGLE || rel.all { (x, y) -> (x == 0L || x == w) && (y == 0L || y == h) }
        return listOf(HwpxElement.Drawing(
            minX.toLong(), minY.toLong(), w, h, if (axisAligned) kind else DrawingKind.POLYGON, rel,
            el.getAttribute("ratio").toIntOrNull() ?: 0, lineArgb, line?.long("width") ?: 0L, fill, content,
            when (list?.getAttribute("vertAlign")) { "CENTER" -> 1; "BOTTOM" -> 2; else -> 0 }
        ))
    }

    private fun hexColor(v: String): Int? = v.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { (0xFF shl 24) or it }

    /** 2x3 affine matrices [a, b, c, d, e, f]: x' = a x + b y + c, y' = d x + e y + f. */
    private val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)

    private fun multiply(m: DoubleArray, n: DoubleArray) = doubleArrayOf(
        m[0] * n[0] + m[1] * n[3], m[0] * n[1] + m[1] * n[4], m[0] * n[2] + m[1] * n[5] + m[2],
        m[3] * n[0] + m[4] * n[3], m[3] * n[1] + m[4] * n[4], m[3] * n[2] + m[4] * n[5] + m[5]
    )


    /** Whether Hangul saved [p]'s lines (<hp:linesegarray>); other writers may leave them out. */
    private fun hasLines(p: DomElement) = p.child(HP, "linesegarray")?.child(HP, "lineseg") != null

    /** A paragraph laid out here ([TextFlow]) and its floating objects, still to be placed from its first line. */
    private class LaidParagraph(val flow: TextFlow.Laid, val floats: List<HwpxElement>)

    /**
     * Lays out [p], saved without its lines, in a column [width] wide from its own
     * top: its text broken into lines measured as drawn, set at its paragraph
     * shape's indents and spacing, objects set like characters in the lines.
     */
    private fun layParagraph(p: DomElement, header: Header, depth: Int, width: Long): LaidParagraph {
        val st = st
        val id = p.getAttribute("paraPrIDRef")
        val head = st.heads.next(header.headings[id], st.outlineNumbering)
        val shape = header.paraShapes[id] ?: TextFlow.ParaShape(align = header.paraAligns[id] ?: ParaAlign.LEFT)
        val stops = header.tabStops[id].orEmpty()
        val text = st.text
        val atoms = ArrayList<TextFlow.Atom>()
        val floats = ArrayList<HwpxElement>()
        // Objects placed from the paragraph that text goes above and below take
        // their room at its top, one below another, and push its lines down.
        val blocks = ArrayList<HwpxElement>()
        var blocksEnd = shape.prev
        var base: CharStyle? = null
        for (run in p.all(HP, "run")) {
            val style = header.styleOf(run.getAttribute("charPrIDRef").ifBlank { null })
            if (base == null) base = style
            fun obj(o: HwpxElement?) {
                o ?: return
                val f = st.floatingOf[o]
                when {
                    f == null -> atoms += text.inline(o, style)
                    f.takesLines && f.vertRel != "PAPER" && f.vertRel != "PAGE" -> {
                        val x = when (f.horzRel) { "PAPER" -> f.horzOffset - st.bodyXHu; "PAGE" -> f.horzOffset; else -> f.horzOffset }
                        blocks += o.at(x, blocksEnd + f.vertOffset.coerceAtLeast(0))
                        blocksEnd += f.vertOffset.coerceAtLeast(0) + o.extentHu
                    }
                    else -> floats += o
                }
            }
            for (child in run.children()) when (child.localName) {
                "t" -> for (node in child.childNodes.let { l -> (0 until l.length).map { l.item(it) } }) {
                    if (node.nodeType == Node.TEXT_NODE || node.nodeType == Node.CDATA_SECTION_NODE) {
                        text.addText((node.nodeValue ?: "").replace('\n', ' ').replace('\r', ' '), style, shape.breakNonLatin, atoms)
                        continue
                    }
                    when (node.localName) {
                        "tab" -> atoms += text.tab(style, stops, DEFAULT_TAB_HU)
                        "nbSpace", "fwSpace" -> text.addText(" ", style, shape.breakNonLatin, atoms)
                        "hyphen" -> text.addText("-", style, shape.breakNonLatin, atoms)
                        "lineBreak" -> atoms += text.lineBreak(style)
                    }
                }
                "tbl" -> obj(parseTable(child, header, depth + 1)?.positionedBy(child))
                "pic" -> obj(parsePicture(child)?.positionedBy(child))
                in SHAPES -> obj(parseDrawing(child, header, depth + 1)?.positionedBy(child))
                "equation" -> obj(parseEquation(child)?.positionedBy(child))
                "ctrl" -> if (child.children().any { it.localName == "autoNum" && it.getAttribute("numType") == "PAGE" })
                    atoms += TextFlow.Atom(listOf(Span(PAGE_NUMBER_MARK.toString(), style)), text.measure("00", style), 0f, (style.sizePt * 100).toLong())
            }
        }
        val laid = text.lay(atoms, shape, width, base ?: CharStyle())
        // The number or bullet goes in front of the first line of text.
        var lines = if (head == null) laid.lines else {
            val k = laid.lines.indexOfFirst { it is HwpxElement.TextRun }
            if (k < 0) laid.lines else laid.lines.toMutableList().also { it[k] = (it[k] as HwpxElement.TextRun).withHead(head.first, head.second) }
        }
        val down = blocksEnd - shape.prev
        if (blocks.isNotEmpty()) lines = blocks + lines.map { it.at(it.xHu, it.yHu + down) }
        // With no text of its own, the paragraph's empty line sits under the object and
        // what follows starts at the object's bottom (as Hangul saves such paragraphs).
        if (blocks.isNotEmpty() && laid.empty) return LaidParagraph(TextFlow.Laid(blocks, blocksEnd + shape.next, blocksEnd + shape.next, false, laid.lead), floats)
        return LaidParagraph(TextFlow.Laid(lines, laid.height + down, laid.bottom + down, laid.empty && blocks.isEmpty(), laid.lead), floats)
    }

    /** [laid]'s lines from [top], and its floating objects placed from its first line. */
    private fun LaidParagraph.at(top: Long, firstInList: Boolean): List<HwpxElement> {
        val first = flow.lines.firstOrNull()
        val lineY = top + (first?.yHu ?: flow.lead)
        return flow.lines.map { it.at(it.xHu, it.yHu + top) } +
            floats.map { place(it, 0, lineY, firstInList && !flow.empty, first?.extentHu ?: 0L) }
    }

    /**
     * A list of paragraphs (a header's, footer's or text box's) in a column [width]
     * wide: those Hangul saved lines for where it put them, the rest laid out here
     * one below another.
     */
    private fun paragraphList(ps: List<DomElement>, header: Header, depth: Int, width: Long): List<HwpxElement> {
        val out = ArrayList<HwpxElement>()
        var cursor = 0L
        for ((k, p) in ps.withIndex()) {
            if (hasLines(p)) {
                val els = parseParagraphFlow(p, header, depth, firstInList = k == 0)
                out += els
                els.maxOfOrNull { it.yHu + it.extentHu }?.let { cursor = maxOf(cursor, it) }
            } else {
                val laid = layParagraph(p, header, depth, width)
                out += laid.at(cursor, k == 0)
                cursor += laid.flow.height
            }
        }
        return out
    }

    /** [firstInList]: [p] starts a header, footer or text box (its top is the list's top). */
    private fun parseParagraphFlow(p: DomElement, header: Header, depth: Int, firstInList: Boolean = false): List<HwpxElement> {
        // Its number or bullet, counted even when the paragraph turns out empty;
        // it goes in front of the paragraph's first piece of text.
        val st = st
        var head = st.heads.next(header.headings[p.getAttribute("paraPrIDRef")], st.outlineNumbering)
        fun withHead(run: HwpxElement.TextRun): HwpxElement.TextRun =
            head?.let { (mark, gap) -> head = null; run.withHead(mark, gap) } ?: run
        val text = StringBuilder()
        val inlineAt = mutableMapOf<Int, HwpxElement>() // stream offset -> object
        // Marks where each run's text starts in the concatenated stream, so a
        // lineseg slice can look up which run (and therefore which style) covers it.
        val runBoundaries = mutableListOf<Pair<Int, CharStyle>>()
        val tabWidths = HashMap<Int, Long>()
        // Where the text broke a line (a line break, kept as a space).
        val breaks = HashSet<Int>()

        for (run in p.all(HP, "run")) {
            val charPrId = run.getAttribute("charPrIDRef").ifBlank { null }
            val style = header.styleOf(charPrId)
            for (child in run.children()) {
                when (child.localName) {
                    "t" -> {
                        runBoundaries += text.length to style
                        // Text with inline markers: a tab carries the width it took.
                        for (node in child.childNodes.let { l -> (0 until l.length).map { l.item(it) } }) {
                            if (node.nodeType == Node.TEXT_NODE || node.nodeType == Node.CDATA_SECTION_NODE) {
                                text.append(node.nodeValue ?: "")
                                continue
                            }
                            when (node.localName) {
                                "tab" -> { tabWidths[text.length] = (node as DomElement).long("width"); text.append('\t') }
                                "nbSpace", "fwSpace" -> text.append(' ')
                                "hyphen" -> text.append('-')
                                "lineBreak" -> { breaks += text.length; text.append(' ') }
                            }
                        }
                    }
                    "tbl" -> parseTable(child, header, depth + 1)?.positionedBy(child)?.let { inlineAt[text.length] = it; text.append(INLINE_OBJECT_MARKER) }
                    "pic" -> parsePicture(child)?.positionedBy(child)?.let { inlineAt[text.length] = it; text.append(INLINE_OBJECT_MARKER) }
                    in SHAPES -> parseDrawing(child, header, depth + 1)?.positionedBy(child)?.let { inlineAt[text.length] = it; text.append(INLINE_OBJECT_MARKER) }
                    "equation" -> parseEquation(child)?.positionedBy(child)?.let { inlineAt[text.length] = it; text.append(INLINE_OBJECT_MARKER) }
                    // A page number field (in headers and footers, mostly).
                    "ctrl" -> if (child.children().any { it.localName == "autoNum" && it.getAttribute("numType") == "PAGE" }) {
                        runBoundaries += text.length to style
                        text.append(PAGE_NUMBER_MARK)
                    }
                }
            }
        }
        if (text.isEmpty()) return emptyList()

        // Direct child only: a table-carrying paragraph's own line is what we need
        // here, not one of the many <hp:linesegarray> that its cells' inner
        // paragraphs also have — a recursive search would find one of those first
        // and place the whole table at whatever position that unrelated cell line
        // happens to have (usually (0, 0) for a cell's first line).
        val lineSegs = p.child(HP, "linesegarray")?.all(HP, "lineseg").orEmpty()
        if (lineSegs.isEmpty()) return emptyList()

        val align = header.paraAligns[p.getAttribute("paraPrIDRef")] ?: ParaAlign.LEFT
        val out = mutableListOf<HwpxElement>()
        for ((i, seg) in lineSegs.withIndex()) {
            val start = seg.long("textpos").toInt().coerceIn(0, text.length)
            val end = if (i + 1 < lineSegs.size) lineSegs[i + 1].long("textpos").toInt().coerceIn(0, text.length) else text.length
            if (end <= start) continue
            val last = i == lineSegs.size - 1

            var runStart = start
            val lineFirst = out.size
            fun emit(el: HwpxElement) {
                val st = st
                if (el !in st.placedFloating && out.drop(lineFirst).all { it in st.placedFloating }) st.lineStarts += el
                out += el
            }
            val hasText = text.substring(start, end).any { it != INLINE_OBJECT_MARKER && !it.isWhitespace() }
            // Objects set like characters in a line of text go in the line; the
            // rest (floating, or alone on their line) are placed on their own.
            val st = st
            val inLine = if (hasText) (start until end).mapNotNull { o -> inlineAt[o]?.takeIf { it !in st.floatingOf }?.let { o to it } }.toMap() else emptyMap()
            for (offset in start until end) {
                val obj = inlineAt[offset] ?: continue
                if (offset in inLine) continue
                if (offset > runStart) {
                    textRunFrom(text, runStart, offset, runBoundaries, seg, align, last, tabWidths, inLine)?.let { emit(withHead(it)) }
                }
                val textFirstLine = firstInList && i == 0 && text.substring(start, end).any { it != INLINE_OBJECT_MARKER && it != PAGE_NUMBER_MARK && !it.isWhitespace() }
                emit(place(obj, seg.long("horzpos"), seg.long("vertpos"), textFirstLine, seg.long("vertsize")))
                runStart = offset + 1
            }
            if (runStart < end) {
                textRunFrom(text, runStart, end, runBoundaries, seg, align, last, tabWidths, inLine)
                    ?.let { if (!last && (start until end).any { it in breaks }) it.copy(lineBreak = true) else it }?.let { emit(withHead(it)) }
            }
        }
        return out
    }

    /** The line's text split where its character style changes. */
    private fun textRunFrom(
        text: StringBuilder, start: Int, end: Int,
        runBoundaries: List<Pair<Int, CharStyle>>, seg: DomElement, align: ParaAlign, lastLine: Boolean,
        tabWidths: Map<Int, Long>, inLine: Map<Int, HwpxElement>
    ): HwpxElement.TextRun? {
        if (text.substring(start, end).isBlank()) return null
        val spans = mutableListOf<Span>()
        var pos = start
        while (pos < end) {
            val idx = runBoundaries.indexOfLast { it.first <= pos }.coerceAtLeast(0)
            val style = runBoundaries.getOrNull(idx)?.second ?: CharStyle()
            val next = (runBoundaries.getOrNull(idx + 1)?.first ?: end).coerceIn(pos + 1, end)
            var from = pos
            for (k in pos..next) {
                if (k < next && text[k] != INLINE_OBJECT_MARKER) continue
                if (k > from) spans += spansOf(text.substring(from, k), from, style, tabWidths)
                if (k < next) inLine[k]?.let { spans += inlineSpan(it, style) }
                from = k + 1
            }
            pos = next
        }
        val height = seg.long("textheight")
        return HwpxElement.TextRun(
            xHu = seg.long("horzpos"), yHu = seg.long("vertpos"), widthHu = seg.long("horzsize"),
            heightHu = height, spans = spans.trimEndSpaces(),
            baselineHu = seg.longOrNull("baseline") ?: (height * 85 / 100),
            align = align, lastLine = lastLine, spaceAfter = spans.lastOrNull()?.text?.lastOrNull()?.isWhitespace() == true
        )
    }

    /** A line's trailing spaces take no room (alignment measures without them). */
    private fun List<Span>.trimEndSpaces(): List<Span> {
        val out = toMutableList()
        while (out.isNotEmpty()) {
            val t = out.last().text.trimEnd()
            if (t.isEmpty()) out.removeAt(out.size - 1) else { out[out.size - 1] = out.last().copy(text = t); break }
        }
        return out
    }

    private fun HwpxElement.shifted(dx: Long, dy: Long): HwpxElement = withPosition(xHu + dx, yHu + dy)

    /** A line can't be wider than the cell it is in; some writers save the page's
     *  width for lines in cells. */
    private fun HwpxElement.fitTo(width: Long): HwpxElement =
        if (this is HwpxElement.TextRun && width > 0 && xHu + widthHu > width) copy(widthHu = (width - xHu).coerceAtLeast(width / 4)) else this

    private fun HwpxElement.withPosition(x: Long, y: Long): HwpxElement = at(x, y)

    private fun parseTable(tbl: DomElement, header: Header, depth: Int): HwpxElement.Table? {
        if (depth > Limits.MAX_NESTING) return null
        val sz = tbl.child(HP, "sz") ?: return null
        // treatAsChar tables sit inline in the text flow, so their placement is
        // wherever the paragraph put them (an offset would double count) — only a
        // floating table (rare; not in any sample this was tested against) would
        // need <hp:pos>'s own horzOffset/vertOffset, which is left at 0 rather than
        // guessed at without a sample to check against.
        val x = 0L; val y = 0L

        // <hp:tbl> already declares its own grid size, so the cell list is sized
        // once up front rather than grown as cells are seen — growing it caused an
        // out-of-bounds write whenever a later row turned out wider than an
        // already-appended earlier one (a row with a spanned cell, for instance).
        // The declared size is trusted only as far as the cells actually present: a
        // crafted 50000 x 50000 declaration must not allocate 2.5 billion slots.
        val tcs = tbl.all(HP, "tr").flatMap { it.all(HP, "tc") }
        fun addr(attr: String) = tcs.maxOfOrNull { it.child(HP, "cellAddr")?.getAttribute(attr)?.toIntOrNull() ?: 0 } ?: -1
        val rowCnt = (tbl.getAttribute("rowCnt").toIntOrNull() ?: 0).coerceIn(0, addr("rowAddr") + 1)
        val colCnt = (tbl.getAttribute("colCnt").toIntOrNull() ?: 0).coerceIn(0, addr("colAddr") + 1)
        if (rowCnt == 0 || colCnt == 0) return null
        val rows = MutableList(rowCnt) { MutableList<TableCell?>(colCnt) { null } }
        val colWidths = HashMap<Int, Long>()
        val spans = ArrayList<GridSpan>()
        val rowSpans = ArrayList<GridSpan>()
        val rowHeights = HashMap<Int, Long>()

        // <hp:tc> sits inside <hp:tr> (one per row), not directly under <hp:tbl>.
        for (tc in tcs) {
            val addr = tc.child(HP, "cellAddr") ?: continue
            val span = tc.child(HP, "cellSpan")
            val col = addr.getAttribute("colAddr").toIntOrNull() ?: continue
            val row = addr.getAttribute("rowAddr").toIntOrNull() ?: continue
            if (row !in rows.indices || col !in rows[row].indices) continue
            val colSpan = span?.getAttribute("colSpan")?.toIntOrNull() ?: 1
            val rowSpan = span?.getAttribute("rowSpan")?.toIntOrNull() ?: 1

            // A cell's own nested table/picture is out of scope for this pass (the
            // cell coordinate space would need to nest too) — text only. Lines are
            // relative to the cell's inner area; some writers start each paragraph
            // at 0 rather than below the previous one, and those are stacked.
            val subList = tc.child(HP, "subList")
            // A cell without its own margins (hasMargin="0") takes the table's
            // <hp:inMargin>, whatever its <hp:cellMargin> says (often stale, or
            // 0xFFFFFFFF for "not set").
            val own = tc.child(HP, "cellMargin")?.takeIf { tc.getAttribute("hasMargin") == "1" }
            val margin = (own ?: tbl.child(HP, "inMargin") ?: tc.child(HP, "cellMargin"))
                ?.takeIf { m -> listOf("left", "right", "top", "bottom").all { m.long(it) in 0..Int.MAX_VALUE } }
            var cursor = 0L
            val cellWidth = tc.child(HP, "cellSz")?.long("width")?.minus((margin?.long("left") ?: 0L) + (margin?.long("right") ?: 0L))?.coerceAtLeast(500) ?: st.bodyWidthHu
            val cellRuns = subList?.all(HP, "p").orEmpty().flatMap { cellP ->
                // A paragraph saved without its lines is laid out here, below the one before.
                if (!hasLines(cellP)) {
                    val laid = layParagraph(cellP, header, depth, cellWidth)
                    return@flatMap laid.at(cursor, false).also { cursor += laid.flow.height }
                }
                val segs = cellP.child(HP, "linesegarray")?.all(HP, "lineseg").orEmpty()
                val firstY = segs.firstOrNull()?.long("vertpos")
                val shift = if (firstY != null && firstY < cursor) cursor - firstY else 0L
                segs.lastOrNull()?.let { cursor = it.long("vertpos") + it.long("vertsize").takeIf { v -> v > 0 }.let { v -> v ?: it.long("textheight") } + it.long("spacing") + shift }
                parseParagraphFlow(cellP, header, depth).map { it.shifted(0, shift) }
            }.let { clearOfTables(it) { el -> el in st.placedFloating } }
                .map { it.shifted(margin?.long("left") ?: 0L, margin?.long("top") ?: 0L) }
                .map { it.fitTo(tc.child(HP, "cellSz")?.long("width")?.minus((margin?.long("left") ?: 0L) + (margin?.long("right") ?: 0L)) ?: 0L) }
            // <hp:cellSz> is a declared minimum that real content routinely outgrows
            // without it being kept in sync — one real sample had a 6-line answer
            // measured at 282 HWPUNIT tall, under half a line. A row takes the larger
            // of what its cells declare and what their content reaches (a spanned
            // cell's content is left to the rows it spans). Column lines come from
            // the declared widths (see gridSizes); the content's width is only the
            // fallback when those don't add up to a grid.
            if (rowSpan == 1) {
                // Pictures and nested tables count too, not just lines of text.
                val contentBottom = cellRuns.maxOfOrNull { it.yHu + it.extentHu } ?: 0L
                rowHeights[row] = maxOf(rowHeights[row] ?: 0L, contentBottom)
            }
            spans += GridSpan(col, colSpan, tc.child(HP, "cellSz")?.long("width") ?: 0L)
            rowSpans += GridSpan(row, rowSpan, tc.child(HP, "cellSz")?.long("height") ?: 0L)
            if (colSpan == 1) {
                val contentRight = cellRuns.maxOfOrNull { el ->
                    el.xHu + when (el) {
                        is HwpxElement.TextRun -> el.widthHu
                        is HwpxElement.Table -> el.widthHu
                        is HwpxElement.ImageEl -> el.widthHu
                        is HwpxElement.Drawing -> el.widthHu
                        is HwpxElement.Equation -> el.widthHu
                    }
                } ?: 0L
                colWidths[col] = maxOf(colWidths[col] ?: 0L, contentRight)
            }
            rows[row][col] = TableCell(
                colSpan, rowSpan, cellRuns,
                borderFill = header.borderFills[tc.getAttribute("borderFillIDRef")],
                vAlign = when (subList?.getAttribute("vertAlign")) { "CENTER" -> 1; "BOTTOM" -> 2; else -> 0 }
            )
        }
        if (rows.isEmpty()) return null
        val maxCol = colCnt
        val declaredRows = gridSizes(rowSpans.sortedBy { it.start }, rows.size, sz.long("height"))

        // A row is as tall as its cells declare (an empty row has no content to
        // measure) or its content, whichever is more; the table grows with its rows.
        val rowsHu = (0 until rows.size).map { r ->
            maxOf(declaredRows?.get(r) ?: 0L, rowHeights[r] ?: 0L).takeIf { it > 0 } ?: (sz.long("height") / maxOf(rows.size, 1))
        }
        return HwpxElement.Table(
            xHu = x, yHu = y,
            widthHu = sz.long("width"), heightHu = maxOf(sz.long("height"), rowsHu.sum()),
            columnWidthsHu = gridSizes(spans, maxCol, sz.long("width")) ?: (0 until maxCol).map { colWidths[it] ?: (sz.long("width") / maxOf(maxCol, 1)) },
            rowHeightsHu = rowsHu,
            cells = rows
        )
    }

    /** <hp:equation>: the script in <hp:script>, its base size, color and baseline. */
    private fun parseEquation(eq: DomElement): HwpxElement.Equation? {
        val (w, h) = sizeOf(eq)?.takeIf { it.first > 0 && it.second > 0 } ?: return null
        val script = eq.child(HP, "script")?.textContent?.takeIf { it.isNotBlank() } ?: return null
        return HwpxElement.Equation(
            0, 0, w, h, script,
            eq.getAttribute("baseUnit").toLongOrNull()?.coerceIn(100, 100_000) ?: 1000,
            hexColor(eq.getAttribute("textColor")) ?: 0xFF000000.toInt(),
            eq.getAttribute("baseLine").toIntOrNull()?.coerceIn(0, 100) ?: 85
        )
    }

    private fun parsePicture(pic: DomElement): HwpxElement.ImageEl? {
        val (picW, picH) = sizeOf(pic)?.takeIf { it.first > 0 && it.second > 0 } ?: return null
        val img = pic.child(HC, "img") ?: return null
        val entry = img.getAttribute("binaryItemIDRef").ifBlank { null } ?: return null
        // The actual zip path for a binary item follows a fixed convention
        // (BinData/<id>.<ext>) but the extension isn't in this reference — resolved
        // by the caller matching a real zip entry, since guessing the extension
        // here would silently draw nothing for anything but the common ones.
        // <hp:imgClip> is the visible part of the picture within its full size,
        // <hp:imgDim> (or, without it, <hp:imgRect>'s corners).
        val rect = pic.child(HP, "imgRect")
        val clip = pic.child(HP, "imgClip")
        val dim = pic.child(HP, "imgDim")?.takeIf { it.long("dimwidth") > 0 && it.long("dimheight") > 0 }
        val crop = if (clip != null && (dim != null || rect != null)) {
            val w = dim?.long("dimwidth")?.toDouble() ?: rect?.child(HC, "pt2")?.long("x")?.toDouble() ?: 0.0
            val h = dim?.long("dimheight")?.toDouble() ?: rect?.child(HC, "pt2")?.long("y")?.toDouble() ?: 0.0
            ImageCrop.of(clip.long("left").toDouble(), clip.long("top").toDouble(), clip.long("right").toDouble(), clip.long("bottom").toDouble(), w, h)
        } else null
        return HwpxElement.ImageEl(0, 0, picW, picH, entry, crop = crop)
    }

    private fun parseHeader(doc: Document): Header {
        val refList = doc.first(HH, "refList")
        // Fonts are listed per script; a character property names one per script.
        val faces = refList?.first(HH, "fontfaces")?.all(HH, "fontface").orEmpty().associate { ff ->
            ff.getAttribute("lang") to ff.all(HH, "font").associate { it.getAttribute("id") to it.getAttribute("face") }
        }
        val styles = mutableMapOf<String, CharStyle>()
        for (charPr in refList?.first(HH, "charProperties")?.all(HH, "charPr").orEmpty()) {
            val id = charPr.getAttribute("id")
            if (id.isBlank()) continue
            val heightHundredthsPt = charPr.getAttribute("height").toLongOrNull() ?: 1000L
            val colorHex = charPr.getAttribute("textColor").removePrefix("#").takeIf { it.length == 6 }
            val fontRef = charPr.child(HH, "fontRef")
            styles[id] = CharStyle(
                sizePt = heightHundredthsPt / 100f,
                colorArgb = colorHex?.toIntOrNull(16)?.let { (0xFF shl 24) or it } ?: 0xFF000000.toInt(),
                bold = charPr.child(HH, "bold") != null,
                italic = charPr.child(HH, "italic") != null,
                underline = charPr.child(HH, "underline")?.getAttribute("type")?.let { it != "NONE" } ?: false,
                hangulFace = fontRef?.getAttribute("hangul")?.let { faces["HANGUL"]?.get(it) },
                latinFace = fontRef?.getAttribute("latin")?.let { faces["LATIN"]?.get(it) },
                widthPercent = charPr.child(HH, "ratio")?.getAttribute("hangul")?.toIntOrNull() ?: 100,
                spacingPercent = charPr.child(HH, "spacing")?.getAttribute("hangul")?.toIntOrNull() ?: 0,
                script = when {
                    charPr.child(HH, "supscript") != null -> 1
                    charPr.child(HH, "subscript") != null -> -1
                    else -> 0
                }
            )
        }
        val aligns = refList?.first(HH, "paraProperties")?.all(HH, "paraPr").orEmpty().associate { pp ->
            pp.getAttribute("id") to when (pp.first(HH, "align")?.getAttribute("horizontal")) {
                "CENTER" -> ParaAlign.CENTER
                "RIGHT" -> ParaAlign.RIGHT
                "JUSTIFY" -> ParaAlign.JUSTIFY
                "DISTRIBUTE", "DISTRIBUTE_SPACE" -> ParaAlign.DISTRIBUTE
                else -> ParaAlign.LEFT
            }
        }
        val borderFills = refList?.first(HH, "borderFills")?.all(HH, "borderFill").orEmpty().associate { bf ->
            fun side(name: String): Border? {
                val b = bf.child(HH, name) ?: return null
                if (b.getAttribute("type").let { it.isBlank() || it == "NONE" }) return null
                val mm = b.getAttribute("width").substringBefore(' ').toFloatOrNull() ?: 0.12f
                val color = b.getAttribute("color").removePrefix("#").toIntOrNull(16) ?: 0
                return Border((0xFF shl 24) or color, (mm * HWPUNIT_PER_INCH / 25.4).toLong())
            }
            val face = bf.first(HC, "winBrush")?.getAttribute("faceColor")?.removePrefix("#")
                ?.takeIf { it.length == 6 }?.toIntOrNull(16)?.let { (0xFF shl 24) or it }
            bf.getAttribute("id") to BorderFill(side("leftBorder"), side("rightBorder"), side("topBorder"), side("bottomBorder"), face)
        }
        // Numbering and bullet definitions, and which paragraph shapes use them.
        // <hh:paraHead>: the level's format ("^1.") as text, its number format and
        // the distance to the text (a percentage of the text size, or HWPUNIT).
        fun gap(head: DomElement?) = head?.getAttribute("textOffset")?.toIntOrNull()?.coerceIn(0, 10_000)?.let {
            if (head.getAttribute("textOffsetType") == "HWPUNIT") it / 10 else it
        } ?: 50
        fun byId(items: List<DomElement>) = items.mapNotNull { e -> e.getAttribute("id").toIntOrNull()?.takeIf { it in 1..1000 }?.let { it to e } }.toMap()
        val numberingNodes = byId(refList?.first(HH, "numberings")?.all(HH, "numbering").orEmpty())
        val numberings = (1..(numberingNodes.keys.maxOrNull() ?: 0)).map { id ->
            NumberingDef(numberingNodes[id]?.all(HH, "paraHead").orEmpty().take(10).map { h ->
                NumberLevel(h.textContent.orEmpty().take(64), NUMBER_FORMATS.indexOf(h.getAttribute("numFormat")).coerceAtLeast(0),
                    h.getAttribute("start").toIntOrNull()?.coerceIn(0, 10_000) ?: 1, gap(h))
            })
        }
        val bulletNodes = byId(refList?.first(HH, "bullets")?.all(HH, "bullet").orEmpty())
        val bullets = (1..(bulletNodes.keys.maxOrNull() ?: 0)).map { id ->
            val b = bulletNodes[id]
            val c = b?.getAttribute("char")?.firstOrNull()
            BulletDef(when {
                c == null || b.getAttribute("useImage") == "1" -> ""
                c.code in 0xF000..0xF0FF -> bulletGlyph(c.code, "wingdings")
                else -> c.toString()
            }, gap(b?.child(HH, "paraHead")))
        }
        val headings = refList?.first(HH, "paraProperties")?.all(HH, "paraPr").orEmpty().mapNotNull { pp ->
            val h = pp.first(HH, "heading") ?: return@mapNotNull null
            val kind = when (h.getAttribute("type")) { "OUTLINE" -> 1; "NUMBER" -> 2; "BULLET" -> 3; else -> return@mapNotNull null }
            pp.getAttribute("id") to ParaHeading(kind, h.getAttribute("idRef").toIntOrNull() ?: 0, h.getAttribute("level").toIntOrNull()?.coerceIn(0, 9) ?: 0)
        }.toMap()
        // Tab stops; Hangul saves their positions for itself in a <hp:case> and doubled
        // in the <hp:default> older readers take.
        val tabs = refList?.first(HH, "tabProperties")?.all(HH, "tabPr").orEmpty().associate { tp ->
            val (items, scale) = hwpUnits(tp, "tabItem")
            tp.getAttribute("id") to items.mapNotNull { t ->
                val pos = t.longOrNull("pos")?.div(scale)?.takeIf { it in 1..1_000_000 } ?: return@mapNotNull null
                TextFlow.TabStop(pos, when (t.getAttribute("type")) { "RIGHT" -> ParaAlign.RIGHT; "CENTER" -> ParaAlign.CENTER; else -> ParaAlign.LEFT },
                    when (t.getAttribute("leader")) { "", "NONE" -> null; "SOLID", "DOUBLE_SLIM" -> '_'; "DASH", "LONG_DASH" -> '-'; else -> '.' })
            }
        }
        val shapes = HashMap<String, TextFlow.ParaShape>()
        val stops = HashMap<String, List<TextFlow.TabStop>>()
        for (pp in refList?.first(HH, "paraProperties")?.all(HH, "paraPr").orEmpty()) {
            val id = pp.getAttribute("id")
            val (margins, scale) = hwpUnits(pp, "margin")
            val m = margins.firstOrNull()
            fun margin(name: String) = ((m?.child(HC, name)?.longOrNull("value") ?: 0L) / scale).coerceIn(-100_000, 100_000)
            val ls = hwpUnits(pp, "lineSpacing").first.firstOrNull()
            val value = (ls?.longOrNull("value") ?: 160L).coerceIn(0, 100_000)
            shapes[id] = TextFlow.ParaShape(
                align = aligns[id] ?: ParaAlign.LEFT,
                indent = margin("intent"), left = margin("left"), right = margin("right"),
                prev = margin("prev").coerceAtLeast(0), next = margin("next").coerceAtLeast(0),
                spacing = when (ls?.getAttribute("type")) {
                    "FIXED" -> TextFlow.LineSpacing.Exactly(value / scale)
                    "BETWEEN_LINES" -> TextFlow.LineSpacing.Between(value / scale)
                    "AT_LEAST" -> TextFlow.LineSpacing.AtLeast(value / scale)
                    else -> TextFlow.LineSpacing.Percent(value.coerceIn(10, 1000))
                },
                breakNonLatin = pp.child(HH, "breakSetting")?.getAttribute("breakNonLatinWord") != "KEEP_WORD"
            )
            tabs[pp.getAttribute("tabPrIDRef")]?.takeIf { it.isNotEmpty() }?.let { stops[id] = it }
        }
        return Header(styles, aligns, borderFills, headings, numberings, bullets, shapes, stops)
    }

    /**
     * [owner]'s <hh:[name]> elements and the factor their lengths are scaled by: as
     * direct children (1), in the <hp:case> Hangul reads (1), or else in the
     * <hp:default> for older readers (2: lengths saved doubled).
     */
    private fun hwpUnits(owner: DomElement, name: String): Pair<List<DomElement>, Long> {
        owner.all(HH, name).takeIf { it.isNotEmpty() }?.let { return it to 1L }
        val switch = owner.child(HP, "switch") ?: return emptyList<DomElement>() to 1L
        switch.all(HP, "case").firstOrNull { it.all(HH, name).isNotEmpty() }?.let { return it.all(HH, name) to 1L }
        return switch.child(HP, "default")?.all(HH, name).orEmpty() to 2L
    }

    // ---- zip / xml helpers -------------------------------------------------

    private fun ZipArchive.xml(path: String): Document? = SafeXml.parse(this, path)

    private fun Node.children(): List<DomElement> {
        val out = mutableListOf<DomElement>()
        val list = childNodes
        for (i in 0 until list.length) (list.item(i) as? DomElement)?.let { out += it }
        return out
    }

    private fun Node.first(ns: String, name: String): DomElement? {
        for (child in children()) {
            if (child.namespaceURI == ns && child.localName == name) return child
            child.first(ns, name)?.let { return it }
        }
        return null
    }

    private fun Node.all(ns: String, name: String): List<DomElement> =
        children().filter { it.namespaceURI == ns && it.localName == name }

    private fun Node.child(ns: String, name: String): DomElement? =
        children().firstOrNull { it.namespaceURI == ns && it.localName == name }

    /** Alias for [child] used where "the shape's one direct <hp:run>" reads more
     *  clearly as "run" than "child". */
    private fun Node.run(ns: String, name: String): DomElement? = child(ns, name)

    private fun DomElement.long(attr: String): Long = getAttribute(attr).toLongOrNull() ?: 0L
    private fun DomElement.longOrNull(attr: String): Long? = getAttribute(attr).toLongOrNull()
}
