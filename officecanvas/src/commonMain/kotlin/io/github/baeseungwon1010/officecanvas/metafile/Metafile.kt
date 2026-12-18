package io.github.baeseungwon1010.officecanvas.metafile

import io.github.baeseungwon1010.officecanvas.base.le16
import io.github.baeseungwon1010.officecanvas.base.le16s
import io.github.baeseungwon1010.officecanvas.base.le32
import io.github.baeseungwon1010.officecanvas.base.u8
import io.github.baeseungwon1010.officecanvas.draw.Gfx
import io.github.baeseungwon1010.officecanvas.draw.OfficeFace
import io.github.baeseungwon1010.officecanvas.draw.PathBuilder
import io.github.baeseungwon1010.officecanvas.draw.Shape
import io.github.baeseungwon1010.officecanvas.draw.TextStyle
import io.github.baeseungwon1010.officecanvas.ppt.fixSymbolText
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Windows metafiles played onto a [Gfx], scaled into a rectangle: EMF (MS-EMF) and the older 16-bit
 * WMF, with or without its placeable header. Office keeps diagrams, charts and clip art as these,
 * which no picture decoder reads.
 *
 * Covers the GDI records such pictures are made of: paths (text drawn as outlines among them),
 * lines, polygons, Béziers, rectangles, ellipses, pens (dashes too) and brushes, text with its
 * per-character advances and escapement, embedded DIB bitmaps, and the window, viewport and world
 * transforms. Clipping, raster operations, hatches, arcs and EMF+ records are left out.
 */
internal object Metafile {

    fun isEmf(b: ByteArray) = b.size >= 88 && b.le32(0) == 1 && b.le32(40) == 0x464D4520
    fun isPlaceableWmf(b: ByteArray) = b.size >= 4 && b.le32(0) == MetaBytes.PLACEABLE_KEY
    fun isRawWmf(b: ByteArray) = b.size > 18 && (b[0].toInt() == 1 || b[0].toInt() == 2) && b[1].toInt() == 0 && b[2].toInt() == 9 && b[3].toInt() == 0
    fun isMetafile(b: ByteArray) = isEmf(b) || isPlaceableWmf(b) || isRawWmf(b)

    /** Plays [bytes] (a metafile of any kind) into [left]..[bottom] of [g]; false if it is none. */
    fun draw(g: Gfx, bytes: ByteArray, left: Float, top: Float, right: Float, bottom: Float): Boolean {
        val wmf = when {
            isEmf(bytes) -> { drawEmf(g, bytes, left, top, right, bottom); return true }
            isPlaceableWmf(bytes) -> bytes
            isRawWmf(bytes) -> wmfFromRaw(bytes) ?: return true
            else -> return false
        }
        drawWmf(g, wmf, left, top, right, bottom)
        return true
    }

    /**
     * Gives a WMF without a placeable header one, taking the extent from its SetWindowOrg and
     * SetWindowExt records (the first of each). Null when it has none.
     */
    fun wmfFromRaw(wmf: ByteArray): ByteArray? {
        var off = 18
        var orgX = 0; var orgY = 0
        var ext: Pair<Int, Int>? = null
        while (off + 10 <= wmf.size) {
            val words = wmf.le32(off).toLong() and 0xFFFFFFFFL
            if (words < 3) break
            when (wmf.le16(off + 4)) {
                0x020B -> { orgY = wmf.le16s(off + 6).toInt(); orgX = wmf.le16s(off + 8).toInt() }
                0x020C -> if (ext == null) ext = wmf.le16s(off + 8).toInt() to wmf.le16s(off + 6).toInt()
                0x0000 -> break
            }
            if (ext != null && off > 18) break
            // Records must move forward and stay inside the file.
            if (words * 2 > wmf.size - off) break
            off += (words * 2).toInt()
        }
        val (w, h) = ext ?: return null
        if (w == 0 || h == 0) return null
        return MetaBytes.placeable(wmf, orgX, orgY, orgX + w, orgY + h)
    }

    fun drawEmf(g: Gfx, emf: ByteArray, left: Float, top: Float, right: Float, bottom: Float) {
        if (!isEmf(emf)) return
        val bl = emf.le32(8).toFloat(); val bt = emf.le32(12).toFloat(); val br = emf.le32(16).toFloat(); val bb = emf.le32(20).toFloat()
        if (br <= bl || bb <= bt) return
        val sx = (right - left) / (br - bl + 1); val sy = (bottom - top) / (bb - bt + 1)
        val toDst = Affine(sx, 0f, 0f, sy, left - bl * sx, top - bt * sy)
        g.save()
        try {
            g.clipRect(left, top, right, bottom)
            EmfPlayer(emf, g, toDst).play()
        } finally {
            g.restore()
        }
    }

    fun drawWmf(g: Gfx, wmf: ByteArray, left: Float, top: Float, right: Float, bottom: Float) {
        if (wmf.size < 40 || !isPlaceableWmf(wmf)) return
        val l = wmf.le16s(6).toFloat(); val t = wmf.le16s(8).toFloat(); val r = wmf.le16s(10).toFloat(); val b = wmf.le16s(12).toFloat()
        if (r == l || b == t) return
        g.save()
        try {
            g.clipRect(left, top, right, bottom)
            WmfPlayer(wmf, g, left, top, right - left, bottom - top, l, t, r - l, b - t).play()
        } finally {
            g.restore()
        }
    }

    /** Points left for a whole picture: one made of millions of tiny records stops drawing rather than going on without end. */
    private const val MAX_POINTS = 4_000_000
    private const val MAX_RECORDS = 1_000_000
    private const val MAX_SAVED_STATES = 1024

