package io.github.baeseungwon1010.officecanvas.draw

import io.github.baeseungwon1010.officecanvas.base.Bmp
import io.github.baeseungwon1010.officecanvas.base.Pixels
import io.github.baeseungwon1010.officecanvas.base.Png
import io.github.baeseungwon1010.officecanvas.base.decodeJpeg
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/**
 * A [Gfx] drawing into a [width] x [height] OffscreenCanvas of the worker, with the browser's text
 * ([WebText]); [pixels] reads what was drawn. For pictures of what has no other form in the
 * browser (equations, when Word and Hangul documents are converted).
 */
internal class WebCanvasGfx private constructor(private val c: JsAny, val width: Int, val height: Int) : Gfx, TextMeasure by WebText {

    // The matrix (a scale and an offset) and the clip, in canvas pixels, kept here to answer [outside].
    private var sx = 1.0; private var sy = 1.0; private var tx = 0.0; private var ty = 0.0
    private var clip = doubleArrayOf(0.0, 0.0, width.toDouble(), height.toDouble())
    private val stack = ArrayList<DoubleArray>()

    override fun save() { stack += doubleArrayOf(sx, sy, tx, ty) + clip; cSave(c) }
    override fun restore() {
        val s = stack.removeLastOrNull() ?: return
        sx = s[0]; sy = s[1]; tx = s[2]; ty = s[3]; clip = s.copyOfRange(4, 8)
        cRestore(c)
    }
    override fun translate(dx: Float, dy: Float) { tx += dx * sx; ty += dy * sy; cTranslate(c, dx.toDouble(), dy.toDouble()) }
    override fun scale(sx: Float, sy: Float) { this.sx *= sx; this.sy *= sy; cScale(c, sx.toDouble(), sy.toDouble()) }

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) {
        cClip(c, left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
        clip = doubleArrayOf(maxOf(clip[0], tx + minOf(left, right) * sx), maxOf(clip[1], ty + minOf(top, bottom) * sy),
            minOf(clip[2], tx + maxOf(left, right) * sx), minOf(clip[3], ty + maxOf(top, bottom) * sy))
    }

    override fun outside(left: Float, top: Float, right: Float, bottom: Float): Boolean =
        tx + maxOf(left, right) * sx < clip[0] || tx + minOf(left, right) * sx > clip[2] ||
            ty + maxOf(top, bottom) * sy < clip[1] || ty + minOf(top, bottom) * sy > clip[3]

    override fun pxPerUnit() = sx.toFloat()

    override fun fillRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int) =
        cFillRect(c, left.toDouble(), top.toDouble(), (right - left).toDouble(), (bottom - top).toDouble(), css(argb))

    override fun fill(shape: Shape, argb: Int) { path(shape); cFill(c, css(argb)) }

    override fun stroke(shape: Shape, argb: Int, width: Float, roundJoin: Boolean) { path(shape); cStroke(c, css(argb), width.toDouble(), roundJoin) }

    override fun line(x0: Float, y0: Float, x1: Float, y1: Float, argb: Int, width: Float) {
        cBegin(c); cMove(c, x0.toDouble(), y0.toDouble()); cLine(c, x1.toDouble(), y1.toDouble())
        cStroke(c, css(argb), width.toDouble(), false)
    }

    override fun text(text: String, x: Float, y: Float, style: TextStyle, argb: Int) {
        if (text.isEmpty()) return
        cText(c, text, x.toDouble(), y.toDouble(), WebText.font(style, 100), style.size.toDouble(), style.scaleX.toDouble(), (style.spacing * style.size).toDouble(), css(argb))
        if (style.underline || style.strike) {
            val w = measure(text, style); val thick = style.size / 18f
            if (style.underline) fillRect(x, y + style.size / 9f, x + w, y + style.size / 9f + thick, argb)
            if (style.strike) fillRect(x, y - style.size * 0.28f - thick / 2, x + w, y - style.size * 0.28f + thick / 2, argb)
        }
    }

    @OptIn(UnsafeWasmMemoryApi::class)
    override fun picture(key: Any?, bytes: () -> ByteArray?, full: FloatArray, clip: FloatArray) {
        val data = bytes() ?: return
        val max = (((full[2] - full[0]) * sx) * ((full[3] - full[1]) * sy) * 4).toLong().coerceIn(1L, 16_000_000L)
        val px: Pixels = when {
            data.size > 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() -> decodeJpeg(data, max)
            Png.isPng(data) -> Png.decode(data, max)
            Bmp.isBmp(data) -> Bmp.decode(data, max)
            Bmp.isGif(data) -> Bmp.decodeGif(data, max)
            else -> null
        } ?: return
        withScopedMemoryAllocator { a ->
            val p = a.allocate(px.argb.size * 4)
            for (i in px.argb.indices) (p + i * 4).storeInt(px.argb[i])
            cImage(c, p.address.toInt(), px.width, px.height, full[0].toDouble(), full[1].toDouble(), (full[2] - full[0]).toDouble(), (full[3] - full[1]).toDouble(),
                clip[0].toDouble(), clip[1].toDouble(), (clip[2] - clip[0]).toDouble(), (clip[3] - clip[1]).toDouble())
        }
    }

    /** What was drawn, ARGB (not premultiplied). */
    @OptIn(UnsafeWasmMemoryApi::class)
    fun pixels(): Pixels = withScopedMemoryAllocator { a ->
        val p = a.allocate(width * height * 4)
        cPixels(c, width, height, p.address.toInt())
        // Four bytes at a time, little-endian: R, G, B, A from the low byte up.
        Pixels(width, height, IntArray(width * height) { i -> (p + i * 4).loadInt().let { abgr -> (abgr and 0xFF00FF00.toInt()) or ((abgr and 0xFF) shl 16) or ((abgr ushr 16) and 0xFF) } })
    }

    private fun path(shape: Shape) {
        cBegin(c)
        when (shape) {
            is Shape.Rect -> cRect(c, shape.left.toDouble(), shape.top.toDouble(), (shape.right - shape.left).toDouble(), (shape.bottom - shape.top).toDouble())
            is Shape.RoundRect -> cRound(c, minOf(shape.left, shape.right).toDouble(), minOf(shape.top, shape.bottom).toDouble(),
                kotlin.math.abs(shape.right - shape.left).toDouble(), kotlin.math.abs(shape.bottom - shape.top).toDouble(), shape.radius.toDouble())
            is Shape.Oval -> cOval(c, ((shape.left + shape.right) / 2).toDouble(), ((shape.top + shape.bottom) / 2).toDouble(),
                kotlin.math.abs(shape.right - shape.left) / 2.0, kotlin.math.abs(shape.bottom - shape.top) / 2.0)
            is Shape.Poly -> {
                for (i in shape.xs.indices) if (i == 0) cMove(c, shape.xs[i].toDouble(), shape.ys[i].toDouble()) else cLine(c, shape.xs[i].toDouble(), shape.ys[i].toDouble())
                if (shape.closed) cClose(c)
            }
        }
    }

    companion object {
        /** A transparent [width] x [height] canvas, or null where the browser has none (or the size is unreasonable). */
        fun create(width: Int, height: Int): WebCanvasGfx? {
            if (width < 1 || height < 1 || width.toLong() * height > 16_000_000L) return null
            return cCreate(width, height)?.let { WebCanvasGfx(it, width, height) }
        }

        private fun css(argb: Int) = "rgba(${(argb shr 16) and 0xFF},${(argb shr 8) and 0xFF},${argb and 0xFF},${(argb ushr 24) / 255.0})"
    }
}

