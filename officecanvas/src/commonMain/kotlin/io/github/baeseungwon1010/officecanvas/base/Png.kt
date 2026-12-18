package io.github.baeseungwon1010.officecanvas.base

/**
 * PNG decoding, for the browser, which has no synchronous decoder: every color type and bit
 * depth, palette and tRNS transparency, and Adam7 interlacing. Sixteen-bit samples keep their
 * high byte; gamma and color profiles are ignored, as Android ignores them by default.
 *
 * For files from other people: the size is capped (at [MAX_FRAME_PIXELS]) before anything is allocated, the inflated
 * data is capped at what the image needs, and rows cut short come out transparent.
 */
internal object Png {

    /** [data] decoded, halved until it has at most [maxPixels]; null when it isn't a PNG or can't be decoded. */
    fun decode(data: ByteArray, maxPixels: Long): Pixels? = try {
        decodeFull(data, MAX_FRAME_PIXELS)?.let { halve(it, maxPixels) }
    } catch (e: Exception) {
        null
    }

    fun isPng(d: ByteArray) = d.size > 8 && SIGNATURE.indices.all { d[it] == SIGNATURE[it] }

    /** Pixels a whole image may have before it is halved (each held as four bytes). */
    private const val MAX_FRAME_PIXELS = 30_000_000L

    private val SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    private fun decodeFull(d: ByteArray, cap: Long): Pixels? {
        if (!isPng(d)) return null
        fun u32(i: Int) = ((d[i].toInt() and 0xFF) shl 24) or ((d[i + 1].toInt() and 0xFF) shl 16) or ((d[i + 2].toInt() and 0xFF) shl 8) or (d[i + 3].toInt() and 0xFF)
        var w = 0; var h = 0; var depth = 0; var type = -1; var interlace = 0
        var palette = IntArray(0)
        var trns: ByteArray? = null
        val idat = ByteBuilder()
        var p = 8
        while (p + 8 <= d.size) {
            val len = u32(p)
            if (len < 0 || p + 12L + len > d.size) break
            val name = d.decodeToString(p + 4, p + 8)
            val at = p + 8
            when (name) {
                "IHDR" -> {
                    if (len < 13) return null
                    w = u32(at); h = u32(at + 4); depth = d[at + 8].toInt() and 0xFF; type = d[at + 9].toInt() and 0xFF
                    interlace = d[at + 12].toInt() and 0xFF
                }
                "PLTE" -> palette = IntArray(len / 3) { i ->
                    (0xFF shl 24) or ((d[at + i * 3].toInt() and 0xFF) shl 16) or ((d[at + i * 3 + 1].toInt() and 0xFF) shl 8) or (d[at + i * 3 + 2].toInt() and 0xFF)
                }
                "tRNS" -> trns = d.copyOfRange(at, at + len)
                "IDAT" -> idat.write(d, at, len)
                "IEND" -> break
            }
            p += 12 + len
        }
        val channels = when (type) { 0 -> 1; 2 -> 3; 3 -> 1; 4 -> 2; 6 -> 4; else -> return null }
        if (depth !in setOf(1, 2, 4, 8, 16) || (type == 3 && depth > 8) || (type != 0 && type != 3 && depth < 8)) return null
        if (w <= 0 || h <= 0 || w.toLong() * h > cap || interlace > 1) return null
        val bits = channels * depth
        val bpp = maxOf(1, bits / 8)
        fun rowBytes(width: Int) = ((width.toLong() * bits + 7) / 8).toInt()
        val passes = if (interlace == 1) ADAM7 else arrayOf(intArrayOf(0, 0, 1, 1))
        var need = 0L
        for ((x0, y0, dx, dy) in passes) {
            val pw = (w - x0 + dx - 1) / dx; val ph = (h - y0 + dy - 1) / dy
            if (pw > 0 && ph > 0) need += (rowBytes(pw) + 1L) * ph
        }
        if (need > Int.MAX_VALUE) return null
        val raw = try { Inflate.inflate(idat.toByteArray(), raw = false, limit = need.toInt()) } catch (e: Inflate.DataException) { return null }
        val argb = IntArray(w * h)
        val t = trns
        // A gray or RGB tRNS names one sample value (at the image's depth) that is transparent.
        val key = if (t != null && type == 0 && t.size >= 2) ((t[0].toInt() and 0xFF) shl 8) or (t[1].toInt() and 0xFF)
            else if (t != null && type == 2 && t.size >= 6) -1 else -2
        if (type == 3 && t != null) for (i in palette.indices) if (i < t.size) palette[i] = (palette[i] and 0xFFFFFF) or ((t[i].toInt() and 0xFF) shl 24)
        var pos = 0
        for ((x0, y0, dx, dy) in passes) {
            val pw = (w - x0 + dx - 1) / dx; val ph = (h - y0 + dy - 1) / dy
            if (pw <= 0 || ph <= 0) continue
            val rb = rowBytes(pw)
            var prev = ByteArray(rb)
            var cur = ByteArray(rb)
            for (row in 0 until ph) {
                if (pos + 1 + rb > raw.size) return Pixels(w, h, argb)
                unfilter(raw[pos].toInt() and 0xFF, raw, pos + 1, cur, prev, rb, bpp)
                pos += 1 + rb
                val y = y0 + row * dy
                for (col in 0 until pw) {
                    fun sample(c: Int): Int = when (depth) {
                        8 -> cur[col * channels + c].toInt() and 0xFF
                        16 -> ((cur[(col * channels + c) * 2].toInt() and 0xFF) shl 8) or (cur[(col * channels + c) * 2 + 1].toInt() and 0xFF)
                        else -> { val bit = col * depth; (cur[bit shr 3].toInt() shr (8 - depth - (bit and 7))) and ((1 shl depth) - 1) }
                    }
                    fun eight(v: Int) = when (depth) { 16 -> v shr 8; 8 -> v; else -> v * 255 / ((1 shl depth) - 1) }
                    argb[y * w + x0 + col * dx] = when (type) {
                        0 -> { val v = sample(0); val g = eight(v); (if (v == key) 0 else 0xFF shl 24) or (g shl 16) or (g shl 8) or g }
                        2 -> {
                            val r = sample(0); val g = sample(1); val b = sample(2)
                            val clear = key == -1 && t != null && run {
                                fun tv(i: Int) = ((t[i * 2].toInt() and 0xFF) shl 8) or (t[i * 2 + 1].toInt() and 0xFF)
                                r == tv(0) && g == tv(1) && b == tv(2)
                            }
                            (if (clear) 0 else 0xFF shl 24) or (eight(r) shl 16) or (eight(g) shl 8) or eight(b)
                        }
                        3 -> palette.getOrElse(sample(0)) { 0xFF000000.toInt() }
                        4 -> { val g = eight(sample(0)); (eight(sample(1)) shl 24) or (g shl 16) or (g shl 8) or g }
                        else -> (eight(sample(3)) shl 24) or (eight(sample(0)) shl 16) or (eight(sample(1)) shl 8) or eight(sample(2))
                    }
                }
                val swap = prev; prev = cur; cur = swap
            }
        }
        return Pixels(w, h, argb)
    }