    // ---- shared ----

    /** x' = a x + c y + e, y' = b x + d y + f. */
    private class Affine(var a: Float = 1f, var b: Float = 0f, var c: Float = 0f, var d: Float = 1f, var e: Float = 0f, var f: Float = 0f) {
        fun copy() = Affine(a, b, c, d, e, f)
        fun set(o: Affine) { a = o.a; b = o.b; c = o.c; d = o.d; e = o.e; f = o.f }
        fun x(x: Float, y: Float) = a * x + c * y + e
        fun y(x: Float, y: Float) = b * x + d * y + f

        /** [o] after this. */
        fun then(o: Affine) = Affine(o.a * a + o.c * b, o.b * a + o.d * b, o.a * c + o.c * d, o.b * c + o.d * d, o.a * e + o.c * f + o.e, o.b * e + o.d * f + o.f)

        /** How long [r] becomes on average: the root of the lengths along each axis multiplied. */
        fun radius(r: Float) = sqrt(hypot(a * r, b * r) * hypot(c * r, d * r))

        /** [p]'s points mapped. */
        fun map(p: Shape.Path): Shape.Path {
            val pts = FloatArray(p.pts.size)
            for (i in 0 until pts.size / 2) { val x = p.pts[2 * i]; val y = p.pts[2 * i + 1]; pts[2 * i] = x(x, y); pts[2 * i + 1] = y(x, y) }
            return Shape.Path(p.ops, pts, p.evenOdd)
        }
    }

    private fun PathBuilder.rect(l: Float, t: Float, r: Float, b: Float) { moveTo(l, t); lineTo(r, t); lineTo(r, b); lineTo(l, b); close() }

    /** A quarter circle's control points sit this far along its tangents (of the radius). */
    private const val K = 0.5522848f

    private fun PathBuilder.oval(l: Float, t: Float, r: Float, b: Float) {
        val cx = (l + r) / 2; val cy = (t + b) / 2; val rx = (r - l) / 2; val ry = (b - t) / 2
        moveTo(cx + rx, cy)
        cubicTo(cx + rx, cy + ry * K, cx + rx * K, cy + ry, cx, cy + ry)
        cubicTo(cx - rx * K, cy + ry, cx - rx, cy + ry * K, cx - rx, cy)
        cubicTo(cx - rx, cy - ry * K, cx - rx * K, cy - ry, cx, cy - ry)
        cubicTo(cx + rx * K, cy - ry, cx + rx, cy - ry * K, cx + rx, cy)
        close()
    }

    private fun PathBuilder.roundRect(l0: Float, t0: Float, r0: Float, b0: Float, rx0: Float, ry0: Float) {
        val l = minOf(l0, r0); val r = maxOf(l0, r0); val t = minOf(t0, b0); val b = maxOf(t0, b0)
        val rx = abs(rx0).coerceAtMost((r - l) / 2); val ry = abs(ry0).coerceAtMost((b - t) / 2)
        if (rx <= 0f || ry <= 0f) { rect(l, t, r, b); return }
        val kx = rx * (1 - K); val ky = ry * (1 - K)
        moveTo(l + rx, t)
        lineTo(r - rx, t); cubicTo(r - kx, t, r, t + ky, r, t + ry)
        lineTo(r, b - ry); cubicTo(r, b - ky, r - kx, b, r - rx, b)
        lineTo(l + rx, b); cubicTo(l + kx, b, l, b - ky, l, b - ry)
        lineTo(l, t + ry); cubicTo(l, t + ky, l + kx, t, l + rx, t)
        close()
    }

    /** The path's outline length (its curves by their control polygons), for a dash pattern's count. */
    private fun length(p: Shape.Path): Float {
        var total = 0f; var px = 0f; var py = 0f; var sx = 0f; var sy = 0f
        var i = 0
        for (o in p.ops) when (o) {
            Shape.Path.MOVE -> { px = p.pts[i]; py = p.pts[i + 1]; sx = px; sy = py; i += 2 }
            Shape.Path.LINE -> { total += hypot(p.pts[i] - px, p.pts[i + 1] - py); px = p.pts[i]; py = p.pts[i + 1]; i += 2 }
            Shape.Path.CUBIC -> {
                total += hypot(p.pts[i] - px, p.pts[i + 1] - py) + hypot(p.pts[i + 2] - p.pts[i], p.pts[i + 3] - p.pts[i + 1]) + hypot(p.pts[i + 4] - p.pts[i + 2], p.pts[i + 5] - p.pts[i + 3])
                px = p.pts[i + 4]; py = p.pts[i + 5]; i += 6
            }
            else -> { total += hypot(sx - px, sy - py); px = sx; py = sy }
        }
        return total
    }

    /** A dash pattern of [intervals], or none (solid) where the outline would take too many dashes to draw. */
    private fun dashes(intervals: FloatArray, p: Shape.Path): FloatArray? {
        val period = intervals.sum()
        return intervals.takeIf { period > 0f && length(p) / period <= 20_000 }
    }

    private fun serif(face: String) = face.lowercase().let { "times" in it || ("serif" in it && "sans" !in it) || "symbol" in it }