@JsFun("(w, h) => { if (typeof OffscreenCanvas === 'undefined') return null; return new OffscreenCanvas(w, h).getContext('2d', { willReadFrequently: true }); }")
private external fun cCreate(w: Int, h: Int): JsAny?
@JsFun("(c) => c.save()") private external fun cSave(c: JsAny)
@JsFun("(c) => c.restore()") private external fun cRestore(c: JsAny)
@JsFun("(c, x, y) => c.translate(x, y)") private external fun cTranslate(c: JsAny, x: Double, y: Double)
@JsFun("(c, x, y) => c.scale(x, y)") private external fun cScale(c: JsAny, x: Double, y: Double)
@JsFun("(c, l, t, r, b) => { const p = new Path2D(); p.rect(Math.min(l, r), Math.min(t, b), Math.abs(r - l), Math.abs(b - t)); c.clip(p); }")
private external fun cClip(c: JsAny, l: Double, t: Double, r: Double, b: Double)
@JsFun("(c, x, y, w, h, color) => { c.fillStyle = color; c.fillRect(x, y, w, h); }")
private external fun cFillRect(c: JsAny, x: Double, y: Double, w: Double, h: Double, color: String)
@JsFun("(c) => c.beginPath()") private external fun cBegin(c: JsAny)
@JsFun("(c, x, y) => c.moveTo(x, y)") private external fun cMove(c: JsAny, x: Double, y: Double)
@JsFun("(c, x, y) => c.lineTo(x, y)") private external fun cLine(c: JsAny, x: Double, y: Double)
@JsFun("(c) => c.closePath()") private external fun cClose(c: JsAny)
@JsFun("(c, x, y, w, h) => c.rect(x, y, w, h)") private external fun cRect(c: JsAny, x: Double, y: Double, w: Double, h: Double)
@JsFun("(c, x, y, w, h, r) => c.roundRect ? c.roundRect(x, y, w, h, r) : c.rect(x, y, w, h)")
private external fun cRound(c: JsAny, x: Double, y: Double, w: Double, h: Double, r: Double)
@JsFun("(c, x, y, rx, ry) => c.ellipse(x, y, rx, ry, 0, 0, 2 * Math.PI)")
private external fun cOval(c: JsAny, x: Double, y: Double, rx: Double, ry: Double)
@JsFun("(c, color) => { c.fillStyle = color; c.fill(); }") private external fun cFill(c: JsAny, color: String)
@JsFun("(c, color, w, round) => { c.strokeStyle = color; c.lineWidth = w; c.lineJoin = round ? 'round' : 'miter'; c.lineCap = 'butt'; c.stroke(); }")
private external fun cStroke(c: JsAny, color: String, width: Double, round: Boolean)
// Text set as WebText measures it: the font at 100 px scaled to the size, the width ratio and the letter spacing applied.
@JsFun("""(c, text, x, y, font, size, sx, spacing, color) => {
    c.save();
    c.translate(x, y); c.scale(size / 100 * sx, size / 100);
    c.font = font;
    if ('letterSpacing' in c) c.letterSpacing = (spacing * 100 / size / sx) + 'px';
    c.fillStyle = color;
    c.fillText(text, 0, 0);
    c.restore();
}""")
private external fun cText(c: JsAny, text: String, x: Double, y: Double, font: String, size: Double, scaleX: Double, spacing: Double, color: String)
// (wasmExports is the module the generated loader holds, in whose scope these functions are placed.)
@JsFun("""(c, addr, w, h, x, y, dw, dh, cx, cy, cw, ch) => {
    const src = new Uint8Array(wasmExports.memory.buffer, addr, w * h * 4), img = new ImageData(w, h), d = img.data;
    for (let i = 0; i < w * h * 4; i += 4) { d[i] = src[i + 2]; d[i + 1] = src[i + 1]; d[i + 2] = src[i]; d[i + 3] = src[i + 3]; }
    const t = new OffscreenCanvas(w, h); t.getContext('2d').putImageData(img, 0, 0);
    c.save(); const p = new Path2D(); p.rect(cx, cy, cw, ch); c.clip(p);
    c.imageSmoothingQuality = 'high'; c.drawImage(t, x, y, dw, dh); c.restore();
}""")
private external fun cImage(c: JsAny, addr: Int, w: Int, h: Int, x: Double, y: Double, dw: Double, dh: Double, cx: Double, cy: Double, cw: Double, ch: Double)
@JsFun("(c, w, h, addr) => { new Uint8Array(wasmExports.memory.buffer, addr, w * h * 4).set(c.getImageData(0, 0, w, h).data); }")
private external fun cPixels(c: JsAny, w: Int, h: Int, addr: Int)
