package io.github.baeseungwon1010.officecanvas.hwpx

/**
 * Text measured for laying out the formats that save no layout (Word, HWPML), with the faces
 * and sizes the platform draws them in, so lines break where the drawn text needs them to.
 */
internal expect fun spanWidthHu(span: Span): Float

/** An equation typeset at [sizeHu]: its advance and the room above and below its baseline. */
internal class EquationExtent(val width: Float, val ascent: Float, val descent: Float) {
    val height get() = ascent + descent
}

/** [tree] typeset at [sizeHu] as it will be drawn, or null when it can't be. */
internal expect fun equationExtent(tree: EqNode, sizeHu: Float, colorArgb: Int): EquationExtent?
