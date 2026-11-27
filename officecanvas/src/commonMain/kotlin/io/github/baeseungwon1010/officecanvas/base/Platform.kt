package io.github.baeseungwon1010.officecanvas.base

/** Bytes kept for a while (a long document's body, a zip entry before its sizes are known): a file on Android, memory elsewhere. */
internal interface TempStore {
    val sink: ByteSink
    val size: Long
    /** Ends writing and copies what was written to [to], in pieces. */
    fun copyTo(to: (ByteArray, Int) -> Unit)
    fun delete()
}

internal expect fun tempStore(): TempStore

/** Text in [charset] (a Java or WHATWG name), or null where the platform doesn't know it. */
internal expect fun decodeText(b: ByteArray, off: Int, len: Int, charset: String): String?

/** Whether [decodeText] knows [charset]. */
internal expect fun knowsCharset(charset: String): Boolean

/** [s] in Unicode normalization form KC. */
internal expect fun nfkc(s: String): String

/** Unicode bidirectional class of a code point, as far as the converter asks: L, R, AL or other. */
internal enum class BidiClass { L, R, AL, OTHER }

internal expect fun bidiClass(cp: Int): BidiClass

/** The embedding level of each char of [text] (Unicode bidirectional algorithm), in a paragraph right to left or not. */
internal expect fun bidiLevels(text: String, rtlBase: Boolean): ByteArray

/** Decoded pixels, ARGB (not premultiplied). */
internal class Pixels(val width: Int, val height: Int, val argb: IntArray) {
    /** The pixels as RGBA bytes. */
    fun rgba(): ByteArray {
        val out = ByteArray(width * height * 4)
        for (i in 0 until width * height) {
            val c = argb[i]
            out[4 * i] = (c shr 16).toByte(); out[4 * i + 1] = (c shr 8).toByte(); out[4 * i + 2] = c.toByte(); out[4 * i + 3] = (c ushr 24).toByte()
        }
        return out
    }
}

/** A JPEG decoded, halved until it has at most [maxPixels]; null where the platform can't decode it, or it fails. */
internal expect fun decodeJpeg(data: ByteArray, maxPixels: Long): Pixels?

/** [p] as a JPEG (quality 90); null where the platform can't encode one. */
internal expect fun encodeJpeg(p: Pixels): ByteArray?

/** [shapes] drawn antialiased over a transparent [width] x [height] box, scaled by [scale] from [x0], [y0]; null where the platform can't draw. */
internal expect fun rasterize(shapes: List<io.github.baeseungwon1010.officecanvas.pdf.PdfShape>, width: Int, height: Int, scale: Double, x0: Double, y0: Double): Pixels?

/**
 * The text of each page of the Word file [write] writes, as this library lays it out (to find what runs
 * onto another page); null where it can't be laid out (no platform text measuring).
 */
internal expect fun docxPageTexts(write: (ByteSink) -> Unit): List<List<String>>?

/** Running out of memory: the platform's own error (which common Kotlin doesn't name). */
@Suppress("NO_ACTUAL_CLASS_MEMBER_FOR_EXPECTED_CLASS")
expect open class OutOfMemoryError(message: String?) : Error

/** [block] holding [lock] where there are threads (Android); just [block] in the browser. */
internal expect fun <T> locked(lock: Any, block: () -> T): T

/** A number no other call returns in this process (across threads). */
internal expect fun nextSerial(): Long

/** A value of its own for each thread (Java's ThreadLocal); one value in the browser. */
internal expect class PerThread<T>(initial: () -> T) {
    fun get(): T
    fun set(value: T)
    fun remove()
}

/** [x] with [decimals] digits after the point, half up, with "," between thousands when [grouped]
 *  (Java's `%.Nf` and `%,.Nf` in the root locale). */
internal expect fun formatFixed(x: Double, decimals: Int, grouped: Boolean): String

/** [x] to [digits] significant digits (Java's `%.Ng` in the root locale). */
internal expect fun formatSignificant(x: Double, digits: Int): String