    /**
     * [raw] in [face] [size] units high, starting at ([x], [y]) as [align] (TA_ flags) says, turned
     * [escapement] degrees (counter-clockwise) about that point; each character [dx] apart where given.
     */
    private fun text(
        g: Gfx, raw: String, face: String, size: Float, bold: Boolean, italic: Boolean, color: Int,
        align: Int, x: Float, y: Float, escapement: Float, dx: FloatArray?
    ) {
        val s = fixSymbolText(raw, face)
        if (s.isEmpty()) return
        val style = TextStyle(OfficeFace.of(face), serif(face), size, bold, italic)
        val shift = when {
            align and TA_BASELINE == TA_BASELINE -> 0f
            align and TA_BOTTOM != 0 -> -g.descent(style)
            else -> -g.ascent(style)
        }
        g.save()
        try {
            g.translate(x, y)
            if (escapement != 0f) g.rotate(-escapement)
            if (dx == null || dx.size < s.length) {
                val w = if (align and TA_CENTER != 0) g.measure(s, style) else 0f
                val x0 = when (align and TA_CENTER) { TA_CENTER -> -w / 2; TA_RIGHT -> -w; else -> 0f }
                g.text(s, x0, shift, style, color)
            } else {
                // Each character where the record puts it: equations and labels rely on that spacing.
                var total = 0f
                for (i in s.indices) total += dx[i]
                var cx = when (align and TA_CENTER) { TA_CENTER -> -total / 2; TA_RIGHT -> -total; else -> 0f }
                for (i in s.indices) {
                    if (s[i] != ' ') g.text(s[i].toString(), cx, shift, style, color)
                    cx += dx[i]
                }
            }
        } finally {
            g.restore()
        }
    }

