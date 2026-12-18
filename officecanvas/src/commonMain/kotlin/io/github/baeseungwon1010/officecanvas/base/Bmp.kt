package io.github.baeseungwon1010.officecanvas.base

/**
 * BMP and GIF decoding, for the browser, which has no synchronous decoder (Hangul documents
 * carry pictures as either). BMP: 1, 4, 8, 16, 24 and 32 bits, uncompressed, run-length (RLE4,
 * RLE8) or bit fields, either row order. GIF: the first frame, interlaced or not, with its
 * transparent color.
 *
 * For files from other people: the size is capped before anything is allocated, every read is
 * checked against the data, and data cut short decodes as what is there.
 */
internal object Bmp {

    /** Pixels a whole image may have before it is halved (each held as four bytes). */
    private const val MAX_FRAME_PIXELS = 30_000_000L

    fun isBmp(d: ByteArray) = d.size > 26 && d[0] == 'B'.code.toByte() && d[1] == 'M'.code.toByte()
    fun isGif(d: ByteArray) = d.size > 13 && d[0] == 'G'.code.toByte() && d[1] == 'I'.code.toByte() && d[2] == 'F'.code.toByte()

    /** A BMP decoded, halved until it has at most [maxPixels]; null when it can't be. */
    fun decode(data: ByteArray, maxPixels: Long): Pixels? = try {
        bmp(data)?.let { Png.halve(it, maxPixels) }
    } catch (e: Exception) {
        null
    }

    /** A GIF's first frame decoded, halved until it has at most [maxPixels]; null when it can't be. */
    fun decodeGif(data: ByteArray, maxPixels: Long): Pixels? = try {
        gif(data)?.let { Png.halve(it, maxPixels) }
    } catch (e: Exception) {
        null
    }

    private fun u8(d: ByteArray, i: Int) = if (i in d.indices) d[i].toInt() and 0xFF else 0
    private fun u16(d: ByteArray, i: Int) = u8(d, i) or (u8(d, i + 1) shl 8)
    private fun u32(d: ByteArray, i: Int) = u16(d, i) or (u16(d, i + 2) shl 16)

