package io.github.baeseungwon1010.officecanvas.base

import io.github.baeseungwon1010.officecanvas.pdf.PdfShape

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

// Pictures aren't decoded or drawn in the browser yet: CMYK and masked JPEGs, and vector drawings, are left out.
internal actual fun decodeJpeg(data: ByteArray, maxPixels: Long): Pixels? = null
internal actual fun encodeJpeg(p: Pixels): ByteArray? = null
internal actual fun rasterize(shapes: List<PdfShape>, width: Int, height: Int, scale: Double, x0: Double, y0: Double): Pixels? = null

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
