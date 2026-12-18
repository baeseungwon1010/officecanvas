package io.github.baeseungwon1010.officecanvas.hwpx

import io.github.baeseungwon1010.officecanvas.util.AndroidText
import io.github.baeseungwon1010.officecanvas.util.CanvasGfx

internal actual fun spanWidthHu(span: Span): Float = HwpxRenderer.widthHu(span)

internal actual fun equationExtent(tree: EqNode, sizeHu: Float, colorArgb: Int): EquationExtent? =
    EquationLayout(colorArgb, AndroidText).layout(tree, sizeHu).let { EquationExtent(it.width, it.ascent, it.descent) }

internal actual fun rasterizeEquation(eq: HwpxElement.Equation, pxPerHu: Float): io.github.baeseungwon1010.officecanvas.base.Pixels? = try {
    val w = (eq.widthHu * pxPerHu).toInt(); val h = (eq.heightHu * pxPerHu).toInt()
    if (w < 1 || h < 1 || w.toLong() * h > 16_000_000L) null else {
        val laid = EquationLayout(eq.colorArgb, AndroidText).layout(eq.tree ?: EquationParser.parse(eq.script), eq.sizeHu * pxPerHu)
        if (laid.width <= 0f || laid.height <= 0f) null else {
            val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                // As the renderer draws it: fitted to the box, the baseline where it was saved.
                val canvas = android.graphics.Canvas(bmp)
                val k = minOf(w / laid.width, h / laid.height, 1.25f).coerceAtLeast(0.2f)
                // (Kept inside the picture: the box saved may be shorter than the typeset formula.)
                val base = (h * eq.baselinePercent / 100f).coerceAtMost(h - laid.descent * k).coerceAtLeast(laid.ascent * k)
                canvas.translate((w - laid.width * k) / 2, base)
                canvas.scale(k, k)
                laid.draw(CanvasGfx(canvas, null), 0f, 0f)
                val px = IntArray(w * h)
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                io.github.baeseungwon1010.officecanvas.base.Pixels(w, h, px)
            } finally {
                bmp.recycle()
            }
        }
    }
} catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
