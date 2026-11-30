package io.github.baeseungwon1010.officecanvas.base

/**
 * A baseline JPEG encoder, as libjpeg writes one by default: JFIF YCbCr with the chroma halved both
 * ways (4:2:0), the standard quantization tables scaled to a quality, the standard Huffman tables,
 * and the float AAN forward DCT. For the browser, which has no synchronous encoder.
 */
internal object JpegEncoder {

    /** [p] (alpha ignored) as a JPEG of [quality] 1..100; null if it is too big for one. */
    fun encode(p: Pixels, quality: Int = 90): ByteArray? {
        val w = p.width; val h = p.height
        if (w < 1 || h < 1 || w > 65535 || h > 65535) return null
        val qLum = quant(LUM_Q, quality); val qChr = quant(CHR_Q, quality)
        val out = ByteBuilder(w * h / 4 + 1024)
        header(out, w, h, qLum, qChr)
        val dLum = divisors(qLum); val dChr = divisors(qChr)
        val bits = Bits(out)
        val y = FloatArray(256); val cb = FloatArray(256); val cr = FloatArray(256)
        val block = FloatArray(64); val sub = FloatArray(64)
        var predY = 0; var predCb = 0; var predCr = 0
        for (my in 0 until (h + 15) / 16) for (mx in 0 until (w + 15) / 16) {
            // The macroblock's 16 x 16 pixels as level-shifted YCbCr, the edge pixels repeated past the image.
            for (yy in 0 until 16) {
                val row = minOf(my * 16 + yy, h - 1) * w
                for (xx in 0 until 16) {
                    val c = p.argb[row + minOf(mx * 16 + xx, w - 1)]
                    val r = ((c shr 16) and 0xFF).toFloat(); val g = ((c shr 8) and 0xFF).toFloat(); val b = (c and 0xFF).toFloat()
                    val k = yy * 16 + xx
                    y[k] = 0.299f * r + 0.587f * g + 0.114f * b - 128f
                    cb[k] = -0.168736f * r - 0.331264f * g + 0.5f * b
                    cr[k] = 0.5f * r - 0.418688f * g - 0.081312f * b
                }
            }
            for (by in 0 until 2) for (bx in 0 until 2) {
                for (k in 0 until 64) block[k] = y[(by * 8 + (k shr 3)) * 16 + bx * 8 + (k and 7)]
                predY = bits.block(block, dLum, predY, DC_LUM, AC_LUM)
            }
            // Chroma: each value the mean of the 2 x 2 it stands for (already centred on zero).
            fun halve(src: FloatArray) {
                for (k in 0 until 64) {
                    val o = (k shr 3) * 32 + (k and 7) * 2
                    sub[k] = (src[o] + src[o + 1] + src[o + 16] + src[o + 17]) * 0.25f
                }
            }
            halve(cb); predCb = bits.block(sub, dChr, predCb, DC_CHR, AC_CHR)
            halve(cr); predCr = bits.block(sub, dChr, predCr, DC_CHR, AC_CHR)
        }
        bits.flush()
        out.write(0xFF); out.write(0xD9)
        return out.toByteArray()
    }

    /** A standard table scaled to [quality] as libjpeg does (jcparam.c), in natural order. */
    private fun quant(base: IntArray, quality: Int): IntArray {
        val q = quality.coerceIn(1, 100)
        val scale = if (q < 50) 5000 / q else 200 - q * 2
        return IntArray(64) { ((base[it] * scale + 50) / 100).coerceIn(1, 255) }
    }

    /** What the float DCT's output is divided by: the table with the AAN scale factors folded in (jcdctmgr.c). */
    private fun divisors(q: IntArray) = FloatArray(64) { 1f / (q[it] * AAN[it shr 3] * AAN[it and 7] * 8f) }

    private fun header(out: ByteBuilder, w: Int, h: Int, qLum: IntArray, qChr: IntArray) {
        fun u16(v: Int) { out.write(v ushr 8); out.write(v and 0xFF) }
        out.write(0xFF); out.write(0xD8)
        // JFIF 1.01, no density.
        out.write(0xFF); out.write(0xE0); u16(16)
        for (b in byteArrayOf(0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1, 0, 0)) out.write(b.toInt())
        for ((id, t) in listOf(0 to qLum, 1 to qChr)) {
            out.write(0xFF); out.write(0xDB); u16(67); out.write(id)
            for (k in 0 until 64) out.write(t[ZIGZAG[k]])
        }
        out.write(0xFF); out.write(0xC0); u16(17); out.write(8); u16(h); u16(w); out.write(3)
        out.write(1); out.write(0x22); out.write(0)
        out.write(2); out.write(0x11); out.write(1)
        out.write(3); out.write(0x11); out.write(1)
        for ((cls, t) in listOf(0x00 to DC_LUM, 0x10 to AC_LUM, 0x01 to DC_CHR, 0x11 to AC_CHR)) {
            out.write(0xFF); out.write(0xC4); u16(3 + 16 + t.values.size); out.write(cls)
            for (n in t.counts) out.write(n)
            for (v in t.values) out.write(v)
        }
        out.write(0xFF); out.write(0xDA); u16(12); out.write(3)
        out.write(1); out.write(0x00); out.write(2); out.write(0x11); out.write(3); out.write(0x11)
        out.write(0); out.write(63); out.write(0)
    }

