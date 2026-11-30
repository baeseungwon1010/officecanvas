package io.github.baeseungwon1010.officecanvas.base

import io.github.baeseungwon1010.officecanvas.pdf.PdfShape
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

internal actual fun tempStore(): TempStore = MemoryStore()

/** In memory: a page has no files. */
private class MemoryStore : TempStore {
    private val bytes = ByteBuilder(1 shl 16)
    override val sink: ByteSink = bytes
    override val size: Long get() = bytes.size.toLong()
    override fun copyTo(to: (ByteArray, Int) -> Unit) {
        val a = bytes.array()
        var off = 0
        val piece = ByteArray(1 shl 16)
        while (off < bytes.size) {
            val n = minOf(piece.size, bytes.size - off)
            a.copyInto(piece, 0, off, off + n)
            to(piece, n)
            off += n
        }
    }
    override fun delete() = bytes.reset()
}

// The browser's TextDecoder knows the legacy encodings (WHATWG names; Java's are mapped to them).
@JsFun("(label) => { try { return new TextDecoder(label); } catch (e) { return null; } }")
private external fun newDecoder(label: String): JsAny?
@JsFun("(n) => new Uint8Array(n)")
private external fun newBytes(n: Int): JsAny
@JsFun("(a, i, v) => { a[i] = v; }")
private external fun setByte(a: JsAny, i: Int, v: Int)
@JsFun("(d, a) => { try { return d.decode(a); } catch (e) { return null; } }")
private external fun decodeWith(d: JsAny, a: JsAny): String?
@JsFun("(s) => s.normalize('NFKC')")
private external fun normalizeKc(s: String): String

private val WHATWG = mapOf(
    "x-windows-949" to "euc-kr", "ms949" to "euc-kr", "windows-949" to "euc-kr", "cp949" to "euc-kr",
    "windows-31j" to "shift_jis", "ms932" to "shift_jis", "x-sjis" to "shift_jis",
    "big5-hkscs" to "big5", "x-ms950-hkscs" to "big5", "gb2312" to "gbk"
)

private val decoders = HashMap<String, JsAny?>()
private fun decoder(charset: String): JsAny? {
    val name = charset.lowercase()
    return decoders.getOrPut(name) { newDecoder(WHATWG[name] ?: name) }
}

internal actual fun decodeText(b: ByteArray, off: Int, len: Int, charset: String): String? = when (charset.lowercase()) {
    "utf-8" -> b.decodeToString(off, off + len)
    "utf-16be" -> utf16be(b, off, len)
    "iso-8859-1", "us-ascii" -> latin1(b, off, len)
    else -> decoder(charset)?.let { d ->
        val a = newBytes(len)
        for (i in 0 until len) setByte(a, i, b[off + i].toInt() and 0xFF)
        decodeWith(d, a)
    }
}

internal actual fun knowsCharset(charset: String): Boolean = when (charset.lowercase()) {
    "utf-8", "utf-16be", "iso-8859-1", "us-ascii" -> true
    else -> decoder(charset) != null
}

internal actual fun nfkc(s: String): String = normalizeKc(s)

internal actual fun bidiClass(cp: Int): BidiClass = when {
    cp in 0x0590..0x05FF || cp in 0x07C0..0x085F || cp in 0xFB1D..0xFB4F || cp in 0x10800..0x10FFF || cp in 0x1E800..0x1EDFF -> BidiClass.R
    cp in 0x0600..0x07BF || cp in 0x0860..0x08FF || cp in 0xFB50..0xFDCF || cp in 0xFDF0..0xFDFF || cp in 0xFE70..0xFEFF || cp in 0x1EE00..0x1EEFF ->
        if (cp in 0x0660..0x0669 || cp in 0x06F0..0x06F9 || cp in 0x064B..0x065F || cp == 0x0670) BidiClass.OTHER else BidiClass.AL
    cp >= 0x10000 -> BidiClass.L
    else -> {
        val c = cp.toChar()
        if (c.isLetter() || c.category == CharCategory.COMBINING_SPACING_MARK || c.category == CharCategory.LETTER_NUMBER) BidiClass.L else BidiClass.OTHER
    }
}

/**
 * Levels for right-to-left text, simplified: right-to-left letters at an odd level, everything else
 * at the paragraph's (left-to-right letters and digits one higher in a right-to-left paragraph).
 * (Not the whole bidirectional algorithm: right-to-left text isn't among what the web build is for yet.)
 */
