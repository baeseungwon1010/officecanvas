package io.github.baeseungwon1010.officecanvas.hwpx


/** Measured with the browser's fonts, as the pages are drawn ([io.github.baeseungwon1010.officecanvas.draw.WebText]). */
internal actual fun spanWidthHu(span: Span): Float = PageDrawer.widthHu(io.github.baeseungwon1010.officecanvas.draw.WebText, span)

internal actual fun equationExtent(tree: EqNode, sizeHu: Float, colorArgb: Int): EquationExtent? =
    EquationLayout(colorArgb, io.github.baeseungwon1010.officecanvas.draw.WebText).layout(tree, sizeHu).let { EquationExtent(it.width, it.ascent, it.descent) }

/** (Not drawn in the browser yet.) */
internal actual fun rasterizeEquation(eq: HwpxElement.Equation, pxPerHu: Float): io.github.baeseungwon1010.officecanvas.base.Pixels? = null
