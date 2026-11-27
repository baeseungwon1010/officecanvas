package io.github.baeseungwon1010.officecanvas.hwpx

internal actual fun spanWidthHu(span: Span): Float = HwpxRenderer.widthHu(span)

internal actual fun equationExtent(tree: EqNode, sizeHu: Float, colorArgb: Int): EquationExtent? =
    EquationLayout(colorArgb).layout(tree, sizeHu).let { EquationExtent(it.width, it.ascent, it.descent) }
