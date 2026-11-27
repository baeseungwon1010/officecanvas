package io.github.baeseungwon1010.officecanvas.base

import io.github.baeseungwon1010.officecanvas.docx.parse
import io.github.baeseungwon1010.officecanvas.pdf.PdfShape
import java.io.File
import java.nio.charset.Charset
import kotlin.math.abs

internal actual fun tempStore(): TempStore = FileStore()

/** A temporary file (written buffered, read back in 64 KB pieces). */
private class FileStore : TempStore {
    private val file = File.createTempFile("officecanvas", ".tmp")
    private val out = file.outputStream().buffered(1 shl 16)
    private var closed = false
    private var written = 0L

    override val sink = ByteSink { b, off, len -> out.write(b, off, len); written += len }
    override val size: Long get() = written

    override fun copyTo(to: (ByteArray, Int) -> Unit) {
        if (!closed) { out.close(); closed = true }
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; if (n > 0) to(buf, n) }
        }
    }

    override fun delete() {
        if (!closed) { try { out.close() } catch (e: java.io.IOException) { }; closed = true }
        file.delete()
    }
}

private fun charset(name: String): Charset? = try { Charset.forName(name) } catch (e: Exception) { null }

internal actual fun decodeText(b: ByteArray, off: Int, len: Int, charset: String): String? =
    charset(charset)?.let { cs -> try { String(b, off, len, cs) } catch (e: Exception) { null } }

internal actual fun knowsCharset(charset: String): Boolean = charset(charset) != null

internal actual fun nfkc(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)

internal actual fun bidiClass(cp: Int): BidiClass = when (Character.getDirectionality(cp)) {
    Character.DIRECTIONALITY_LEFT_TO_RIGHT -> BidiClass.L
    Character.DIRECTIONALITY_RIGHT_TO_LEFT -> BidiClass.R
    Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> BidiClass.AL
    else -> BidiClass.OTHER
}

internal actual fun bidiLevels(text: String, rtlBase: Boolean): ByteArray {
    val bidi = java.text.Bidi(text, if (rtlBase) java.text.Bidi.DIRECTION_RIGHT_TO_LEFT else java.text.Bidi.DIRECTION_LEFT_TO_RIGHT)
    return ByteArray(text.length) { bidi.getLevelAt(it).toByte() }
}

internal actual fun decodeJpeg(data: ByteArray, maxPixels: Long): Pixels? = try {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    var sample = 1
    while (bounds.outWidth.toLong() * bounds.outHeight / (sample.toLong() * sample) > maxPixels) sample *= 2
    val bmp = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    if (bmp == null || bounds.outWidth <= 0) null else try {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        Pixels(bmp.width, bmp.height, px)
    } finally {
        bmp.recycle()
    }
} catch (e: Exception) { null } catch (e: LinkageError) { null }

internal actual fun encodeJpeg(p: Pixels): ByteArray? = try {
    val bmp = android.graphics.Bitmap.createBitmap(p.argb, p.width, p.height, android.graphics.Bitmap.Config.ARGB_8888)
    try {
        val out = java.io.ByteArrayOutputStream()
        if (bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)) out.toByteArray() else null
    } finally {
        bmp.recycle()
    }
} catch (e: Exception) { null } catch (e: LinkageError) { null }