    /** A Huffman table: the counts of codes per length, the symbols, and each symbol's code and length. */
    private class Table(val counts: IntArray, val values: IntArray) {
        val code = IntArray(256); val size = IntArray(256)
        init {
            var c = 0; var k = 0
            for (len in 1..16) {
                repeat(counts[len - 1]) { code[values[k]] = c; size[values[k]] = len; c++; k++ }
                c = c shl 1
            }
        }
    }

    private class Bits(val out: ByteBuilder) {
        private var acc = 0; private var n = 0
        private val coef = IntArray(64)
        private val tmp = FloatArray(64)

        fun put(v: Int, len: Int) {
            if (len == 0) return
            acc = (acc shl len) or (v and ((1 shl len) - 1)); n += len
            while (n >= 8) {
                val b = (acc ushr (n - 8)) and 0xFF
                out.write(b); if (b == 0xFF) out.write(0)
                n -= 8
            }
            acc = acc and ((1 shl n) - 1)
        }

        fun flush() { if (n > 0) put((1 shl (8 - n)) - 1, 8 - n) }

        /** The magnitude category of [v] and its bits as JPEG sends them (negative values one less). */
        private fun category(v: Int): Int { var a = if (v < 0) -v else v; var s = 0; while (a != 0) { s++; a = a shr 1 }; return s }

        /** One 8 x 8 block coded; returns its DC value, the next block's prediction. */
        fun block(px: FloatArray, div: FloatArray, pred: Int, dc: Table, ac: Table): Int {
            fdct(px, tmp)
            for (k in 0 until 64) {
                val z = ZIGZAG[k]
                // Rounded as libjpeg's float quantizer does: offset to stay positive, then truncated.
                coef[k] = (tmp[z] * div[z] + 16384.5f).toInt() - 16384
            }
            val d = coef[0] - pred
            val ds = category(d)
            put(dc.code[ds], dc.size[ds]); put(if (d < 0) d - 1 else d, ds)
            var run = 0
            for (k in 1 until 64) {
                val v = coef[k]
                if (v == 0) { run++; continue }
                while (run > 15) { put(ac.code[0xF0], ac.size[0xF0]); run -= 16 }
                val s = category(v)
                val sym = (run shl 4) or s
                put(ac.code[sym], ac.size[sym]); put(if (v < 0) v - 1 else v, s)
                run = 0
            }
            if (run > 0) put(ac.code[0], ac.size[0])
            return coef[0]
        }
    }

    /** The AAN float forward DCT (jfdctflt.c), unscaled: the divisors take the scale factors. */
    private fun fdct(src: FloatArray, d: FloatArray) {
        src.copyInto(d)
        for (pass in 0 until 2) {
            val step = if (pass == 0) 1 else 8
            val stride = if (pass == 0) 8 else 1
            for (line in 0 until 8) {
                val o = line * stride
                val i0 = o; val i1 = o + step; val i2 = o + 2 * step; val i3 = o + 3 * step
                val i4 = o + 4 * step; val i5 = o + 5 * step; val i6 = o + 6 * step; val i7 = o + 7 * step
                val t0 = d[i0] + d[i7]; val t7 = d[i0] - d[i7]
                val t1 = d[i1] + d[i6]; val t6 = d[i1] - d[i6]
                val t2 = d[i2] + d[i5]; val t5 = d[i2] - d[i5]
                val t3 = d[i3] + d[i4]; val t4 = d[i3] - d[i4]
                // Even part.
                val t10 = t0 + t3; val t13 = t0 - t3
                val t11 = t1 + t2; val t12 = t1 - t2
                d[i0] = t10 + t11; d[i4] = t10 - t11
                val z1 = (t12 + t13) * 0.707106781f
                d[i2] = t13 + z1; d[i6] = t13 - z1
                // Odd part.
                val s10 = t4 + t5; val s11 = t5 + t6; val s12 = t6 + t7
                val z5 = (s10 - s12) * 0.382683433f
                val z2 = 0.541196100f * s10 + z5
                val z4 = 1.306562965f * s12 + z5
                val z3 = s11 * 0.707106781f
                val z11 = t7 + z3; val z13 = t7 - z3
                d[i5] = z13 + z2; d[i3] = z13 - z2
                d[i1] = z11 + z4; d[i7] = z11 - z4
            }
        }
    }

    private val AAN = floatArrayOf(1.0f, 1.387039845f, 1.306562965f, 1.175875602f, 1.0f, 0.785694958f, 0.541196100f, 0.275899379f)

    /** The natural-order index of each zigzag position. */
    private val ZIGZAG = intArrayOf(
        0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
    )

    // The tables of the JPEG standard's annex K, in natural order.
    private val LUM_Q = intArrayOf(
        16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
        18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99,
    )
    private val CHR_Q = intArrayOf(
        17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99, 24, 26, 56, 99, 99, 99, 99, 99, 47, 66, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
    )
    private val DC_LUM = Table(intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0), IntArray(12) { it })
    private val DC_CHR = Table(intArrayOf(0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0), IntArray(12) { it })
    private val AC_LUM = Table(
        intArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d),
        intArrayOf(
            0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
            0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0,
            0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28,
            0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
            0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
            0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
            0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
            0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5,
            0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2,
            0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
            0xf9, 0xfa,
        ),
    )
    private val AC_CHR = Table(
        intArrayOf(0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77),
        intArrayOf(
            0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
            0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0,
            0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26,
            0x27, 0x28, 0x29, 0x2a, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
            0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
            0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
            0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5,
            0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3,
            0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda,
            0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
            0xf9, 0xfa,
        ),
    )
}
