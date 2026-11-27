package io.github.baeseungwon1010.officecanvas.base

internal fun CharSequence.codePointAt(i: Int): Int {
    val c = this[i]
    if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) return 0x10000 + ((c.code - 0xD800) shl 10) + (this[i + 1].code - 0xDC00)
    return c.code
}

internal fun CharSequence.codePointBefore(i: Int): Int {
    val c = this[i - 1]
    if (c.isLowSurrogate() && i >= 2 && this[i - 2].isHighSurrogate()) return 0x10000 + ((this[i - 2].code - 0xD800) shl 10) + (c.code - 0xDC00)
    return c.code
}

internal fun charCount(cp: Int) = if (cp >= 0x10000) 2 else 1

internal fun StringBuilder.appendCodePoint(cp: Int): StringBuilder {
    if (cp < 0x10000) append(cp.toChar())
    else { append((0xD800 + ((cp - 0x10000) shr 10)).toChar()); append((0xDC00 + ((cp - 0x10000) and 0x3FF)).toChar()) }
    return this
}

internal fun codePointString(cp: Int): String = StringBuilder(2).appendCodePoint(cp).toString()

/** Chinese characters, hiragana or katakana (Unicode scripts Han, Hiragana, Katakana), which lines join without a space. */
internal fun isHanOrKana(cp: Int): Boolean = when (cp) {
    in 0x2E80..0x2E99, in 0x2E9B..0x2EF3, in 0x2F00..0x2FD5, 0x3005, 0x3007, in 0x3021..0x3029, in 0x3038..0x303B,
    in 0x3400..0x4DBF, in 0x4E00..0x9FFF, in 0xF900..0xFA6D, in 0xFA70..0xFAD9, in 0x20000..0x323AF -> true // Han
    in 0x3041..0x3096, in 0x309D..0x309F -> true // Hiragana
    in 0x30A1..0x30FA, in 0x30FD..0x30FF, in 0x31F0..0x31FF, in 0x32D0..0x32FE, in 0x3300..0x3357, in 0xFF66..0xFF6F, in 0xFF71..0xFF9D -> true // Katakana
    else -> false
}

internal fun hex2(b: Int): String = HEX[b ushr 4 and 0xF].toString() + HEX[b and 0xF]
internal fun hex6(c: Int): String = hex2(c ushr 16 and 0xFF) + hex2(c ushr 8 and 0xFF) + hex2(c and 0xFF)
internal fun hex4(v: Int): String = hex2(v ushr 8 and 0xFF) + hex2(v and 0xFF)
private const val HEX = "0123456789ABCDEF"

/** Java's Math.round: half up, to Long for a Double. */
internal fun roundHalfUp(x: Double): Long = kotlin.math.floor(x + 0.5).toLong()
/** Java's Math.round: half up, to Int for a Float. */
internal fun roundHalfUp(x: Float): Int = kotlin.math.floor(x + 0.5f).toInt()

/** Bytes as ISO 8859-1 text (each byte one char). */
internal fun latin1(b: ByteArray, off: Int = 0, len: Int = b.size - off): String {
    val c = CharArray(len) { (b[off + it].toInt() and 0xFF).toChar() }
    return c.concatToString()
}

/** Text as ISO 8859-1 / ASCII bytes (each char's low byte). */
internal fun String.latin1Bytes(): ByteArray = ByteArray(length) { this[it].code.toByte() }

/** UTF-16BE bytes as text (an odd last byte dropped). */
internal fun utf16be(b: ByteArray, off: Int = 0, len: Int = b.size - off): String {
    val c = CharArray(len / 2) { (((b[off + 2 * it].toInt() and 0xFF) shl 8) or (b[off + 2 * it + 1].toInt() and 0xFF)).toChar() }
    return c.concatToString()
}

/** java.util.Arrays.binarySearch on a sorted array: the index of [key], or -(insertion point) - 1. */
internal fun DoubleArray.binarySearchOf(key: Double): Int {
    var lo = 0; var hi = size - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val c = this[mid].compareTo(key)
        if (c < 0) lo = mid + 1 else if (c > 0) hi = mid - 1 else return mid
    }
    return -(lo + 1)
}

/**
 * UTF-16LE bytes as text, as Java decodes them: a high surrogate followed by anything but a low one
 * is one U+FFFD for both units (or, last, for itself and an odd byte after it); a lone low surrogate,
 * and an odd last byte, are U+FFFD each.
 */
internal fun utf16le(b: ByteArray, off: Int = 0, len: Int = b.size - off): String {
    val sb = StringBuilder(len / 2 + 1)
    val n = len / 2
    var k = 0
    var oddTaken = false
    fun unit(j: Int) = ((b[off + 2 * j].toInt() and 0xFF) or ((b[off + 2 * j + 1].toInt() and 0xFF) shl 8)).toChar()
    while (k < n) {
        val c = unit(k)
        when {
            c.isHighSurrogate() && k + 1 < n -> {
                val d = unit(k + 1)
                if (d.isLowSurrogate()) sb.append(c).append(d) else sb.append('\uFFFD')
                k += 2
            }
            c.isHighSurrogate() -> { sb.append('\uFFFD'); k++; oddTaken = true }
            c.isLowSurrogate() -> { sb.append('\uFFFD'); k++ }
            else -> { sb.append(c); k++ }
        }
    }
    if (len % 2 != 0 && !oddTaken) sb.append('\uFFFD')
    return sb.toString()
}

/** Java's Math.toRadians. */
internal fun toRadians(deg: Double): Double = deg * 0.017453292519943295