internal actual fun rasterize(shapes: List<PdfShape>, width: Int, height: Int, scale: Double, x0: Double, y0: Double): Pixels? = try {
    val bmp = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
    try {
        val canvas = android.graphics.Canvas(bmp)
        canvas.scale(scale.toFloat(), scale.toFloat())
        canvas.translate((-x0).toFloat(), (-y0).toFloat())
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        for (s in shapes) {
            val path = android.graphics.Path()
            for (sp in s.subpaths) {
                if (sp.isEmpty()) continue
                path.moveTo(sp[0][0].toFloat(), sp[0][1].toFloat())
                for (k in 1 until sp.size) {
                    val p = sp[k]
                    if (p.size >= 6) path.cubicTo(p[2].toFloat(), p[3].toFloat(), p[4].toFloat(), p[5].toFloat(), p[0].toFloat(), p[1].toFloat())
                    else path.lineTo(p[0].toFloat(), p[1].toFloat())
                }
                if (sp.size > 2 && abs(sp.last()[0] - sp[0][0]) < 0.01 && abs(sp.last()[1] - sp[0][1]) < 0.01) path.close()
            }
            for (r in s.rects) path.addRect(r[0].toFloat(), r[1].toFloat(), (r[0] + r[2]).toFloat(), (r[1] + r[3]).toFloat(), android.graphics.Path.Direction.CW)
            path.fillType = if (s.evenOdd) android.graphics.Path.FillType.EVEN_ODD else android.graphics.Path.FillType.WINDING
            canvas.save()
            s.clip?.let { c -> canvas.clipRect(c[0].toFloat(), c[1].toFloat(), c[2].toFloat(), c[3].toFloat()) }
            s.fill?.let { c ->
                paint.style = android.graphics.Paint.Style.FILL
                paint.color = (c and 0xFFFFFF) or ((s.fillAlpha * 255).toInt().coerceIn(0, 255) shl 24)
                canvas.drawPath(path, paint)
            }
            s.stroke?.let { c ->
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = s.lineWidth.toFloat()
                paint.color = (c and 0xFFFFFF) or ((s.strokeAlpha * 255).toInt().coerceIn(0, 255) shl 24)
                canvas.drawPath(path, paint)
            }
            canvas.restore()
        }
        val px = IntArray(width * height)
        bmp.getPixels(px, 0, width, 0, 0, width, height)
        Pixels(width, height, px)
    } finally {
        bmp.recycle()
    }
} catch (e: Exception) { null } catch (e: LinkageError) { null }

/** A file mapped into memory, read where asked (the converter never holds the whole file). */
internal class MappedSource(file: File) : ByteSource() {
    private val raf = java.io.RandomAccessFile(file, "r")
    private val buf = try {
        if (raf.length() > Int.MAX_VALUE) throw io.github.baeseungwon1010.officecanvas.pdf.PdfDocument.ParseException("the file is too large")
        raf.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, raf.length())
    } catch (e: Throwable) { raf.close(); throw e }

    override val size: Int = buf.limit()
    override fun get(i: Int): Byte = buf.get(i)
    override fun copy(start: Int, len: Int): ByteArray {
        val b = ByteArray(len)
        val dup = buf.duplicate()
        dup.position(start)
        dup.get(b)
        return b
    }
    override fun close() = raf.close()
}

internal actual fun docxPageTexts(write: (ByteSink) -> Unit): List<List<String>>? {
    val tmp = File.createTempFile("officecanvas-fit", ".docx")
    try {
        tmp.outputStream().buffered().use { out -> write(ByteSink { b, off, len -> out.write(b, off, len) }) }
        val doc = io.github.baeseungwon1010.officecanvas.docx.DocxParser.parse(tmp)
        try {
            return doc.pages.map { texts(it.elements) }
        } finally {
            doc.resources?.close()
        }
    } catch (e: Exception) {
        return null
    } catch (e: LinkageError) {
        return null
    } finally {
        tmp.delete()
    }
}

private fun texts(els: List<io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement>): List<String> = els.flatMap {
    when (it) {
        is io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement.TextRun -> listOf(it.text)
        is io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement.Table -> it.cells.flatten().filterNotNull().flatMap { c -> texts(c.elements) }
        is io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement.Drawing -> texts(it.content)
        else -> emptyList()
    }
}

actual typealias OutOfMemoryError = java.lang.OutOfMemoryError

internal actual fun <T> locked(lock: Any, block: () -> T): T = synchronized(lock, block)

internal actual fun formatFixed(x: Double, decimals: Int, grouped: Boolean): String =
    String.format(java.util.Locale.ROOT, if (grouped) "%,.${decimals}f" else "%.${decimals}f", x)

internal actual fun formatSignificant(x: Double, digits: Int): String = "%.${digits}g".format(java.util.Locale.ROOT, x)

private val serials = java.util.concurrent.atomic.AtomicLong()

internal actual fun nextSerial(): Long = serials.incrementAndGet()

internal actual class PerThread<T> actual constructor(initial: () -> T) {
    private val local = ThreadLocal.withInitial(initial)
    actual fun get(): T = local.get()
    actual fun set(value: T) = local.set(value)
    actual fun remove() = local.remove()
}