internal actual fun bidiLevels(text: String, rtlBase: Boolean): ByteArray {
    val base = if (rtlBase) 1 else 0
    val out = ByteArray(text.length)
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val level = when (bidiClass(cp)) {
            BidiClass.R, BidiClass.AL -> 1
            BidiClass.L -> if (base == 1) 2 else 0
            BidiClass.OTHER -> if (base == 1 && cp < 0x10000 && cp.toChar().isDigit()) 2 else base
        }
        for (k in 0 until charCount(cp)) if (i + k < out.size) out[i + k] = level.toByte()
        i += charCount(cp)
    }
    return out
}

// The browser decodes JPEGs only asynchronously, so they are decoded here (base/Jpeg); there is no
// encoder, and a CMYK JPEG made RGB is written as PNG instead.
internal actual fun decodeJpeg(data: ByteArray, maxPixels: Long): Pixels? = Jpeg.decode(data, maxPixels)
internal actual fun encodeJpeg(p: Pixels): ByteArray? = null
// Vector art is drawn with the worker's OffscreenCanvas, the way Android draws it with its Canvas.
@JsFun("""(w, h, s, x0, y0) => {
    if (typeof OffscreenCanvas === 'undefined') return null;
    const c = new OffscreenCanvas(w, h).getContext('2d');
    if (!c) return null;
    c.setTransform(s, 0, 0, s, -x0 * s, -y0 * s);
    return c;
}""")
private external fun artCanvas(w: Int, h: Int, scale: Double, x0: Double, y0: Double): JsAny?
@JsFun("(c) => c.beginPath()") private external fun artBegin(c: JsAny)
@JsFun("(c, x, y) => c.moveTo(x, y)") private external fun artMove(c: JsAny, x: Double, y: Double)
@JsFun("(c, x, y) => c.lineTo(x, y)") private external fun artLine(c: JsAny, x: Double, y: Double)
@JsFun("(c, a, b, d, e, x, y) => c.bezierCurveTo(a, b, d, e, x, y)")
private external fun artCurve(c: JsAny, x1: Double, y1: Double, x2: Double, y2: Double, x: Double, y: Double)
@JsFun("(c) => c.closePath()") private external fun artClose(c: JsAny)
@JsFun("(c, x, y, w, h) => c.rect(x, y, w, h)") private external fun artRect(c: JsAny, x: Double, y: Double, w: Double, h: Double)
@JsFun("(c, x0, y0, x1, y1) => { c.save(); const p = new Path2D(); p.rect(x0, y0, x1 - x0, y1 - y0); c.clip(p); }")
private external fun artClip(c: JsAny, x0: Double, y0: Double, x1: Double, y1: Double)
@JsFun("(c) => c.save()") private external fun artSave(c: JsAny)
@JsFun("(c) => c.restore()") private external fun artRestore(c: JsAny)
@JsFun("(c, color, evenOdd) => { c.fillStyle = color; c.fill(evenOdd ? 'evenodd' : 'nonzero'); }")
private external fun artFill(c: JsAny, color: String, evenOdd: Boolean)
@JsFun("(c, color, w) => { c.strokeStyle = color; c.lineWidth = w; c.stroke(); }")
private external fun artStroke(c: JsAny, color: String, width: Double)
// The pixels copied at once into the module's memory at [addr] (a call per pixel took longer than the drawing).
// (wasmExports is the module the generated loader holds, in whose scope this function is placed.)
@JsFun("(c, w, h, addr) => { new Uint8Array(wasmExports.memory.buffer, addr, w * h * 4).set(c.getImageData(0, 0, w, h).data); }")
private external fun artPixels(c: JsAny, w: Int, h: Int, addr: Int)

private fun cssColor(rgb: Int, alpha: Double): String =
    "rgba(${(rgb shr 16) and 0xFF},${(rgb shr 8) and 0xFF},${rgb and 0xFF},${(alpha * 255).toInt().coerceIn(0, 255) / 255.0})"

internal actual fun rasterize(shapes: List<PdfShape>, width: Int, height: Int, scale: Double, x0: Double, y0: Double): Pixels? = try {
    val c = artCanvas(width, height, scale, x0, y0)
    if (c == null) null else {
        for (s in shapes) {
            val clip = s.clip
            if (clip != null) artClip(c, clip[0], clip[1], clip[2], clip[3]) else artSave(c)
            artBegin(c)
            for (sp in s.subpaths) {
                if (sp.isEmpty()) continue
                artMove(c, sp[0][0], sp[0][1])
                for (k in 1 until sp.size) {
                    val p = sp[k]
                    if (p.size >= 6) artCurve(c, p[2], p[3], p[4], p[5], p[0], p[1]) else artLine(c, p[0], p[1])
                }
                if (sp.size > 2 && kotlin.math.abs(sp.last()[0] - sp[0][0]) < 0.01 && kotlin.math.abs(sp.last()[1] - sp[0][1]) < 0.01) artClose(c)
            }
            for (r in s.rects) artRect(c, r[0], r[1], r[2], r[3])
            s.fill?.let { artFill(c, cssColor(it, s.fillAlpha), s.evenOdd) }
            s.stroke?.let { artStroke(c, cssColor(it, s.strokeAlpha), s.lineWidth) }
            artRestore(c)
        }
        Pixels(width, height, readPixels(c, width, height))
    }
} catch (e: Exception) { null } catch (e: kotlin.OutOfMemoryError) { null }