    /** A picture's bounds on [g] from two corners. */
    private fun picture(g: Gfx, bmp: ByteArray, x0: Float, y0: Float, x1: Float, y1: Float) {
        val r = floatArrayOf(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
        if (r[2] - r[0] <= 0f || r[3] - r[1] <= 0f) return
        g.picture(null, { bmp }, r, r)
    }

    private fun rgb(b: ByteArray, o: Int) = (0xFF shl 24) or (b.u8(o) shl 16) or (b.u8(o + 1) shl 8) or b.u8(o + 2)

    private const val TA_RIGHT = 2
    private const val TA_CENTER = 6
    private const val TA_BOTTOM = 8
    private const val TA_BASELINE = 24

    // ---- EMF ----

    private class Pen(val color: Int, val width: Float, val cosmetic: Boolean, val style: Int)
    private class Brush(val color: Int, val hollow: Boolean)
    private class Font(val height: Float, val bold: Boolean, val italic: Boolean, val escapement: Float, val face: String)

    private class EmfState(
        var pen: Pen = BLACK_PEN, var brush: Brush? = WHITE_BRUSH, var font: Font = DEFAULT_FONT,
        var textColor: Int = 0xFF000000.toInt(), var textAlign: Int = 0, var fillWinding: Boolean = false, var mapMode: Int = MM_TEXT,
        var winOrgX: Float = 0f, var winOrgY: Float = 0f, var winExtX: Float = 1f, var winExtY: Float = 1f,
        var vpOrgX: Float = 0f, var vpOrgY: Float = 0f, var vpExtX: Float = 1f, var vpExtY: Float = 1f,
        val world: Affine = Affine()
    ) {
        fun copy() = EmfState(pen, brush, font, textColor, textAlign, fillWinding, mapMode,
            winOrgX, winOrgY, winExtX, winExtY, vpOrgX, vpOrgY, vpExtX, vpExtY, world.copy())
    }

    private class EmfPlayer(private val b: ByteArray, private val g: Gfx, private val toDst: Affine) {
        private val objects = HashMap<Int, Any>()
        private var st = EmfState()
        private val saved = ArrayDeque<EmfState>()
        private var curX = 0f
        private var curY = 0f
        /** The open path bracket (BEGINPATH..ENDPATH), and a closed one awaiting FILLPATH or STROKEPATH. */
        private var path: PathBuilder? = null
        private var bracketPath: Shape.Path? = null
        /** End of the record being played: poly records may not read past it. */
        private var recordEnd = 0
        private var pointBudget = MAX_POINTS

        fun play() {
            var off = 0
            var guard = MAX_RECORDS
            while (off + 8 <= b.size && guard-- > 0 && pointBudget > 0) {
                val type = b.le32(off)
                val size = b.le32(off + 4)
                if (size < 8 || off.toLong() + size > b.size) break
                if (type == EMR_EOF) break
                recordEnd = off + size
                try {
                    record(type, off)
                } catch (e: RuntimeException) {
                    // A malformed record costs that record, not the picture.
                }
                off += size
            }
        }

        private fun i32(o: Int) = b.le32(o)
        private fun i16(o: Int) = b.le16s(o).toFloat()
        private fun f32(o: Int) = Float.fromBits(b.le32(o))

        /** Logical (world) coordinates to [g]'s. */
        private fun transform(): Affine {
            val m = st.world.copy()
            val view = if (st.mapMode == MM_ANISOTROPIC || st.mapMode == MM_ISOTROPIC) {
                val sx = if (st.winExtX != 0f) st.vpExtX / st.winExtX else 1f
                val sy = if (st.winExtY != 0f) st.vpExtY / st.winExtY else 1f
                Affine(sx, 0f, 0f, sy, st.vpOrgX - st.winOrgX * sx, st.vpOrgY - st.winOrgY * sy)
            } else {
                Affine(1f, 0f, 0f, 1f, st.vpOrgX - st.winOrgX, st.vpOrgY - st.winOrgY)
            }
            return m.then(view).then(toDst)
        }

        /** A new path to draw at once, or the open bracket to add to. */
        private fun target(): PathBuilder = path ?: PathBuilder()

        private fun record(type: Int, o: Int) {
            when (type) {
                EMR_SETMAPMODE -> st.mapMode = i32(o + 8)
                EMR_SETWINDOWEXTEX -> { st.winExtX = i32(o + 8).toFloat(); st.winExtY = i32(o + 12).toFloat() }
                EMR_SETWINDOWORGEX -> { st.winOrgX = i32(o + 8).toFloat(); st.winOrgY = i32(o + 12).toFloat() }
                EMR_SETVIEWPORTEXTEX -> { st.vpExtX = i32(o + 8).toFloat(); st.vpExtY = i32(o + 12).toFloat() }
                EMR_SETVIEWPORTORGEX -> { st.vpOrgX = i32(o + 8).toFloat(); st.vpOrgY = i32(o + 12).toFloat() }
                EMR_SETWORLDTRANSFORM -> st.world.set(xform(o + 8))
                EMR_MODIFYWORLDTRANSFORM -> when (i32(o + 32)) {
                    1 -> st.world.set(Affine())
                    2 -> st.world.set(xform(o + 8).then(st.world))
                    3 -> st.world.set(st.world.then(xform(o + 8)))
                    4 -> st.world.set(xform(o + 8))
                }
                EMR_SAVEDC -> if (saved.size < MAX_SAVED_STATES) saved.addLast(st.copy())
                EMR_RESTOREDC -> {
                    var n = -i32(o + 8)
                    while (n-- > 1 && saved.isNotEmpty()) saved.removeLast()
                    saved.removeLastOrNull()?.let { st = it }
                }
                EMR_SETPOLYFILLMODE -> st.fillWinding = i32(o + 8) == 2
                EMR_SETTEXTCOLOR -> st.textColor = rgb(b, o + 8)
                EMR_SETTEXTALIGN -> st.textAlign = i32(o + 8)

                EMR_CREATEPEN -> objects[i32(o + 8)] = Pen(rgb(b, o + 24), i32(o + 16).toFloat(), cosmetic = false, style = i32(o + 12))
                EMR_EXTCREATEPEN -> {
                    val style = i32(o + 28)
                    objects[i32(o + 8)] = Pen(rgb(b, o + 40), i32(o + 32).toFloat(), cosmetic = style and PS_GEOMETRIC == 0, style = style)
                }
                EMR_CREATEBRUSHINDIRECT -> objects[i32(o + 8)] = Brush(rgb(b, o + 16), hollow = i32(o + 12) == BS_NULL)
                EMR_EXTCREATEFONTINDIRECTW -> objects[i32(o + 8)] = font(o + 12)
                EMR_DELETEOBJECT -> objects.remove(i32(o + 8))
                EMR_SELECTOBJECT -> select(i32(o + 8))

                EMR_MOVETOEX -> {
                    curX = i32(o + 8).toFloat(); curY = i32(o + 12).toFloat()
                    path?.moveTo(curX, curY)
                }
                EMR_LINETO -> {
                    val x = i32(o + 8).toFloat(); val y = i32(o + 12).toFloat()
                    val p = path
                    if (p != null) p.lineTo(x, y) else strokeOnly(PathBuilder().apply { moveTo(curX, curY); lineTo(x, y) }.build())
                    curX = x; curY = y
                }
                EMR_POLYLINETO16, EMR_POLYLINETO -> points(o, type == EMR_POLYLINETO16).let { pts ->
                    val t = path ?: PathBuilder().apply { moveTo(curX, curY) }
                    for (i in pts.indices step 2) t.lineTo(pts[i], pts[i + 1])
                    if (path == null) strokeOnly(t.build())
                    if (pts.size >= 2) { curX = pts[pts.size - 2]; curY = pts[pts.size - 1] }
                }
                EMR_POLYBEZIERTO16, EMR_POLYBEZIERTO -> points(o, type == EMR_POLYBEZIERTO16).let { pts ->
                    val t = path ?: PathBuilder().apply { moveTo(curX, curY) }
                    var i = 0
                    while (i + 5 < pts.size) { t.cubicTo(pts[i], pts[i + 1], pts[i + 2], pts[i + 3], pts[i + 4], pts[i + 5]); i += 6 }
                    if (path == null) strokeOnly(t.build())
                    if (pts.size >= 2) { curX = pts[pts.size - 2]; curY = pts[pts.size - 1] }
                }
                EMR_POLYBEZIER16, EMR_POLYBEZIER -> points(o, type == EMR_POLYBEZIER16).let { pts ->
                    if (pts.size < 2) return
                    val t = target()
                    t.moveTo(pts[0], pts[1])
                    var i = 2
                    while (i + 5 < pts.size) { t.cubicTo(pts[i], pts[i + 1], pts[i + 2], pts[i + 3], pts[i + 4], pts[i + 5]); i += 6 }
                    if (path == null) strokeOnly(t.build())
                }
                EMR_POLYLINE16, EMR_POLYLINE, EMR_POLYGON16, EMR_POLYGON -> {
                    val pts = points(o, type == EMR_POLYLINE16 || type == EMR_POLYGON16)
                    if (pts.size < 4) return
                    val t = target()
                    t.moveTo(pts[0], pts[1])
                    for (i in 2 until pts.size step 2) t.lineTo(pts[i], pts[i + 1])
                    val closed = type == EMR_POLYGON16 || type == EMR_POLYGON
                    if (closed) t.close()
                    if (path == null) t.build().let { if (closed) fillAndStroke(it) else strokeOnly(it) }
                }
                EMR_POLYPOLYGON16, EMR_POLYPOLYLINE16, EMR_POLYPOLYGON, EMR_POLYPOLYLINE -> {
                    val small = type == EMR_POLYPOLYGON16 || type == EMR_POLYPOLYLINE16
                    val closed = type == EMR_POLYPOLYGON16 || type == EMR_POLYPOLYGON
                    val step = if (small) 4 else 8
                    val n = i32(o + 24)
                    if (n < 0 || n > (recordEnd - o - 32) / 4) return
                    var p = o + 32 + 4 * n
                    val t = target()
                    for (k in 0 until n) {
                        val count = i32(o + 32 + 4 * k)
                        if (count < 0 || count > (recordEnd - p) / step || count > pointBudget) return
                        pointBudget -= count
                        for (j in 0 until count) {
                            val x = if (small) i16(p) else i32(p).toFloat()
                            val y = if (small) i16(p + 2) else i32(p + 4).toFloat()
                            p += step
                            if (j == 0) t.moveTo(x, y) else t.lineTo(x, y)
                        }
                        if (closed) t.close()
                    }
                    if (path == null) t.build().let { if (closed) fillAndStroke(it) else strokeOnly(it) }
                }
                EMR_RECTANGLE, EMR_ELLIPSE, EMR_ROUNDRECT -> {
                    val l = i32(o + 8).toFloat(); val t0 = i32(o + 12).toFloat(); val r = i32(o + 16).toFloat(); val bt = i32(o + 20).toFloat()
                    val t = target()
                    when (type) {
                        EMR_RECTANGLE -> t.rect(minOf(l, r), minOf(t0, bt), maxOf(l, r), maxOf(t0, bt))
                        EMR_ELLIPSE -> t.oval(minOf(l, r), minOf(t0, bt), maxOf(l, r), maxOf(t0, bt))
                        else -> t.roundRect(l, t0, r, bt, i32(o + 24) / 2f, i32(o + 28) / 2f)
                    }
                    if (path == null) fillAndStroke(t.build())
                }

                EMR_BEGINPATH -> { path = PathBuilder(); bracketPath = null }
                EMR_ENDPATH -> { bracketPath = path?.build(); path = null }
                EMR_CLOSEFIGURE -> path?.close()
                EMR_ABORTPATH -> { path = null; bracketPath = null }
                EMR_FILLPATH -> bracketPath?.let { fill(it) }.also { bracketPath = null }
                EMR_STROKEPATH -> bracketPath?.let { strokeOnly(it) }.also { bracketPath = null }
                EMR_STROKEANDFILLPATH -> bracketPath?.let { fillAndStroke(it) }.also { bracketPath = null }

                EMR_EXTTEXTOUTW, EMR_EXTTEXTOUTA -> text(o, wide = type == EMR_EXTTEXTOUTW)
                EMR_STRETCHDIBITS -> bitmap(o, x = i32(o + 24), y = i32(o + 28), w = i32(o + 72), h = i32(o + 76),
                    offBmi = i32(o + 48), cbBmi = i32(o + 52), offBits = i32(o + 56), cbBits = i32(o + 60))
                EMR_BITBLT, EMR_STRETCHBLT -> {
                    val x = i32(o + 24); val y = i32(o + 28); val w = i32(o + 32); val h = i32(o + 36)
                    val cbBmi = i32(o + 88)
                    if (cbBmi == 0) {
                        // No source bitmap: a pattern fill of the destination with the brush.
                        fill(PathBuilder().apply { rect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat()) }.build())
                    } else {
                        bitmap(o, x, y, w, h, offBmi = i32(o + 84), cbBmi = cbBmi, offBits = i32(o + 92), cbBits = i32(o + 96))
                    }
                }
            }
        }

        /** An XFORM: eM11, eM12, eM21, eM22, eDx, eDy. */
        private fun xform(o: Int) = Affine(f32(o), f32(o + 4), f32(o + 8), f32(o + 12), f32(o + 16), f32(o + 20))

        /** Points of a poly record: bounds (16), count (4), then 16- or 32-bit pairs. */
        private fun points(o: Int, small: Boolean): FloatArray {
            // The count is trusted only as far as the record holds that many points.
            val count = i32(o + 24).coerceIn(0, minOf((recordEnd - o - 28) / (if (small) 4 else 8), pointBudget).coerceAtLeast(0))
            pointBudget -= count
            val out = FloatArray(count * 2)
            var p = o + 28
            for (i in 0 until count) {
                out[2 * i] = if (small) i16(p) else i32(p).toFloat()
                out[2 * i + 1] = if (small) i16(p + 2) else i32(p + 4).toFloat()
                p += if (small) 4 else 8
            }
            return out
        }

        private fun select(handle: Int) {
            if (handle and 0x80000000.toInt() != 0) {
                when (handle and 0x7FFFFFFF) {
                    0 -> st.brush = WHITE_BRUSH
                    1 -> st.brush = Brush(0xFFC0C0C0.toInt(), false)
                    2 -> st.brush = Brush(0xFF808080.toInt(), false)
                    3 -> st.brush = Brush(0xFF404040.toInt(), false)
                    4 -> st.brush = Brush(0xFF000000.toInt(), false)
                    5 -> st.brush = null
                    6 -> st.pen = Pen(0xFFFFFFFF.toInt(), 0f, true, 0)
                    7 -> st.pen = BLACK_PEN
                    8 -> st.pen = NULL_PEN
                    in 10..17 -> st.font = DEFAULT_FONT
                }
                return
            }
            when (val obj = objects[handle]) {
                is Pen -> st.pen = obj
                is Brush -> st.brush = if (obj.hollow) null else obj
                is Font -> st.font = obj
            }
        }

        private fun font(o: Int): Font {
            val face = StringBuilder()
            for (i in 0 until 32) {
                val c = b.le16(o + 28 + 2 * i)
                if (c == 0) break
                face.append(c.toChar())
            }
            return Font(height = i32(o).toFloat(), bold = i32(o + 16) >= 600, italic = b[o + 20].toInt() != 0,
                escapement = i32(o + 8) / 10f, face = face.toString())
        }

        private fun fill(p: Shape.Path) {
            val brush = st.brush ?: return
            g.fill(transform().map(Shape.Path(p.ops, p.pts, evenOdd = !st.fillWinding)), brush.color)
        }

        private fun strokeOnly(p: Shape.Path) {
            val pen = st.pen
            if (pen.style and 0xF == PS_NULL) return
            val m = transform()
            val t = m.map(p)
            // A cosmetic pen is a device pixel wide, however the page is zoomed.
            val px = g.minStroke()
            val width = (if (pen.cosmetic || pen.width <= 0f) px else m.radius(pen.width)).coerceAtLeast(0.75f * px)
            val pattern = when (pen.style and 0xF) {
                PS_DASH -> floatArrayOf(width * 4, width * 2)
                PS_DOT -> floatArrayOf(width, width * 2)
                PS_DASHDOT, PS_DASHDOTDOT -> floatArrayOf(width * 4, width * 2, width, width * 2)
                else -> null
            }
            g.stroke(t, pen.color, width, roundJoin = true, roundCap = true, dash = pattern?.let { dashes(it, t) })
        }

        private fun fillAndStroke(p: Shape.Path) {
            fill(p)
            strokeOnly(p)
        }

        private fun text(o: Int, wide: Boolean) {
            val x = i32(o + 36).toFloat()
            val y = i32(o + 40).toFloat()
            val count = i32(o + 44)
            val strOff = i32(o + 48)
            if (count <= 0 || count > 10_000) return
            val raw = if (wide) CharArray(count) { b.le16(o + strOff + 2 * it).toChar() }.concatToString()
            else CharArray(count) { b.u8(o + strOff + it).toChar() }.concatToString()
            val font = st.font
            val m = transform()
            // Positive height is the cell height, negative the em height.
            val logical = if (font.height < 0) -font.height else font.height * 0.85f
            val size = m.radius(if (logical > 0f) logical else 12f)
            if (size < 0.5f) return
            // Per-character advances (offDx at +72), along the baseline.
            val offDx = i32(o + 72)
            val dx = if (offDx > 0 && o + offDx + 4L * count <= recordEnd) {
                val unit = hypot(m.a, m.b)
                FloatArray(count) { i32(o + offDx + 4 * it) * unit }
            } else null
            text(g, raw, font.face, size, font.bold, font.italic, st.textColor, st.textAlign, m.x(x, y), m.y(x, y), font.escapement, dx)
        }

        /** An embedded DIB: a BMP file is the DIB with a 14-byte file header in front. */
        private fun bitmap(o: Int, x: Int, y: Int, w: Int, h: Int, offBmi: Int, cbBmi: Int, offBits: Int, cbBits: Int) {
            if (cbBmi <= 0 || cbBits <= 0 || offBmi < 0 || offBits < 0) return
            // Both parts must lie inside the record that carries them.
            if (o.toLong() + offBmi + cbBmi > recordEnd || o.toLong() + offBits + cbBits > recordEnd) return
            val bmp = io.github.baeseungwon1010.officecanvas.base.LeBuffer(14 + cbBmi + cbBits)
            bmp.put('B'.code.toByte()).put('M'.code.toByte()).putInt(14 + cbBmi + cbBits).putInt(0).putInt(14 + cbBmi)
            bmp.put(b.copyOfRange(o + offBmi, o + offBmi + cbBmi)).put(b.copyOfRange(o + offBits, o + offBits + cbBits))
            val m = transform()
            picture(g, bmp.array(), m.x(x.toFloat(), y.toFloat()), m.y(x.toFloat(), y.toFloat()), m.x((x + w).toFloat(), (y + h).toFloat()), m.y((x + w).toFloat(), (y + h).toFloat()))
        }
    }

