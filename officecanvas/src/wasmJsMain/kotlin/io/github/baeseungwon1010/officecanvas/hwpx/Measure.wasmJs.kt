package io.github.baeseungwon1010.officecanvas.hwpx


/** Measured with the browser's fonts, as the pages are drawn ([io.github.baeseungwon1010.officecanvas.draw.WebText]). */
internal actual fun spanWidthHu(span: Span): Float = PageDrawer.widthHu(io.github.baeseungwon1010.officecanvas.draw.WebText, span)

internal actual fun equationExtent(tree: EqNode, sizeHu: Float, colorArgb: Int): EquationExtent? =
    EquationLayout(colorArgb, io.github.baeseungwon1010.officecanvas.draw.WebText).layout(tree, sizeHu).let { EquationExtent(it.width, it.ascent, it.descent) }

/** Drawn as on Android: fitted to its box, the baseline where it was saved, kept inside the picture. */
internal actual fun rasterizeEquation(eq: HwpxElement.Equation, pxPerHu: Float): io.github.baeseungwon1010.officecanvas.base.Pixels? = try {
    val w = (eq.widthHu * pxPerHu).toInt(); val h = (eq.heightHu * pxPerHu).toInt()
    val g = io.github.baeseungwon1010.officecanvas.draw.WebCanvasGfx.create(w, h)
    if (g == null) null else {
        val laid = EquationLayout(eq.colorArgb, g).layout(eq.tree ?: EquationParser.parse(eq.script), eq.sizeHu * pxPerHu)
        if (laid.width <= 0f || laid.height <= 0f) null else {
            val k = minOf(w / laid.width, h / laid.height, 1.25f).coerceAtLeast(0.2f)
            val base = (h * eq.baselinePercent / 100f).coerceAtMost(h - laid.descent * k).coerceAtLeast(laid.ascent * k)
            g.translate((w - laid.width * k) / 2, base)
            g.scale(k, k)
            laid.draw(g, 0f, 0f)
            g.pixels()
        }
    }
} catch (e: Exception) { null }
