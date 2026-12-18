package io.github.baeseungwon1010.officecanvas.util

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import io.github.baeseungwon1010.officecanvas.draw.Gfx
import io.github.baeseungwon1010.officecanvas.draw.Shape
import io.github.baeseungwon1010.officecanvas.draw.TextMeasure
import io.github.baeseungwon1010.officecanvas.draw.TextStyle
import io.github.baeseungwon1010.officecanvas.draw.forEachOp
import io.github.baeseungwon1010.officecanvas.metafile.Metafile
import io.github.baeseungwon1010.officecanvas.slide.OfficeFonts
import io.github.baeseungwon1010.officecanvas.slide.SlideRenderer

/** Text on Android: the bundled faces, or the system's serif and sans-serif. */
internal object AndroidText : TextMeasure {

    /** A paint set for [style] (text paints are cheap to make, but a page makes thousands). */
    fun paint(style: TextStyle): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or (if (style.hinted) 0 else Paint.LINEAR_TEXT_FLAG)).apply {
        textSize = style.size
        val face = typeface(style)
        typeface = face
        if (style.bold && face?.isBold != true) isFakeBoldText = true
        if (style.italic && face?.isItalic != true) textSkewX = -0.2f
        isUnderlineText = style.underline
        isStrikeThruText = style.strike
        textScaleX = style.scaleX
        letterSpacing = style.spacing
    }

    fun typeface(style: TextStyle): Typeface? {
        style.office?.let { office ->
            SlideRenderer.fonts?.typeface(OfficeFonts.Kind.valueOf(office.name), style.bold, style.italic)?.let { return it }
        }
        val flags = (if (style.bold) Typeface.BOLD else 0) or (if (style.italic) Typeface.ITALIC else 0)
        return Typeface.create(if (style.serif) Typeface.SERIF else Typeface.SANS_SERIF, flags)
    }

    private val measuring = HashMap<TextStyle, Paint>()

    private fun measuring(style: TextStyle): Paint = synchronized(measuring) {
        if (measuring.size > 256) measuring.clear()
        measuring.getOrPut(style) { paint(style) }
    }

    override fun measure(text: String, style: TextStyle): Float { val p = measuring(style); return synchronized(p) { p.measureText(text) } }
    override fun ascent(style: TextStyle): Float { val p = measuring(style); return synchronized(p) { p.fontMetrics.ascent } }
    override fun descent(style: TextStyle): Float { val p = measuring(style); return synchronized(p) { p.fontMetrics.descent } }
}

/**
 * The shared renderers' [Gfx] on an Android [Canvas], drawing exactly as the renderers drew
 * there themselves. Pictures are decoded for the size they land at and kept in [pictures].
 */
internal class CanvasGfx(private val canvas: Canvas, private val pictures: PictureCache?) : Gfx, TextMeasure by AndroidText {

    private val paints = HashMap<TextStyle, Paint>()

    override fun save() { canvas.save() }
    override fun restore() { canvas.restore() }
    override fun translate(dx: Float, dy: Float) = canvas.translate(dx, dy)
    override fun scale(sx: Float, sy: Float) = canvas.scale(sx, sy)
    override fun rotate(degrees: Float) = canvas.rotate(degrees)
    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) { canvas.clipRect(left, top, right, bottom) }
    override fun outside(left: Float, top: Float, right: Float, bottom: Float) = DeviceScale.outside(canvas, RectF(left, top, right, bottom))
    override fun pxPerUnit() = DeviceScale.pxPerUnit(canvas)
    override fun minStroke() = DeviceScale.minStroke(canvas)

    override fun fillRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int) =
        canvas.drawRect(left, top, right, bottom, Paint().apply { color = argb; style = Paint.Style.FILL })

    override fun fill(shape: Shape, argb: Int) =
        canvas.drawPath(path(shape), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb; style = Paint.Style.FILL })

    override fun stroke(shape: Shape, argb: Int, width: Float, roundJoin: Boolean, roundCap: Boolean, dash: FloatArray?) {
        val path = path(shape)
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb; style = Paint.Style.STROKE; strokeWidth = width
            if (roundJoin) strokeJoin = Paint.Join.ROUND
            if (roundCap) strokeCap = Paint.Cap.ROUND
            if (dash != null) pathEffect = DeviceScale.dashes(dash, DeviceScale.length(path))
        })
    }

    override fun strokeRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int, width: Float) =
        canvas.drawRect(left, top, right, bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb; style = Paint.Style.STROKE; strokeWidth = width })

    override fun line(x0: Float, y0: Float, x1: Float, y1: Float, argb: Int, width: Float) =
        canvas.drawLine(x0, y0, x1, y1, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb; style = Paint.Style.STROKE; strokeWidth = width })

    override fun text(text: String, x: Float, y: Float, style: TextStyle, argb: Int) {
        val paint = paints.getOrPut(style) { AndroidText.paint(style) }
        paint.color = argb
        canvas.drawText(text, x, y, paint)
    }

    override fun picture(key: Any?, bytes: () -> ByteArray?, full: FloatArray, clip: FloatArray) {
        val dst = RectF(full[0], full[1], full[2], full[3])
        // Decoded for its size on the device: zoomed in, sharper.
        val k = pxPerUnit()
        val cached = key?.let { pictures?.get(it, dst.width() * k, dst.height() * k) }
        var kept = cached != null
        val bitmap = cached ?: run {
            val data = bytes() ?: return
            // A metafile is drawn as what it is made of.
            if (Metafile.isMetafile(data)) { metafile(data, full, clip); return }
            val (decoded, largest) = SafeBitmaps.decodeSized(data, dst.width() * k, dst.height() * k) ?: return
            kept = key != null && pictures?.put(key, decoded, largest) == true
            decoded
        }
        canvas.save()
        try {
            canvas.clipRect(clip[0], clip[1], clip[2], clip[3])
            canvas.drawBitmap(bitmap, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } finally {
            canvas.restore()
            if (!kept) bitmap.recycle()
        }
    }

    private fun metafile(data: ByteArray, full: FloatArray, clip: FloatArray) {
        save()
        try {
            clipRect(clip[0], clip[1], clip[2], clip[3])
            Metafile.draw(this, data, full[0], full[1], full[2], full[3])
        } finally {
            restore()
        }
    }

    private fun path(shape: Shape): Path = Path().apply {
        when (shape) {
            is Shape.Rect -> addRect(RectF(shape.left, shape.top, shape.right, shape.bottom), Path.Direction.CW)
            is Shape.RoundRect -> addRoundRect(RectF(shape.left, shape.top, shape.right, shape.bottom), shape.radius, shape.radius, Path.Direction.CW)
            is Shape.Oval -> addOval(RectF(shape.left, shape.top, shape.right, shape.bottom), Path.Direction.CW)
            is Shape.Poly -> {
                for (i in shape.xs.indices) if (i == 0) moveTo(shape.xs[i], shape.ys[i]) else lineTo(shape.xs[i], shape.ys[i])
                if (shape.closed) close()
            }
            is Shape.Path -> {
                shape.forEachOp({ x, y -> moveTo(x, y) }, { x, y -> lineTo(x, y) }, { a, b, c, d, e, f -> cubicTo(a, b, c, d, e, f) }, { close() })
                fillType = if (shape.evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
            }
        }
    }
}