    private fun bmp(d: ByteArray): Pixels? {
        if (!isBmp(d)) return null
        val dataAt = u32(d, 10)
        val hs = u32(d, 14)
        val core = hs == 12
        if (!core && hs < 40) return null
        val w = if (core) u16(d, 18) else u32(d, 18)
        val rawH = if (core) u16(d, 20).toShort().toInt() else u32(d, 22)
        val bpp = if (core) u16(d, 24) else u16(d, 28)
        val comp = if (core) 0 else u32(d, 30)
        val topDown = rawH < 0
        val h = if (topDown) -rawH else rawH
        if (w <= 0 || h <= 0 || w.toLong() * h > MAX_FRAME_PIXELS) return null
        if (bpp !in setOf(1, 4, 8, 16, 24, 32) || comp !in setOf(0, 1, 2, 3, 6)) return null
        // Bit fields: in the header from version 4 on, else right after it.
        var rm = 0; var gm = 0; var bm = 0; var am = 0
        if (comp == 3 || comp == 6) {
            val at = if (hs >= 52) 54 else 14 + hs
            rm = u32(d, at); gm = u32(d, at + 4); bm = u32(d, at + 8)
            if (comp == 6 || hs >= 56) am = u32(d, at + 12)
        } else if (bpp == 16) { rm = 0x7C00; gm = 0x03E0; bm = 0x001F }
        else if (bpp == 32) { rm = 0xFF0000; gm = 0xFF00; bm = 0xFF }
        val paletteAt = 14 + hs + (if ((comp == 3 || comp == 6) && hs < 52) (if (comp == 6) 16 else 12) else 0)
        val entry = if (core) 3 else 4
        val used = if (core) 0 else u32(d, 46)
        val count = if (bpp <= 8) (if (used in 1..(1 shl bpp)) used else 1 shl bpp) else 0
        val palette = IntArray(count) { i ->
            val p = paletteAt + i * entry
            (0xFF shl 24) or (u8(d, p + 2) shl 16) or (u8(d, p + 1) shl 8) or u8(d, p)
        }
        val argb = IntArray(w * h)
        fun put(x: Int, row: Int, c: Int) {
            if (x < 0 || x >= w || row < 0 || row >= h) return
            val y = if (topDown) row else h - 1 - row
            argb[y * w + x] = c
        }
        fun pal(i: Int) = palette.getOrElse(i) { 0xFF000000.toInt() }
        if (comp == 1 || comp == 2) {
            // Run-length: pixels not reached stay transparent, as Windows leaves them.
            var p = dataAt; var x = 0; var row = 0
            while (p + 1 < d.size && row < h) {
                val n = u8(d, p); val v = u8(d, p + 1); p += 2
                if (n > 0) {
                    for (k in 0 until n) put(x++, row, pal(if (comp == 1) v else if (k % 2 == 0) v shr 4 else v and 15))
                } else when (v) {
                    0 -> { x = 0; row++ }
                    1 -> row = h
                    2 -> { x += u8(d, p); row += u8(d, p + 1); p += 2 }
                    else -> {
                        for (k in 0 until v) {
                            val b = u8(d, p + if (comp == 1) k else k / 2)
                            put(x++, row, pal(if (comp == 1) b else if (k % 2 == 0) b shr 4 else b and 15))
                        }
                        val bytes = if (comp == 1) v else (v + 1) / 2
                        p += (bytes + 1) and 1.inv()
                    }
                }
            }
            return Pixels(w, h, argb)
        }
        val stride = ((w.toLong() * bpp + 31) / 32 * 4).toInt()
        fun channel(v: Int, mask: Int): Int {
            if (mask == 0) return -1
            val shift = mask.countTrailingZeroBits()
            val bits = (mask ushr shift).let { 32 - it.countLeadingZeroBits() }
            val c = (v and mask) ushr shift
            return if (bits >= 8) c ushr (bits - 8) else if (bits == 0) 0 else (c * 255 + ((1 shl bits) - 1) / 2) / ((1 shl bits) - 1)
        }
        for (row in 0 until h) {
            val at = dataAt + row * stride
            if (at >= d.size) break
            for (x in 0 until w) {
                val c = when (bpp) {
                    1 -> pal((u8(d, at + x / 8) shr (7 - x % 8)) and 1)
                    4 -> pal(if (x % 2 == 0) u8(d, at + x / 2) shr 4 else u8(d, at + x / 2) and 15)
                    8 -> pal(u8(d, at + x))
                    24 -> (0xFF shl 24) or (u8(d, at + x * 3 + 2) shl 16) or (u8(d, at + x * 3 + 1) shl 8) or u8(d, at + x * 3)
                    else -> {
                        val v = if (bpp == 16) u16(d, at + x * 2) else u32(d, at + x * 4)
                        val a = channel(v, am).let { if (it < 0) 255 else it }
                        (a shl 24) or (channel(v, rm) shl 16) or (channel(v, gm) shl 8) or channel(v, bm)
                    }
                }
                put(x, row, c)
            }
        }
        return Pixels(w, h, argb)
    }

