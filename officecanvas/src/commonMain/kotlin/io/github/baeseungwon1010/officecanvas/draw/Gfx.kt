package io.github.baeseungwon1010.officecanvas.draw

/** The faces with Office's metrics that the library bundles (Liberation and Carlito). */
internal enum class OfficeFace {
    SANS, SERIF, MONO, CALIBRI;

    companion object {
        /** The bundled face that stands in for [family], or null for one none does (Hangul faces, symbols). */
        fun of(family: String?): OfficeFace? {
            val f = family?.lowercase()?.trim() ?: return SANS
            return when {
                listOf("courier", "consolas", "lucida console", "mono", "fixedsys", "terminal").any { it in f } -> MONO
                "calibri" in f -> CALIBRI
                listOf("times", "georgia", "garamond", "cambria", "book antiqua", "palatino", "century schoolbook").any { it in f } -> SERIF
                f == "serif" -> SERIF
                listOf("symbol", "wingdings", "webdings", "dingbats", "sorts", "comic", "script", "brush").any { it in f } -> null
                listOf("batang", "바탕", "myeongjo", "명조", "mincho", "gulim", "굴림", "dotum", "돋움", "malgun", "맑은", "gothic", "고딕", "nanum", "나눔").any { it in f } -> null
                else -> SANS
            }
        }
    }
}

/**
 * How a run of text is set: [office] when one of the bundled faces stands in for its font,
 * otherwise the platform's [serif] or sans-serif face; [size] in drawing units, [scaleX] its width
 * ratio and [spacing] the letter spacing in ems. A platform without a bold or italic face fakes it.
 * [hinted] text may be fitted to the pixel grid where the platform does that (small equations stay crisp).
 */
internal data class TextStyle(
    val office: OfficeFace?, val serif: Boolean, val size: Float, val bold: Boolean, val italic: Boolean,
    val underline: Boolean = false, val strike: Boolean = false, val scaleX: Float = 1f, val spacing: Float = 0f,
    val hinted: Boolean = false
)

/** Text measured as it will be drawn. */
internal interface TextMeasure {
    /** The advance of [text] in [style], width ratio and spacing included. */
    fun measure(text: String, style: TextStyle): Float
    /** The face's ascent above the baseline (negative, y down) and descent below it. */
    fun ascent(style: TextStyle): Float
    fun descent(style: TextStyle): Float
}

/** A closed outline (or, for [Poly] not [Poly.closed], an open one). */
internal sealed class Shape {
    class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) : Shape()
    class RoundRect(val left: Float, val top: Float, val right: Float, val bottom: Float, val radius: Float) : Shape()
    class Oval(val left: Float, val top: Float, val right: Float, val bottom: Float) : Shape()
    class Poly(val xs: FloatArray, val ys: FloatArray, val closed: Boolean) : Shape()

    /**
     * Outlines of lines and cubic curves: each of [ops] ([MOVE], [LINE], [CUBIC], [CLOSE]) takes its
     * points from [pts] in turn (x, y; three for a curve). Filled by the non-zero rule, or [evenOdd].
     */
    class Path(val ops: ByteArray, val pts: FloatArray, val evenOdd: Boolean = false) : Shape() {
        companion object {
            const val MOVE: Byte = 0
            const val LINE: Byte = 1
            const val CUBIC: Byte = 2
            const val CLOSE: Byte = 3
        }
    }
}

/** Builds a [Shape.Path]. */
internal class PathBuilder {
    private var ops = ByteArray(16); private var nOps = 0
    private var pts = FloatArray(32); private var nPts = 0
    val isEmpty get() = nOps == 0

    private fun op(o: Byte) { if (nOps == ops.size) ops = ops.copyOf(nOps * 2); ops[nOps++] = o }
    private fun pt(x: Float, y: Float) { if (nPts + 2 > pts.size) pts = pts.copyOf(maxOf(nPts * 2, 32)); pts[nPts++] = x; pts[nPts++] = y }

    fun moveTo(x: Float, y: Float) { op(Shape.Path.MOVE); pt(x, y) }
    fun lineTo(x: Float, y: Float) { op(Shape.Path.LINE); pt(x, y) }
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { op(Shape.Path.CUBIC); pt(x1, y1); pt(x2, y2); pt(x3, y3) }
    fun close() { if (nOps > 0) op(Shape.Path.CLOSE) }

    fun build(evenOdd: Boolean = false) = Shape.Path(ops.copyOf(nOps), pts.copyOf(nPts), evenOdd)
}

/** Each part of [path] in turn: [move], [line], [cubic] and [close] with its points. */
internal inline fun Shape.Path.forEachOp(move: (Float, Float) -> Unit, line: (Float, Float) -> Unit,
                                         cubic: (Float, Float, Float, Float, Float, Float) -> Unit, close: () -> Unit) {
    var p = 0
    for (o in ops) when (o) {
        Shape.Path.MOVE -> { move(pts[p], pts[p + 1]); p += 2 }
        Shape.Path.LINE -> { line(pts[p], pts[p + 1]); p += 2 }
        Shape.Path.CUBIC -> { cubic(pts[p], pts[p + 1], pts[p + 2], pts[p + 3], pts[p + 4], pts[p + 5]); p += 6 }
        else -> close()
    }
}

/**
 * What the shared renderers draw onto: a canvas whose units start as the platform's caller set
 * them (the page's reference pixels), with a matrix, a clip and the platform's text.
 */
internal interface Gfx : TextMeasure {
    fun save()
    fun restore()
    fun translate(dx: Float, dy: Float)
    fun scale(sx: Float, sy: Float)
    /** Turns what follows [degrees] clockwise (y down) about the origin. */
    fun rotate(degrees: Float)
    fun clipRect(left: Float, top: Float, right: Float, bottom: Float)

    /** True when nothing within these bounds can reach the clip. */
    fun outside(left: Float, top: Float, right: Float, bottom: Float): Boolean
    /** Device pixels per unit (what a picture is decoded for). */
    fun pxPerUnit(): Float
    /** The thinnest a line may be: a device pixel, in units. */
    fun minStroke(): Float = 1f / pxPerUnit()

    /** A rectangle filled edge to edge (no antialiasing): page, cell and text backgrounds. */
    fun fillRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int)
    fun fill(shape: Shape, argb: Int)
    /** [shape]'s outline [width] wide: mitered corners or [roundJoin], square ends or [roundCap], solid or in [dash] lengths (on, off...). */
    fun stroke(shape: Shape, argb: Int, width: Float, roundJoin: Boolean = false, roundCap: Boolean = false, dash: FloatArray? = null)
    fun strokeRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int, width: Float) = stroke(Shape.Rect(left, top, right, bottom), argb, width)
    fun line(x0: Float, y0: Float, x1: Float, y1: Float, argb: Int, width: Float)
    fun text(text: String, x: Float, y: Float, style: TextStyle, argb: Int)

    /**
     * The picture [key] stands for (its bytes from [bytes], asked for only when needed), drawn
     * into [full] and clipped to [clip] (each left, top, right, bottom).
     */
    fun picture(key: Any?, bytes: () -> ByteArray?, full: FloatArray, clip: FloatArray)
}
