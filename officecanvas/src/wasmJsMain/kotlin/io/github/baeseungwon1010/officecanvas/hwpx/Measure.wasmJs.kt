package io.github.baeseungwon1010.officecanvas.hwpx

import io.github.baeseungwon1010.officecanvas.base.LruMap

/**
 * In the browser, text is measured with the worker's OffscreenCanvas: Latin text in the common
 * Office faces or their metric clones where the system has them (the faces the Android build
 * bundles), everything else in the serif or sans-serif family the face name suggests, as on
 * Android. Lines break close to, not always exactly where, the Android build breaks them.
 */
// (Setting a canvas's font parses it again each time, so it is set only when it changes.)
@JsFun("""(font, text) => {
    const m = globalThis.__ocMeasure || (globalThis.__ocMeasure = { c: new OffscreenCanvas(1, 1).getContext('2d'), font: '' });
    if (m.font !== font) { m.c.font = font; m.font = font; }
    return m.c.measureText(text).width;
}""")
private external fun jsMeasure(font: String, text: String): Double

private const val PX = 100.0 // measured at 100 px and scaled, for exact fractional widths

/** Widths at [PX] by font and text: laying a document out measures the same words again and again. */
private val widths = LruMap<String, Double>(50_000)

internal actual fun spanWidthHu(span: Span): Float {
    span.tabHu?.let { return it.toFloat() }
    val st = span.style
    if (span.text.isEmpty()) return 0f
    val font = (if (st.italic) "italic " else "") + (if (st.bold) "bold " else "") + "${PX}px " + familyFor(span)
    val sizeHu = st.sizePt * (if (st.script != 0) 0.7f else 1f) * (HWPUNIT_PER_INCH / 72.0)
    val key = font + '\u0000' + span.text
    val w = (widths[key] ?: jsMeasure(font, span.text).also { widths[key] = it }) / PX * sizeHu
    val scaleX = st.widthPercent.coerceIn(50, 200) / 100.0
    val spacing = st.spacingPercent.coerceIn(-50, 50) / 100.0 * sizeHu * span.text.length
    return (w * scaleX + spacing).toFloat()
}

private fun familyFor(span: Span): String {
    val st = span.style
    val hasHangul = span.text.any { it.code in 0x1100..0x11FF || it.code in 0x3130..0x318F || it.code in 0xAC00..0xD7A3 || it.code in 0x4E00..0x9FFF }
    if (!hasHangul) {
        val latin = st.latinFace?.lowercase().orEmpty()
        when {
            "calibri" in latin -> return "Calibri, Carlito, sans-serif"
            "arial" in latin || "helvetica" in latin -> return "Arial, 'Liberation Sans', sans-serif"
            "times" in latin -> return "'Times New Roman', 'Liberation Serif', serif"
            "courier" in latin -> return "'Courier New', 'Liberation Mono', monospace"
        }
    }
    val name = (if (hasHangul) st.hangulFace else st.latinFace ?: st.hangulFace)?.lowercase().orEmpty()
    return if (SERIF_FACES.any { it in name }) "serif" else "sans-serif"
}

private val SERIF_FACES = listOf("바탕", "명조", "궁서", "batang", "myeongjo", "gungsuh", "times", "serif", "신명", "한양신명조", "함초롬바탕", "cambria", "georgia", "garamond", "palatino", "book antiqua", "century")

/** A rough extent: the equation's text set in a line (the browser doesn't typeset equations yet). */
internal actual fun equationExtent(tree: EqNode, sizeHu: Float, colorArgb: Int): EquationExtent? {
    val text = flatten(tree).ifBlank { return null }
    val w = jsMeasure("100px serif", text) / 100.0 * sizeHu
    return EquationExtent(w.toFloat(), sizeHu * 0.8f, sizeHu * 0.25f)
}

private fun flatten(n: EqNode, depth: Int = 0): String = if (depth > 40) "" else when (n) {
    is EqNode.Text -> n.text
    is EqNode.Row -> n.items.joinToString("") { flatten(it, depth + 1) }
    else -> ""
}

/** (Not drawn in the browser yet.) */
internal actual fun rasterizeEquation(eq: HwpxElement.Equation, pxPerHu: Float): io.github.baeseungwon1010.officecanvas.base.Pixels? = null
