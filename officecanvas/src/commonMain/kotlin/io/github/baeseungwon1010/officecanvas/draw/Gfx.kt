package io.github.baeseungwon1010.officecanvas.draw

import io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement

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
 */
internal data class TextStyle(
    val office: OfficeFace?, val serif: Boolean, val size: Float, val bold: Boolean, val italic: Boolean,
    val underline: Boolean = false, val strike: Boolean = false, val scaleX: Float = 1f, val spacing: Float = 0f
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
    fun stroke(shape: Shape, argb: Int, width: Float)
    fun strokeRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int, width: Float) = stroke(Shape.Rect(left, top, right, bottom), argb, width)
    fun line(x0: Float, y0: Float, x1: Float, y1: Float, argb: Int, width: Float)
    fun text(text: String, x: Float, y: Float, style: TextStyle, argb: Int)

    /**
     * The picture [key] stands for (its bytes from [bytes], asked for only when needed), drawn
     * into [full] and clipped to [clip] (each left, top, right, bottom).
     */
    fun picture(key: Any?, bytes: () -> ByteArray?, full: FloatArray, clip: FloatArray)

    /** [eq] typeset to fit its box at [x], [y] ([w] x [h] units), [sizePx] its font size in units. */
    fun equation(eq: HwpxElement.Equation, x: Float, y: Float, w: Float, h: Float, sizePx: Float)
}