    private const val EMR_POLYBEZIER = 2
    private const val EMR_POLYGON = 3
    private const val EMR_POLYLINE = 4
    private const val EMR_POLYBEZIERTO = 5
    private const val EMR_POLYLINETO = 6
    private const val EMR_POLYPOLYLINE = 7
    private const val EMR_POLYPOLYGON = 8
    private const val EMR_SETWINDOWEXTEX = 9
    private const val EMR_SETWINDOWORGEX = 10
    private const val EMR_SETVIEWPORTEXTEX = 11
    private const val EMR_SETVIEWPORTORGEX = 12
    private const val EMR_EOF = 14
    private const val EMR_SETMAPMODE = 17
    private const val EMR_SETPOLYFILLMODE = 19
    private const val EMR_SETTEXTALIGN = 22
    private const val EMR_SETTEXTCOLOR = 24
    private const val EMR_MOVETOEX = 27
    private const val EMR_SAVEDC = 33
    private const val EMR_RESTOREDC = 34
    private const val EMR_SETWORLDTRANSFORM = 35
    private const val EMR_MODIFYWORLDTRANSFORM = 36
    private const val EMR_SELECTOBJECT = 37
    private const val EMR_CREATEPEN = 38
    private const val EMR_CREATEBRUSHINDIRECT = 39
    private const val EMR_DELETEOBJECT = 40
    private const val EMR_ELLIPSE = 42
    private const val EMR_RECTANGLE = 43
    private const val EMR_ROUNDRECT = 44
    private const val EMR_LINETO = 54
    private const val EMR_BEGINPATH = 59
    private const val EMR_ENDPATH = 60
    private const val EMR_CLOSEFIGURE = 61
    private const val EMR_FILLPATH = 62
    private const val EMR_STROKEANDFILLPATH = 63
    private const val EMR_STROKEPATH = 64
    private const val EMR_ABORTPATH = 68
    private const val EMR_BITBLT = 76
    private const val EMR_STRETCHBLT = 77
    private const val EMR_STRETCHDIBITS = 81
    private const val EMR_EXTCREATEFONTINDIRECTW = 82
    private const val EMR_EXTTEXTOUTA = 83
    private const val EMR_EXTTEXTOUTW = 84
    private const val EMR_POLYBEZIER16 = 85
    private const val EMR_POLYGON16 = 86
    private const val EMR_POLYLINE16 = 87
    private const val EMR_POLYBEZIERTO16 = 88
    private const val EMR_POLYLINETO16 = 89
    private const val EMR_POLYPOLYLINE16 = 90
    private const val EMR_POLYPOLYGON16 = 91
    private const val EMR_EXTCREATEPEN = 95