/** The canvas's RGBA pixels as ARGB. */
@OptIn(UnsafeWasmMemoryApi::class)
private fun readPixels(c: JsAny, width: Int, height: Int): IntArray = withScopedMemoryAllocator { a ->
    val p = a.allocate(width * height * 4)
    artPixels(c, width, height, p.address.toInt())
    // Read four bytes at a time, little-endian: R, G, B, A from the low byte up.
    IntArray(width * height) { i -> (p + i * 4).loadInt().let { abgr -> (abgr and 0xFF00FF00.toInt()) or ((abgr and 0xFF) shl 16) or ((abgr ushr 16) and 0xFF) } }
}

// The Word file is laid out in memory, as everything is here, with text measured by the browser.
internal actual fun docxPageTexts(write: (ByteSink) -> Unit): List<List<String>>? = try {
    if (!canMeasure()) null else {
        val out = ByteBuilder(1 shl 16)
        write(out)
        val doc = io.github.baeseungwon1010.officecanvas.docx.DocxParser.parse(ZipArchive(ArraySource(out.toByteArray())))
        try {
            doc.pages.map { io.github.baeseungwon1010.officecanvas.hwpx.pageTexts(it.elements) }
        } finally {
            doc.resources?.close()
        }
    }
} catch (e: Exception) {
    null
} catch (e: kotlin.OutOfMemoryError) {
    null
}

@JsFun("() => typeof OffscreenCanvas !== 'undefined'")
private external fun canMeasure(): Boolean

actual typealias OutOfMemoryError = kotlin.OutOfMemoryError

internal actual fun <T> locked(lock: Any, block: () -> T): T = block()

@JsFun("(x, d) => x.toFixed(d)")
private external fun jsFixed(x: Double, d: Int): String

@JsFun("(x, d) => x.toExponential(d)")
private external fun jsExponential(x: Double, d: Int): String

internal actual fun formatFixed(x: Double, decimals: Int, grouped: Boolean): String {
    if (!x.isFinite()) return if (x.isNaN()) "NaN" else if (x > 0) "Infinity" else "-Infinity"
    val s = if (kotlin.math.abs(x) >= 1e21) x.toLong().toString() + (if (decimals > 0) "." + "0".repeat(decimals) else "") else jsFixed(x, decimals)
    if (!grouped) return s
    val neg = s.startsWith("-")
    val body = if (neg) s.substring(1) else s
    val int = body.substringBefore('.')
    val frac = body.substring(int.length)
    val g = StringBuilder()
    for ((k, c) in int.withIndex()) { if (k > 0 && (int.length - k) % 3 == 0) g.append(','); g.append(c) }
    return (if (neg) "-" else "") + g + frac
}

internal actual fun formatSignificant(x: Double, digits: Int): String {
    if (!x.isFinite()) return if (x.isNaN()) "NaN" else if (x > 0) "Infinity" else "-Infinity"
    if (x == 0.0) return "0." + "0".repeat(digits - 1)
    // Java: scientific when the rounded value is below 10^-4 or at least 10^digits.
    val e = jsExponential(x, digits - 1)
    val exp = e.substringAfter('e').toInt()
    if (exp < -4 || exp >= digits) {
        val mant = e.substringBefore('e')
        val sign = if (exp < 0) "-" else "+"
        val a = kotlin.math.abs(exp)
        return mant + "e" + sign + (if (a < 10) "0$a" else "$a")
    }
    return jsFixed(x, digits - 1 - exp)
}

private var serial = 0L

internal actual fun nextSerial(): Long = ++serial

internal actual class PerThread<T> actual constructor(private val initial: () -> T) {
    private var value: Any? = NONE
    @Suppress("UNCHECKED_CAST")
    actual fun get(): T { if (value === NONE) value = initial(); return value as T }
    actual fun set(value: T) { this.value = value }
    actual fun remove() { value = NONE }
    private object NONE
}