    private fun gif(d: ByteArray): Pixels? {
        if (!isGif(d)) return null
        val w = u16(d, 6); val h = u16(d, 8)
        if (w <= 0 || h <= 0 || w.toLong() * h > MAX_FRAME_PIXELS) return null
        val flags = u8(d, 10)
        var p = 13
        var global = IntArray(0)
        if (flags and 0x80 != 0) { val n = 2 shl (flags and 7); global = table(d, p, n); p += 3 * n }
        var transparent = -1
        while (p < d.size) {
            when (u8(d, p)) {
                0x21 -> {
                    val label = u8(d, p + 1); p += 2
                    if (label == 0xF9 && u8(d, p) >= 4 && u8(d, p + 1) and 1 != 0) transparent = u8(d, p + 4)
                    while (p < d.size && u8(d, p) != 0) p += u8(d, p) + 1
                    p++
                }
                0x2C -> {
                    val fx = u16(d, p + 1); val fy = u16(d, p + 3); val fw = u16(d, p + 5); val fh = u16(d, p + 7)
                    val f = u8(d, p + 9); p += 10
                    var colors = global
                    if (f and 0x80 != 0) { val n = 2 shl (f and 7); colors = table(d, p, n); p += 3 * n }
                    val minCode = u8(d, p); p++
                    val data = ByteBuilder()
                    while (p < d.size && u8(d, p) != 0) { val n = u8(d, p); data.write(d, p + 1, minOf(n, d.size - p - 1)); p += n + 1 }
                    if (minCode !in 1..11 || fw <= 0 || fh <= 0) return null
                    val index = lzw(data.toByteArray(), minCode, fw * fh)
                    val argb = IntArray(w * h)
                    val rows = if (f and 0x40 != 0) interlaced(fh) else IntArray(fh) { it }
                    for (i in 0 until minOf(index.size, fw * fh)) {
                        val v = index[i].toInt() and 0xFF
                        if (v == transparent) continue
                        val x = fx + i % fw; val y = fy + rows[i / fw]
                        if (x < w && y < h) argb[y * w + x] = colors.getOrElse(v) { 0xFF000000.toInt() }
                    }
                    return Pixels(w, h, argb)
                }
                else -> return null
            }
        }
        return null
    }

    private fun table(d: ByteArray, at: Int, n: Int) = IntArray(n) { i ->
        (0xFF shl 24) or (u8(d, at + i * 3) shl 16) or (u8(d, at + i * 3 + 1) shl 8) or u8(d, at + i * 3 + 2)
    }

    /** The row each stored row of an interlaced frame lands on (every 8th from 0, every 8th from 4, every 4th from 2, every 2nd from 1). */
    private fun interlaced(h: Int): IntArray {
        val out = IntArray(h); var k = 0
        for ((start, step) in listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)) { var y = start; while (y < h && k < h) { out[k++] = y; y += step } }
        return out
    }

    /** GIF's variable-width LZW: up to [limit] indices. */
    private fun lzw(src: ByteArray, minCode: Int, limit: Int): ByteArray {
        val out = ByteArray(limit)
        var n = 0
        val clear = 1 shl minCode; val end = clear + 1
        val prefix = IntArray(4096); val suffix = ByteArray(4096)
        for (i in 0 until clear) { suffix[i] = i.toByte(); prefix[i] = -1 }
        var size = minCode + 1; var next = end + 1; var prev = -1
        var bits = 0L; var count = 0; var p = 0
        val stack = ByteArray(4096)
        while (n < limit) {
            while (count < size && p < src.size) { bits = bits or ((src[p++].toLong() and 0xFF) shl count); count += 8 }
            if (count < size) break
            val code = (bits and ((1L shl size) - 1)).toInt(); bits = bits ushr size; count -= size
            if (code == clear) { size = minCode + 1; next = end + 1; prev = -1; continue }
            if (code == end) break
            if (prev < 0) {
                if (code >= clear) break
                out[n++] = code.toByte(); prev = code; continue
            }
            val known = code < next
            val c = if (known) code else prev
            if (!known && code != next) break
            // The string for c, written backwards.
            var k = 0; var e = c
            while (e >= 0 && k < 4096) { stack[k++] = suffix[e]; e = prefix[e] }
            val first = stack[k - 1]
            while (k > 0 && n < limit) out[n++] = stack[--k]
            if (!known && n < limit) out[n++] = first
            if (next < 4096) {
                prefix[next] = prev; suffix[next] = first
                next++
                if (next == (1 shl size) && size < 12) size++
            }
            prev = code
        }
        return out
    }
}
