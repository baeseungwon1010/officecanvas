package io.github.baeseungwon1010.officecanvas.draw

import io.github.baeseungwon1010.officecanvas.base.LruMap
import io.github.baeseungwon1010.officecanvas.pdf.GlyphSource
import io.github.baeseungwon1010.officecanvas.pdf.GlyphTrace
import io.github.baeseungwon1010.officecanvas.pdf.PdfWriter
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/**
 * Text in the browser, with the worker's OffscreenCanvas: Latin text in the common Office faces
 * or their metric clones where the system has them (the faces the Android build bundles),
 * everything else in the serif or sans-serif family the face name suggests, as on Android.
 *
 * Glyph outlines, which the browser doesn't give, are traced from the glyph drawn large
 * ([GlyphTrace]), so a PDF's text is the browser's own text, sharp at any zoom.
 */
internal object WebText : GlyphSource {

    private fun family(style: TextStyle): String = when (style.office) {
        OfficeFace.CALIBRI -> "Calibri, Carlito, sans-serif"
        OfficeFace.SANS -> "Arial, 'Liberation Sans', Helvetica, sans-serif"
        OfficeFace.SERIF -> "'Times New Roman', 'Liberation Serif', Times, serif"
        OfficeFace.MONO -> "'Courier New', 'Liberation Mono', Courier, monospace"
        null -> if (style.serif) "serif" else "sans-serif"
    }

    /** The CSS font [style] is set in at [px] pixels. */
    fun font(style: TextStyle, px: Int = PX): String =
        (if (style.italic) "italic " else "") + (if (style.bold) "bold " else "") + "${px}px " + family(style)

    /** Widths at [PX] by font and text: laying a document out measures the same words again and again. */
    private val widths = LruMap<String, Double>(50_000)

    override fun measure(text: String, style: TextStyle): Float {
        if (text.isEmpty()) return 0f
        val font = font(style, PX)
        val key = font + '\u0000' + text
        val w = widths[key] ?: jsMeasure(font, text).also { widths[key] = it }
        return (w / PX * style.size * style.scaleX + style.spacing * style.size * text.length).toFloat()
    }

    override fun ascent(style: TextStyle): Float = (-jsAscent(font(style, PX)) / PX * style.size).toFloat()
    override fun descent(style: TextStyle): Float = (jsDescent(font(style, PX)) / PX * style.size).toFloat()

    override fun face(style: TextStyle): Any = font(style, GLYPH_PX)

    @OptIn(UnsafeWasmMemoryApi::class)
    override fun outline(cp: Int, style: TextStyle, out: PdfWriter.Outline) {
        val text = if (cp > 0xFFFF) charArrayOf((0xD7C0 + (cp shr 10)).toChar(), (0xDC00 or (cp and 0x3FF)).toChar()).concatToString() else cp.toChar().toString()
        val n = jsGlyph(font(style, GLYPH_PX), text, GLYPH_PX / 10)
        if (n <= 0) return
        val w = jsGlyphW(); val h = jsGlyphH()
        val alpha = withScopedMemoryAllocator { a ->
            val p = a.allocate(n)
            jsGlyphAlpha(p.address.toInt())
            ByteArray(n) { (p + it).loadByte() }
        }
        GlyphTrace.trace(alpha, w, h, jsGlyphX(), jsGlyphY(), GLYPH_PX.toDouble(), out)
    }

    private const val PX = 100 // measured at 100 px and scaled, for exact fractional widths
    /** Glyphs are traced drawn this large: past 256 px browsers draw text as paths, with plain coverage at the edges. */
    private const val GLYPH_PX = 320
}

// (Setting a canvas's font parses it again each time, so it is set only when it changes.)
@JsFun("""(font, text) => {
    const m = globalThis.__ocMeasure || (globalThis.__ocMeasure = { c: new OffscreenCanvas(1, 1).getContext('2d'), font: '' });
    if (m.font !== font) { m.c.font = font; m.font = font; }
    return m.c.measureText(text).width;
}""")
private external fun jsMeasure(font: String, text: String): Double

@JsFun("""(font) => {
    const m = globalThis.__ocMeasure || (globalThis.__ocMeasure = { c: new OffscreenCanvas(1, 1).getContext('2d'), font: '' });
    if (m.font !== font) { m.c.font = font; m.font = font; }
    const t = m.c.measureText('Hg');
    return t.fontBoundingBoxAscent ?? t.actualBoundingBoxAscent;
}""")
private external fun jsAscent(font: String): Double

@JsFun("""(font) => {
    const m = globalThis.__ocMeasure || (globalThis.__ocMeasure = { c: new OffscreenCanvas(1, 1).getContext('2d'), font: '' });
    if (m.font !== font) { m.c.font = font; m.font = font; }
    const t = m.c.measureText('Hg');
    return t.fontBoundingBoxDescent ?? t.actualBoundingBoxDescent;
}""")
private external fun jsDescent(font: String): Double

// The glyph drawn in black over transparency in a box around its ink with [pad] to spare (synthetic
// bold and slant can reach past the box the browser gives); its coverage is then copied out.
@JsFun("""(font, text, pad) => {
    const g = globalThis.__ocGlyph || (globalThis.__ocGlyph = { cv: new OffscreenCanvas(64, 64) });
    let c = g.cv.getContext('2d', { willReadFrequently: true });
    c.font = font;
    const m = c.measureText(text);
    const l = Math.floor(-m.actualBoundingBoxLeft) - pad, r = Math.ceil(m.actualBoundingBoxRight) + pad;
    const a = Math.ceil(m.actualBoundingBoxAscent) + pad, d = Math.ceil(m.actualBoundingBoxDescent) + pad;
    const w = r - l, h = a + d;
    if (!(w > 2 * pad && h > 2 * pad) || w * h > 4e6) return 0;
    if (g.cv.width < w || g.cv.height < h) {
        g.cv.width = Math.max(g.cv.width, w); g.cv.height = Math.max(g.cv.height, h);
        c = g.cv.getContext('2d', { willReadFrequently: true }); c.font = font;
    }
    c.clearRect(0, 0, w, h);
    c.fillStyle = '#000';
    c.fillText(text, -l, a);
    g.img = c.getImageData(0, 0, w, h).data; g.w = w; g.h = h; g.x = -l; g.y = a;
    return w * h;
}""")
private external fun jsGlyph(font: String, text: String, pad: Int): Int
@JsFun("() => globalThis.__ocGlyph.w") private external fun jsGlyphW(): Int
@JsFun("() => globalThis.__ocGlyph.h") private external fun jsGlyphH(): Int
@JsFun("() => globalThis.__ocGlyph.x") private external fun jsGlyphX(): Double
@JsFun("() => globalThis.__ocGlyph.y") private external fun jsGlyphY(): Double
// (wasmExports is the module the generated loader holds, in whose scope this function is placed.)
@JsFun("""(addr) => {
    const g = globalThis.__ocGlyph, n = g.w * g.h, px = g.img;
    const dst = new Uint8Array(wasmExports.memory.buffer, addr, n);
    for (let i = 0; i < n; i++) dst[i] = px[i * 4 + 3];
    g.img = null;
}""")
private external fun jsGlyphAlpha(addr: Int)