    private const val MM_TEXT = 1
    private const val MM_ISOTROPIC = 7
    private const val MM_ANISOTROPIC = 8
    private const val PS_DASH = 1
    private const val PS_DOT = 2
    private const val PS_DASHDOT = 3
    private const val PS_DASHDOTDOT = 4
    private const val PS_NULL = 5
    private const val PS_GEOMETRIC = 0x10000
    private const val BS_NULL = 1

    private val BLACK_PEN = Pen(0xFF000000.toInt(), 0f, true, 0)
    private val NULL_PEN = Pen(0, 0f, true, PS_NULL)
    private val WHITE_BRUSH = Brush(0xFFFFFFFF.toInt(), false)
    private val DEFAULT_FONT = Font(-12f, false, false, 0f, "")

    // ---- WMF ----

    private class WmfPen(val color: Int, val width: Float, val none: Boolean)
    private class WmfBrush(val color: Int, val none: Boolean)
    private class WmfFont(val height: Float, val bold: Boolean, val italic: Boolean, val face: String, val escapement: Float = 0f)

    private class WmfPlayer(
        private val b: ByteArray, private val g: Gfx,
        private val dstX: Float, private val dstY: Float, private val dstW: Float, private val dstH: Float,
        private var winOrgX: Float, private var winOrgY: Float, private var winExtX: Float, private var winExtY: Float
    ) {
        private val objects = HashMap<Int, Any>()
        private var pen = WmfPen(0xFF000000.toInt(), 0f, false)
        private var brush = WmfBrush(0xFFFFFFFF.toInt(), false)
        private var font = WmfFont(-12f, false, false, "Arial")
        private var textColor = 0xFF000000.toInt()
        private var textAlign = 0
        private var winding = false
        private var curX = 0f
        private var curY = 0f
        private var pointBudget = MAX_POINTS
        /** No slot below this is free, so a new object never rescans the table. */
        private var lowestFree = 0

        private fun sx() = dstW / winExtX
        private fun sy() = dstH / winExtY
        private fun mapX(x: Float) = dstX + (x - winOrgX) * sx()
        private fun mapY(y: Float) = dstY + (y - winOrgY) * sy()

        fun play() {
            var off = 22 + 18 // placeable header + standard WMF header
            var guard = MAX_RECORDS
            while (off + 6 <= b.size && guard-- > 0 && pointBudget > 0) {
                val words = b.le32(off)
                val fn = b.le16(off + 4)
                if (words < 3 || off + words * 2L > b.size) break
                if (fn == 0) break
                try {
                    record(fn, off + 6, off + words * 2)
                } catch (e: RuntimeException) {
                    // A malformed record costs that record, not the picture.
                }
                off += words * 2
            }
        }

        private fun i16(o: Int) = b.le16s(o).toFloat()
        private fun u16(o: Int) = b.le16(o)

        private fun add(obj: Any) {
            if (objects.size >= 65535) return // WMF object tables hold at most this many
            var i = lowestFree
            while (objects.containsKey(i)) i++
            objects[i] = obj
            lowestFree = i + 1
        }

        private fun record(fn: Int, p: Int, end: Int) {
            when (fn) {
                0x020B -> { winOrgY = i16(p); winOrgX = i16(p + 2) } // SetWindowOrg
                0x020C -> { // SetWindowExt
                    val y = i16(p); val x = i16(p + 2)
                    if (x != 0f && y != 0f) { winExtY = y; winExtX = x }
                }
                0x0209 -> textColor = rgb(b, p) // SetTextColor
                0x012E -> textAlign = u16(p) // SetTextAlign
                0x0106 -> winding = u16(p) == 2 // SetPolyFillMode
                0x02FC -> { // CreateBrushIndirect
                    val style = u16(p)
                    add(WmfBrush(rgb(b, p + 2), style == 1 || style == 5))
                }
                0x02FA -> { // CreatePenIndirect
                    val style = u16(p) and 0xF
                    add(WmfPen(rgb(b, p + 6), i16(p + 2), style == 5))
                }
                0x02FB -> { // CreateFontIndirect
                    val face = StringBuilder()
                    for (i in 0 until 32) { if (p + 18 + i >= end) break; val c = b.u8(p + 18 + i); if (c == 0) break; face.append(c.toChar()) }
                    add(WmfFont(i16(p), i16(p + 8) >= 600f, b[p + 10].toInt() != 0, face.toString(), i16(p + 4) / 10f))
                }
                // Objects drawn without: they still take their slot in the table, which later records number objects by.
                0x0142, 0x01F9, 0x00F7, 0x06FF -> add(Unit) // DibCreatePatternBrush, CreatePatternBrush, CreatePalette, CreateRegion
                0x012D -> when (val o = objects[u16(p)]) { // SelectObject
                    is WmfPen -> pen = o
                    is WmfBrush -> brush = o
                    is WmfFont -> font = o
                }
                0x01F0 -> { // DeleteObject
                    val k = u16(p)
                    objects.remove(k)
                    if (k < lowestFree) lowestFree = k
                }
                0x0214 -> { curY = i16(p); curX = i16(p + 2) } // MoveTo
                0x0213 -> { // LineTo
                    val y = i16(p); val x = i16(p + 2)
                    stroke(PathBuilder().apply { moveTo(mapX(curX), mapY(curY)); lineTo(mapX(x), mapY(y)) }.build())
                    curX = x; curY = y
                }
                0x0324, 0x0325 -> { // Polygon, Polyline
                    val n = minOf(u16(p), (end - p - 2) / 4)
                    val path = PathBuilder().also { poly(it, p + 2, n, close = fn == 0x0324) }.build(!winding)
                    if (fn == 0x0324) fillAndStroke(path) else stroke(path)
                }
                0x0538 -> { // PolyPolygon
                    val polys = minOf(u16(p), (end - p - 2) / 2)
                    var ptOff = p + 2 + polys * 2
                    val path = PathBuilder()
                    for (i in 0 until polys) {
                        val n = minOf(u16(p + 2 + i * 2), (end - ptOff) / 4)
                        if (n <= 0) break
                        poly(path, ptOff, n, close = true)
                        ptOff += n * 4
                    }
                    fillAndStroke(path.build(!winding))
                }
                0x041B -> rect(p).let { r -> fillAndStroke(PathBuilder().apply { rect(r[0], r[1], r[2], r[3]) }.build()) } // Rectangle
                0x0418 -> rect(p).let { r -> fillAndStroke(PathBuilder().apply { oval(r[0], r[1], r[2], r[3]) }.build()) } // Ellipse
                0x061C -> rect(p + 4).let { r -> // RoundRect
                    fillAndStroke(PathBuilder().apply { roundRect(r[0], r[1], r[2], r[3], i16(p + 2) * sx() / 2, i16(p) * sy() / 2) }.build())
                }
                0x0521 -> { // TextOut: len, string (even-padded), y, x
                    val len = u16(p)
                    val s = CharArray(len) { b.u8(p + 2 + it).toChar() }.concatToString()
                    val after = p + 2 + len + (len and 1)
                    text(s, i16(after), i16(after + 2), null)
                }
                0x0A32 -> { // ExtTextOut: y, x, len, options, [rect], string (even-padded), [dx: int16 per char]
                    val len = u16(p + 4)
                    val opts = u16(p + 6)
                    val strAt = p + 8 + if (opts and 0x6 != 0) 8 else 0
                    val s = CharArray(len) { b.u8(strAt + it).toChar() }.concatToString()
                    val dxAt = strAt + len + (len and 1)
                    val dx = if (dxAt + 2 * len <= end) FloatArray(len) { i16(dxAt + 2 * it) * abs(sx()) } else null
                    text(s, i16(p), i16(p + 2), dx)
                }
                0x0F43 -> dib(p + 22, end, i16(p + 14), i16(p + 16), i16(p + 18), i16(p + 20)) // StretchDIBits
                0x0B41 -> dib(p + 20, end, i16(p + 12), i16(p + 14), i16(p + 16), i16(p + 18)) // DibStretchBlt
            }
        }

        /** A rectangle record's bottom, right, top, left (from [p]) mapped: left, top, right, bottom. */
        private fun rect(p: Int): FloatArray {
            val x0 = mapX(i16(p + 6)); val y0 = mapY(i16(p + 4)); val x1 = mapX(i16(p + 2)); val y1 = mapY(i16(p))
            return floatArrayOf(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
        }

        private fun poly(path: PathBuilder, p: Int, n0: Int, close: Boolean) {
            val n = n0.coerceIn(0, pointBudget)
            pointBudget -= n
            for (i in 0 until n) {
                val x = mapX(i16(p + i * 4)); val y = mapY(i16(p + i * 4 + 2))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (close) path.close()
        }

        private fun stroke(path: Shape.Path) {
            if (pen.none) return
            g.stroke(path, pen.color, maxOf(g.minStroke(), pen.width * minOf(sx(), sy())), roundJoin = true)
        }

        private fun fillAndStroke(path: Shape.Path) {
            if (!brush.none) g.fill(path, brush.color)
            stroke(path)
        }

        private fun text(raw: String, y: Float, x: Float, dx: FloatArray?) {
            // Negative height is the em size; positive is the whole cell (em plus
            // internal leading), about 1.15 em for the usual Office faces.
            val logical = if (font.height < 0) -font.height else font.height / 1.15f
            val size = logical * abs(sy())
            if (size < 1f || raw.isEmpty()) return
            text(g, raw, font.face, size, font.bold, font.italic, textColor, textAlign, mapX(x), mapY(y), font.escapement, dx)
        }

        /** [at] is the DIB (BITMAPINFO + bits); the destination is in logical units. */
        private fun dib(at: Int, end: Int, h: Float, w: Float, y: Float, x: Float) {
            if (end <= at) return
            val bmp = MetaBytes.dibToBmp(b.copyOfRange(at, end)) ?: return
            picture(g, bmp, mapX(x), mapY(y), mapX(x + w), mapY(y + h))
        }
    }
}
