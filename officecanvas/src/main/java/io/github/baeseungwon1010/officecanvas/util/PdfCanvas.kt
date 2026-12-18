package io.github.baeseungwon1010.officecanvas.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.Typeface
import android.os.Build
import io.github.baeseungwon1010.officecanvas.base.Pixels
import io.github.baeseungwon1010.officecanvas.pdf.PdfWriter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A canvas whose drawing becomes one page of a PDF: the renderers draw onto it as onto a
 * bitmap, and each call is written out as vectors (paths filled, strokes as their outlines),
 * text (glyph outlines in Type 3 fonts, with their characters, see [PdfWriter]) and pictures.
 * What PDF can't say plainly (gradients, blurred shadows) is drawn into a picture of just that
 * part, at [pxPerPt].
 *
 * The canvas keeps its own matrix and clip: it has no bitmap behind it. Its units start as the
 * page's points, top left origin.
 */
internal class PdfCanvas(
    private val writer: PdfWriter,
    private val page: PdfWriter.Page,
    private val widthPt: Float,
    private val heightPt: Float,
    /** Pixels per point pictures are decoded and parts are rasterized at. */
    val pxPerPt: Float
) : Canvas() {

    private class State(val matrix: Matrix, val clip: RectF)

    private var matrix = Matrix()
    private var clip = RectF(0f, 0f, widthPt, heightPt)
    private val stack = ArrayList<State>()
    private val images = java.util.IdentityHashMap<Bitmap, Int>()

    // ---- state ----

    override fun isHardwareAccelerated() = false
    override fun getWidth() = ceil(widthPt).toInt()
    override fun getHeight() = ceil(heightPt).toInt()
    override fun getSaveCount() = stack.size + 1

    override fun save(): Int {
        stack += State(Matrix(matrix), RectF(clip))
        page.save()
        return stack.size
    }

    @Deprecated("Deprecated in Java")
    override fun saveLayer(bounds: RectF?, paint: Paint?, saveFlags: Int) = save()
    override fun saveLayer(bounds: RectF?, paint: Paint?) = save()
    @Deprecated("Deprecated in Java")
    override fun saveLayer(left: Float, top: Float, right: Float, bottom: Float, paint: Paint?, saveFlags: Int) = save()
    override fun saveLayer(left: Float, top: Float, right: Float, bottom: Float, paint: Paint?) = save()
    @Deprecated("Deprecated in Java")
    override fun saveLayerAlpha(bounds: RectF?, alpha: Int, saveFlags: Int) = save()
    override fun saveLayerAlpha(bounds: RectF?, alpha: Int) = save()
    @Deprecated("Deprecated in Java")
    override fun saveLayerAlpha(left: Float, top: Float, right: Float, bottom: Float, alpha: Int, saveFlags: Int) = save()
    override fun saveLayerAlpha(left: Float, top: Float, right: Float, bottom: Float, alpha: Int) = save()

    override fun restore() {
        if (stack.isEmpty()) return
        val s = stack.removeAt(stack.size - 1)
        matrix = s.matrix; clip = s.clip
        page.restore()
    }

    override fun restoreToCount(saveCount: Int) {
        while (stack.size >= maxOf(saveCount, 1)) restore()
    }

    override fun translate(dx: Float, dy: Float) { matrix.preTranslate(dx, dy) }
    override fun scale(sx: Float, sy: Float) { matrix.preScale(sx, sy) }
    override fun rotate(degrees: Float) { matrix.preRotate(degrees) }
    override fun skew(sx: Float, sy: Float) { matrix.preSkew(sx, sy) }
    override fun concat(matrix: Matrix?) { if (matrix != null) this.matrix.preConcat(matrix) }
    override fun setMatrix(matrix: Matrix?) { if (matrix == null) this.matrix.reset() else this.matrix.set(matrix) }
    @Deprecated("Deprecated in Java")
    override fun getMatrix(ctm: Matrix) { ctm.set(matrix) }

    override fun clipRect(rect: RectF) = clipPath(Path().apply { addRect(rect, Path.Direction.CW) })
    override fun clipRect(rect: Rect) = clipRect(RectF(rect))
    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) = clipRect(RectF(left, top, right, bottom))
    override fun clipRect(left: Int, top: Int, right: Int, bottom: Int) = clipRect(RectF(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat()))
    @Deprecated("Deprecated in Java")
    override fun clipRect(rect: RectF, op: Region.Op) = clipRect(rect)
    @Deprecated("Deprecated in Java")
    override fun clipRect(rect: Rect, op: Region.Op) = clipRect(rect)
    @Deprecated("Deprecated in Java")
    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, op: Region.Op) = clipRect(left, top, right, bottom)
    @Deprecated("Deprecated in Java")
    override fun clipPath(path: Path, op: Region.Op) = clipPath(path)

    override fun clipPath(path: Path): Boolean {
        val device = Path(path).apply { transform(matrix) }
        val b = RectF().also { @Suppress("DEPRECATION") device.computeBounds(it, true) }
        if (!clip.intersect(b)) clip.setEmpty()
        emit(device, PATH_TOLERANCE)
        page.clip(path.fillType == Path.FillType.EVEN_ODD)
        return !clip.isEmpty
    }

    // A clip with a hole in it is never asked for by the renderers; ignored rather than drawn wrong.
    override fun clipOutRect(rect: RectF) = !clip.isEmpty
    override fun clipOutRect(rect: Rect) = !clip.isEmpty
    override fun clipOutRect(left: Float, top: Float, right: Float, bottom: Float) = !clip.isEmpty
    override fun clipOutRect(left: Int, top: Int, right: Int, bottom: Int) = !clip.isEmpty
    override fun clipOutPath(path: Path) = !clip.isEmpty

    override fun getClipBounds(bounds: Rect): Boolean {
        val inverse = Matrix()
        if (clip.isEmpty || !matrix.invert(inverse)) { bounds.setEmpty(); return false }
        val r = RectF(clip)
        inverse.mapRect(r)
        r.roundOut(bounds)
        return true
    }

    private fun rejects(local: RectF): Boolean {
        val r = RectF(local)
        matrix.mapRect(r)
        return clip.isEmpty || !RectF.intersects(clip, r) && !(r.width() == 0f && clip.contains(r.left, r.top))
    }

    @Deprecated("Deprecated in Java")
    override fun quickReject(rect: RectF, type: EdgeType) = rejects(rect)
    override fun quickReject(rect: RectF) = rejects(rect)
    @Deprecated("Deprecated in Java")
    override fun quickReject(path: Path, type: EdgeType) = rejects(RectF().also { @Suppress("DEPRECATION") path.computeBounds(it, true) })
    override fun quickReject(path: Path) = rejects(RectF().also { @Suppress("DEPRECATION") path.computeBounds(it, true) })
    @Deprecated("Deprecated in Java")
    override fun quickReject(left: Float, top: Float, right: Float, bottom: Float, type: EdgeType) = rejects(RectF(left, top, right, bottom))
    override fun quickReject(left: Float, top: Float, right: Float, bottom: Float) = rejects(RectF(left, top, right, bottom))

    // ---- shapes ----

    override fun drawPath(path: Path, paint: Paint) = shape(path, paint)
    override fun drawRect(rect: RectF, paint: Paint) = shape(Path().apply { addRect(rect, Path.Direction.CW) }, paint)
    override fun drawRect(r: Rect, paint: Paint) = drawRect(RectF(r), paint)
    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = drawRect(RectF(left, top, right, bottom), paint)
    override fun drawOval(oval: RectF, paint: Paint) = shape(Path().apply { addOval(oval, Path.Direction.CW) }, paint)
    override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = drawOval(RectF(left, top, right, bottom), paint)
    override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) = shape(Path().apply { addCircle(cx, cy, radius, Path.Direction.CW) }, paint)
    override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) = shape(Path().apply { addRoundRect(rect, rx, ry, Path.Direction.CW) }, paint)
    override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) = drawRoundRect(RectF(left, top, right, bottom), rx, ry, paint)
    override fun drawArc(oval: RectF, startAngle: Float, sweepAngle: Float, useCenter: Boolean, paint: Paint) = shape(Path().apply {
        if (useCenter) { moveTo(oval.centerX(), oval.centerY()); arcTo(oval, startAngle, sweepAngle); close() } else addArc(oval, startAngle, sweepAngle)
    }, paint)
    override fun drawArc(left: Float, top: Float, right: Float, bottom: Float, startAngle: Float, sweepAngle: Float, useCenter: Boolean, paint: Paint) =
        drawArc(RectF(left, top, right, bottom), startAngle, sweepAngle, useCenter, paint)

    override fun drawLine(startX: Float, startY: Float, stopX: Float, stopY: Float, paint: Paint) {
        // A line is only ever stroked, whatever the paint's style.
        val p = if (paint.style == Paint.Style.STROKE) paint else Paint(paint).apply { style = Paint.Style.STROKE }
        shape(Path().apply { moveTo(startX, startY); lineTo(stopX, stopY) }, p)
    }

    override fun drawLines(pts: FloatArray, offset: Int, count: Int, paint: Paint) {
        var i = offset
        while (i + 3 < offset + count) { drawLine(pts[i], pts[i + 1], pts[i + 2], pts[i + 3], paint); i += 4 }
    }
    override fun drawLines(pts: FloatArray, paint: Paint) = drawLines(pts, 0, pts.size, paint)

    override fun drawPaint(paint: Paint) {
        val inverse = Matrix()
        if (clip.isEmpty || !matrix.invert(inverse)) return
        val r = RectF(clip); inverse.mapRect(r)
        shape(Path().apply { addRect(r, Path.Direction.CW) }, Paint(paint).apply { style = Paint.Style.FILL })
    }
    override fun drawColor(color: Int) = drawPaint(Paint().apply { this.color = color })
    override fun drawColor(color: Int, mode: android.graphics.PorterDuff.Mode) = drawColor(color)
    override fun drawRGB(r: Int, g: Int, b: Int) = drawColor(Color.rgb(r, g, b))
    override fun drawARGB(a: Int, r: Int, g: Int, b: Int) = drawColor(Color.argb(a, r, g, b))

    /** [path] drawn with [paint]: a fill of its own outline, or of its stroke's. */
    private fun shape(path: Path, paint: Paint) {
        if (clip.isEmpty) return
        val bounds = RectF().also { @Suppress("DEPRECATION") path.computeBounds(it, true) }
        val pad = if (paint.style == Paint.Style.FILL) 0f else paint.strokeWidth
        bounds.inset(-pad, -pad)
        if (rejects(bounds)) return
        if (needsPixels(paint) || path.isInverseFillType) { rasterize(bounds, paint) { it.drawPath(path, paint) }; return }
        val color = paint.color
        if (Color.alpha(color) == 0) return
        if (paint.style != Paint.Style.STROKE) {
            val fill = if (paint.pathEffect != null) Path().also { Paint(paint).apply { style = Paint.Style.FILL }.getFillPath(path, it) } else path
            fill(fill, color)
        }
        if (paint.style != Paint.Style.FILL) {
            val stroker = Paint(paint).apply { style = Paint.Style.STROKE }
            // A hairline is a device pixel wide: the thinnest line a picture at [pxPerPt] would show.
            val min = 1f / max(1e-6f, scaleOf(matrix) * pxPerPt)
            if (stroker.strokeWidth < min) stroker.strokeWidth = min
            val outline = Path()
            stroker.getFillPath(path, outline)
            outline.fillType = Path.FillType.WINDING
            fill(outline, color)
        }
    }

    private fun fill(path: Path, color: Int) {
        val device = Path(path).apply { transform(matrix) }
        if (emit(device, PATH_TOLERANCE)) page.fill(color, path.fillType == Path.FillType.EVEN_ODD)
    }

    /** Writes [path] (in page points) as the path being built; false when it has no points. */
    private fun emit(path: Path, tolerance: Float): Boolean = emitPath(path, tolerance, page::moveTo, page::lineTo)

    private fun needsPixels(paint: Paint) =
        paint.shader != null || paint.maskFilter != null || paint.xfermode != null || paint.colorFilter != null

    /**
     * Draws what [draw] draws within [local] (canvas units) into a picture of that part of the
     * page at [pxPerPt], clipped as the canvas is, and puts the picture there.
     */
    private fun rasterize(local: RectF, paint: Paint?, draw: (Canvas) -> Unit) {
        val blur = if (paint?.maskFilter != null) paint.strokeWidth + 64f else 0f
        val r = RectF(local).apply { inset(-blur, -blur) }
        matrix.mapRect(r)
        if (!r.intersect(clip)) return
        var k = pxPerPt
        val most = 16_000_000f
        if (r.width() * r.height() * k * k > most) k = sqrt(most / (r.width() * r.height()))
        val w = ceil(r.width() * k).toInt().coerceAtLeast(1)
        val h = ceil(r.height() * k).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(bmp)
            c.scale(w / r.width(), h / r.height())
            c.translate(-r.left, -r.top)
            c.concat(matrix)
            draw(c)
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            var any = false
            for (p in px) if (p ushr 24 != 0) { any = true; break }
            if (!any) return
            val id = writer.image(Pixels(w, h, px))
            page.image(id, doubleArrayOf(r.width().toDouble(), 0.0, 0.0, -r.height().toDouble(), r.left.toDouble(), r.bottom.toDouble()))
        } finally {
            bmp.recycle()
        }
    }

    // ---- pictures ----

    override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
        if (bitmap.isRecycled || dst.isEmpty || clip.isEmpty || rejects(dst)) return
        val whole = src == null || src.left <= 0 && src.top <= 0 && src.right >= bitmap.width && src.bottom >= bitmap.height
        val id = if (whole) images.getOrPut(bitmap) { picture(bitmap) } else {
            val s = Rect(src).apply { if (!intersect(0, 0, bitmap.width, bitmap.height)) return }
            picture(Bitmap.createBitmap(bitmap, s.left, s.top, s.width(), s.height()))
        }
        if (paint?.colorFilter != null || paint?.shader != null) { rasterize(dst, paint) { it.drawBitmap(bitmap, src, dst, paint) }; return }
        val m = Matrix().apply { setValues(floatArrayOf(dst.width(), 0f, dst.left, 0f, -dst.height(), dst.bottom, 0f, 0f, 1f)) }
        m.postConcat(matrix)
        page.image(id, affine(m), paint?.alpha ?: 255)
    }

    override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: Rect, paint: Paint?) = drawBitmap(bitmap, src, RectF(dst), paint)
    override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) =
        drawBitmap(bitmap, null, RectF(left, top, left + bitmap.width, top + bitmap.height), paint)

    override fun drawBitmap(bitmap: Bitmap, matrix: Matrix, paint: Paint?) {
        if (bitmap.isRecycled || clip.isEmpty) return
        val m = Matrix().apply { setValues(floatArrayOf(bitmap.width.toFloat(), 0f, 0f, 0f, -bitmap.height.toFloat(), bitmap.height.toFloat(), 0f, 0f, 1f)) }
        m.postConcat(matrix)
        m.postConcat(this.matrix)
        page.image(images.getOrPut(bitmap) { picture(bitmap) }, affine(m), paint?.alpha ?: 255)
    }

    private fun picture(bitmap: Bitmap): Int {
        // The JPEG the picture came from, when it isn't far bigger than the picture drawn: smaller
        // than the picture encoded again, and no second loss.
        SafeBitmaps.Sources.of(bitmap)?.let { file ->
            val info = PdfWriter.JpegInfo.of(file)
            val drawn = bitmap.width.toLong() * bitmap.height
            if (info != null && (info.width.toLong() * info.height <= drawn * 4 || file.size <= drawn / 3)) writer.jpeg(file)?.let { return it }
        }
        val b = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return writer.image(Pixels(b.width, b.height, px))
    }

    // ---- text ----

    override fun drawText(text: String, x: Float, y: Float, paint: Paint) = text(text, 0, text.length, x, y, paint)
    override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) = text(text, start, end, x, y, paint)
    override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) = text(text, start, end, x, y, paint)
    override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) = text(String(text), index, index + count, x, y, paint)
    override fun drawTextRun(text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) =
        text(String(text), index, index + count, x, y, paint, aligned = false)
    override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) =
        text(text, start, end, x, y, paint, aligned = false)

    private class FontKey(val typeface: Typeface?, val fakeBold: Boolean, val locales: String) {
        override fun equals(other: Any?) = other is FontKey && other.typeface == typeface && other.fakeBold == fakeBold && other.locales == locales
        override fun hashCode() = (typeface?.hashCode() ?: 0) * 31 + fakeBold.hashCode() * 7 + locales.hashCode()
    }

    /**
     * Text from [start] to [end] of [text] on the baseline at [x], [y], each character's glyph
     * from the font that draws it on screen, placed where the screen places it.
     */
    private fun text(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint, aligned: Boolean = true) {
        if (start >= end || clip.isEmpty) return
        val size = paint.textSize
        if (!(size > 0f)) return
        val widths = FloatArray(end - start)
        paint.getTextWidths(text, start, end, widths)
        var total = 0f
        for (w in widths) total += w
        val x0 = if (!aligned) x else when (paint.textAlign) {
            Paint.Align.CENTER -> x - total / 2
            Paint.Align.RIGHT -> x - total
            else -> x
        }
        val box = RectF(x0 - size, y - size * 1.5f, x0 + total + size, y + size * 0.6f)
        if (rejects(box)) return
        if (needsPixels(paint)) {
            rasterize(box, paint) { c ->
                val p = Paint(paint).apply { textAlign = Paint.Align.LEFT }
                c.drawText(text, start, end, x0, y, p)
            }
            return
        }
        // The shadow first, sharp: PDF has no blur, and a soft shadow is a picture's worth for a few letters.
        if (Build.VERSION.SDK_INT >= 29 && Color.alpha(paint.shadowLayerColor) != 0 && (paint.shadowLayerDx != 0f || paint.shadowLayerDy != 0f)) {
            glyphs(text, start, end, widths, x0 + paint.shadowLayerDx, y + paint.shadowLayerDy, paint, paint.shadowLayerColor)
        }
        glyphs(text, start, end, widths, x0, y, paint, paint.color)
        if (paint.isUnderlineText || paint.isStrikeThruText) {
            val thick = if (Build.VERSION.SDK_INT >= 29) paint.underlineThickness else size / 18f
            val lines = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paint.color; style = Paint.Style.FILL }
            if (paint.isUnderlineText) {
                val at = if (Build.VERSION.SDK_INT >= 29) paint.underlinePosition else size / 9f
                drawRect(x0, y + at, x0 + total, y + at + max(thick, 1e-3f), lines)
            }
            if (paint.isStrikeThruText) {
                val at = if (Build.VERSION.SDK_INT >= 29) paint.strikeThruPosition else -size * 0.3f
                drawRect(x0, y + at, x0 + total, y + at + max(thick, 1e-3f), lines)
            }
        }
    }

    private fun glyphs(text: CharSequence, start: Int, end: Int, widths: FloatArray, x0: Float, y: Float, paint: Paint, color: Int) {
        if (Color.alpha(color) == 0) return
        val size = paint.textSize
        val sx = paint.textScaleX.takeIf { it > 0f } ?: 1f
        val key = FontKey(paint.typeface, paint.isFakeBoldText, if (Build.VERSION.SDK_INT >= 24) paint.textLocales.toLanguageTags() else "")
        val list = ArrayList<PdfWriter.Glyph>(end - start)
        val advances = DoubleArray(end - start)
        val cps = IntArray(end - start)
        val em = (size * sx).toDouble()
        var n = 0
        var startX = x0
        var i = start
        while (i < end) {
            val cp = Character.codePointAt(text, i)
            val len = Character.charCount(cp)
            var adv = 0f
            for (j in i until minOf(i + len, end)) adv += widths[j - start]
            i += len
            if (invisible(cp)) {
                // Takes its room (if any) without a glyph: before the first glyph it moves the start.
                if (n == 0) startX += adv else advances[n - 1] += adv / em
                continue
            }
            list += writer.glyph(key, cp) { out -> outline(cp, paint, out) }
            cps[n] = cp
            advances[n++] = adv / em
        }
        if (n == 0) return
        spreadLigatures(list, cps, advances, n)
        val skew = paint.textSkewX
        // Text space: one em along the baseline, y up; Android's skew leans x by y measured down.
        val local = doubleArrayOf((size * sx).toDouble(), 0.0, (-size * skew).toDouble(), (-size).toDouble(), startX.toDouble(), y.toDouble())
        page.text(compose(affine(matrix), local), list, advances.copyOf(n), color)
    }

    /** The outline of [cp] in [paint]'s font (or the fallback that draws it) at 1000 units an em, y up. */
    private fun outline(cp: Int, paint: Paint, out: PdfWriter.Outline): Double {
        val p = glyphPaint.apply {
            reset()
            isAntiAlias = true
            typeface = paint.typeface
            isFakeBoldText = paint.isFakeBoldText
            textSize = 1000f
            if (Build.VERSION.SDK_INT >= 24) textLocales = paint.textLocales
            if (Build.VERSION.SDK_INT >= 26) fontFeatureSettings = paint.fontFeatureSettings
        }
        val s = String(Character.toChars(cp))
        val width = p.measureText(s).toDouble()
        if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) return width
        val path = Path()
        p.getTextPath(s, 0, s.length, 0f, 0f, path)
        path.transform(FLIP)
        emitPath(path, GLYPH_TOLERANCE, { x, yy -> out.moveTo(x, yy) }, { x, yy -> out.lineTo(x, yy) })
        return width
    }

    private val glyphPaint = Paint()

    companion object {
        /** How far a curve's straight pieces may stray from it, in points: invisible at 6400 %. */
        private const val PATH_TOLERANCE = 0.01f
        /** The same for glyphs, in thousandths of an em. */
        private const val GLYPH_TOLERANCE = 0.4f

        private val FLIP = Matrix().apply { setScale(1f, -1f) }

        /** [m] as PDF's six numbers. */
        fun affine(m: Matrix): DoubleArray {
            val v = FloatArray(9)
            m.getValues(v)
            return doubleArrayOf(v[Matrix.MSCALE_X].toDouble(), v[Matrix.MSKEW_Y].toDouble(), v[Matrix.MSKEW_X].toDouble(),
                v[Matrix.MSCALE_Y].toDouble(), v[Matrix.MTRANS_X].toDouble(), v[Matrix.MTRANS_Y].toDouble())
        }

        /** [outer] after [inner]: a point goes through [inner], then [outer]. */
        fun compose(outer: DoubleArray, inner: DoubleArray): DoubleArray {
            val (a, b, c, d, e) = outer; val f = outer[5]
            val (a2, b2, c2, d2, e2) = inner; val f2 = inner[5]
            return doubleArrayOf(a2 * a + b2 * c, a2 * b + b2 * d, c2 * a + d2 * c, c2 * b + d2 * d, e2 * a + f2 * c + e, e2 * b + f2 * d + f)
        }

        private fun scaleOf(m: Matrix): Float {
            val v = FloatArray(9); m.getValues(v)
            val s = sqrt(abs(v[Matrix.MSCALE_X] * v[Matrix.MSCALE_Y] - v[Matrix.MSKEW_X] * v[Matrix.MSKEW_Y]))
            return if (s.isFinite() && s > 0f) s else 1f
        }

        /**
         * [path] as straight pieces no further than [tolerance] from it, each contour started
         * with [moveTo]; false when it has none. (Two points at the same fraction of the length
         * mark a jump to a new contour.)
         */
        fun emitPath(path: Path, tolerance: Float, moveTo: (Double, Double) -> Unit, lineTo: (Double, Double) -> Unit): Boolean {
            val pts = path.approximate(tolerance)
            if (pts.size < 6) return false
            var i = 0
            var lastF = -1f; var lastX = 0f; var lastY = 0f
            var any = false
            while (i + 2 < pts.size) {
                val f = pts[i]; val x = pts[i + 1]; val y = pts[i + 2]
                if (i == 0 || f == lastF) {
                    if (i == 0 || x != lastX || y != lastY) { moveTo(x.toDouble(), y.toDouble()); any = true }
                } else lineTo(x.toDouble(), y.toDouble())
                lastF = f; lastX = x; lastY = y
                i += 3
            }
            return any
        }

        /**
         * A ligature's characters share its advance: the font measured the whole of "ffi" on the
         * "f" and nothing on the rest, and each is set here as its own glyph, so the advance is
         * split among them by their own widths. Combining marks keep theirs (none).
         */
        private fun spreadLigatures(glyphs: List<PdfWriter.Glyph>, cps: IntArray, advances: DoubleArray, n: Int) {
            var k = 0
            while (k < n) {
                var e = k + 1
                while (e < n && advances[e] == 0.0 && !mark(cps[e])) e++
                if (e - k > 1 && advances[k] > 0.0) {
                    var natural = 0.0
                    for (j in k until e) natural += glyphs[j].width
                    if (natural > 0.0) {
                        val total = advances[k]
                        for (j in k until e) advances[j] = total * glyphs[j].width / natural
                    }
                }
                k = e
            }
        }

        private fun mark(cp: Int): Boolean {
            val t = Character.getType(cp)
            return t == Character.NON_SPACING_MARK.toInt() || t == Character.ENCLOSING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt()
        }

        private fun invisible(cp: Int) = cp < 0x20 || cp == 0xAD || cp == 0xFEFF || cp in 0x200B..0x200F || cp in 0x2028..0x202E || cp in 0x2060..0x206F
    }
}