    private val ADAM7 = arrayOf(
        intArrayOf(0, 0, 8, 8), intArrayOf(4, 0, 8, 8), intArrayOf(0, 4, 4, 8), intArrayOf(2, 0, 4, 4),
        intArrayOf(0, 2, 2, 4), intArrayOf(1, 0, 2, 2), intArrayOf(0, 1, 1, 2)
    )

    private fun unfilter(filter: Int, src: ByteArray, at: Int, out: ByteArray, prev: ByteArray, n: Int, bpp: Int) {
        for (i in 0 until n) {
            val x = src[at + i].toInt() and 0xFF
            val a = if (i >= bpp) out[i - bpp].toInt() and 0xFF else 0
            val b = prev[i].toInt() and 0xFF
            val c = if (i >= bpp) prev[i - bpp].toInt() and 0xFF else 0
            out[i] = (x + when (filter) {
                1 -> a
                2 -> b
                3 -> (a + b) / 2
                4 -> { val p = a + b - c; val pa = kotlin.math.abs(p - a); val pb = kotlin.math.abs(p - b); val pc = kotlin.math.abs(p - c)
                    if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c }
                else -> 0
            }).toByte()
        }
    }

    /** Halved (each pixel the mean of four, alpha weighted) until it has at most [maxPixels]. */
    internal fun halve(src: Pixels, maxPixels: Long): Pixels {
        var p = src
        while (p.width.toLong() * p.height > maxPixels && p.width > 1 && p.height > 1) {
            val w = p.width / 2; val h = p.height / 2
            val out = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                var a = 0; var r = 0; var g = 0; var b = 0
                for (k in 0 until 4) {
                    val c = p.argb[(y * 2 + k / 2) * p.width + x * 2 + k % 2]
                    val ca = c ushr 24
                    a += ca; r += ((c shr 16) and 0xFF) * ca; g += ((c shr 8) and 0xFF) * ca; b += (c and 0xFF) * ca
                }
                out[y * w + x] = if (a == 0) 0 else ((a / 4) shl 24) or ((r / a) shl 16) or ((g / a) shl 8) or (b / a)
            }
            p = Pixels(w, h, out)
        }
        return p
    }
}
