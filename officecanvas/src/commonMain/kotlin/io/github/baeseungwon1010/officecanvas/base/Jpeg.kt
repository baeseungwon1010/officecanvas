package io.github.baeseungwon1010.officecanvas.base

/**
 * JPEG decoding (ITU T.81), for the browser, which has no synchronous decoder: baseline,
 * extended and progressive Huffman-coded 8-bit images with any sampling, restart intervals,
 * gray, YCbCr, RGB (Adobe transform 0), CMYK and YCCK. Four-component images are taken as
 * Adobe's inverted CMYK, as Android's decoder takes them. Arithmetic coding, 12-bit samples and
 * lossless JPEG give null.
 *
 * For files from other people: the frame is capped in pixels before anything is allocated,
 * every count is checked against the data, and data cut short decodes as what is there.
 */
internal object Jpeg {

    class FormatException(message: String) : Exception(message)

    /** [data] decoded, halved until it has at most [maxPixels]; null when it can't be. */
    fun decode(data: ByteArray, maxPixels: Long): Pixels? = try {
        Decoder(data, maxPixels).decode()
    } catch (e: FormatException) {
        null
    } catch (e: IndexOutOfBoundsException) {
        null
    }

    /** Pixels a frame may have: its coefficients are all held (two bytes each per component). */
    private const val MAX_FRAME_PIXELS = 30_000_000L

    private val ZIGZAG = intArrayOf(
        0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21,
        28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61,
        54, 47, 55, 62, 63
    )

    private fun fix(x: Double) = (x * 65536 + 0.5).toInt()
    private val CR_R = IntArray(256) { (fix(1.40200) * (it - 128) + (1 shl 15)) shr 16 }
    private val CB_B = IntArray(256) { (fix(1.77200) * (it - 128) + (1 shl 15)) shr 16 }
    private val CR_G = IntArray(256) { -fix(0.71414) * (it - 128) }
    private val CB_G = IntArray(256) { -fix(0.34414) * (it - 128) + (1 shl 15) }

    /** AAN scale factors (libjpeg's aanscalefactor): cos(k pi / 16) * sqrt(2), 1 for k = 0. */
    private val AAN = floatArrayOf(1.0f, 1.387039845f, 1.306562965f, 1.175875602f, 1.0f, 0.785694958f, 0.541196100f, 0.275899379f)

    private class Huffman(counts: IntArray, symbols: IntArray) {
        // Lookup by the next 9 bits: length shl 8 or symbol, 0 when the code is longer.
        val fast = IntArray(1 shl 9)
        val maxCode = IntArray(18) { -1 }
        val valPtr = IntArray(17)
        val minCode = IntArray(17)
        val values = symbols

        init {
            var code = 0
            var k = 0
            for (len in 1..16) {
                valPtr[len] = k
                minCode[len] = code
                for (i in 0 until counts[len - 1]) {
                    if (len <= 9) {
                        val shift = 9 - len
                        val base = code shl shift
                        for (j in 0 until (1 shl shift)) fast[base + j] = (len shl 8) or symbols[k]
                    }
                    code++; k++
                }
                maxCode[len] = if (counts[len - 1] > 0) code - 1 else -1
                code = code shl 1
            }
            maxCode[17] = Int.MAX_VALUE
        }
    }

    private class Component(val id: Int, val h: Int, val v: Int, val tq: Int) {
        var blocksX = 0; var blocksY = 0 // blocks the component's samples need
        var paddedX = 0; var paddedY = 0 // blocks stored (whole MCUs)
        lateinit var coef: ShortArray
        var dcTable: Huffman? = null; var acTable: Huffman? = null
        var pred = 0
    }

    private class Decoder(private val d: ByteArray, private val maxPixels: Long) {
        private var pos = 0
        private val qt = arrayOfNulls<IntArray>(4)
        private val dc = arrayOfNulls<Huffman>(4)
        private val ac = arrayOfNulls<Huffman>(4)
        private var comps: List<Component> = emptyList()
        private var width = 0; private var height = 0
        private var hMax = 1; private var vMax = 1
        private var mcusX = 0; private var mcusY = 0
        private var progressive = false
        private var restart = 0
        private var adobe = -1 // the Adobe marker's transform, -1 without one
        private var eobRun = 0

        private fun u8(i: Int) = d[i].toInt() and 0xFF
        private fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)

        fun decode(): Pixels? {
            if (d.size < 4 || u8(0) != 0xFF || u8(1) != 0xD8) return null
            pos = 2
            var frame = false
            while (pos + 4 <= d.size) {
                if (u8(pos) != 0xFF) { pos++; continue }
                val marker = u8(pos + 1)
                if (marker == 0xFF) { pos++; continue }
                pos += 2
                if (marker == 0xD9) break // EOI
                if (marker in 0xD0..0xD7 || marker == 0x01) continue
                val len = u16(pos)
                if (len < 2 || pos + len > d.size) break
                val start = pos + 2; val end = pos + len
                when (marker) {
                    0xDB -> readQuant(start, end)
                    0xC4 -> readHuffman(start, end)
                    0xDD -> restart = u16(start)
                    0xEE -> if (len >= 14 && d.copyOfRange(start, start + 5).decodeToString() == "Adobe") adobe = u8(start + 11)
                    0xC0, 0xC1, 0xC2 -> { if (frame) throw FormatException("two frames"); readFrame(start, marker == 0xC2); frame = true }
                    in 0xC3..0xCF -> if (marker != 0xC4 && marker != 0xC8 && marker != 0xCC) return null // lossless, arithmetic
                    0xDA -> {
                        if (!frame) return null
                        pos = end
                        readScan(start)
                        continue
                    }
                }
                pos = end
            }
            if (!frame) return null
            return output()
        }

        private fun readQuant(start: Int, end: Int) {
            var p = start
            while (p < end) {
                val pq = u8(p) shr 4; val tq = u8(p) and 3; p++
                val t = IntArray(64)
                for (k in 0 until 64) {
                    t[ZIGZAG[k]] = if (pq == 0) u8(p + k) else u16(p + 2 * k)
                }
                p += if (pq == 0) 64 else 128
                qt[tq] = t
            }
        }

        private fun readHuffman(start: Int, end: Int) {
            var p = start
            while (p + 17 <= end) {
                val tc = u8(p) shr 4; val th = u8(p) and 3
                val counts = IntArray(16) { u8(p + 1 + it) }
                val n = counts.sum()
                if (n > 256 || p + 17 + n > end) throw FormatException("bad Huffman table")
                val symbols = IntArray(n) { u8(p + 17 + it) }
                val t = Huffman(counts, symbols)
                if (tc == 0) dc[th] = t else ac[th] = t
                p += 17 + n
            }
        }

        private fun readFrame(start: Int, prog: Boolean) {
            if (u8(start) != 8) throw FormatException("not 8-bit")
            height = u16(start + 1); width = u16(start + 3)
            val n = u8(start + 5)
            if (width <= 0 || height <= 0 || n !in listOf(1, 3, 4)) throw FormatException("unsupported frame")
            if (width.toLong() * height > MAX_FRAME_PIXELS) throw FormatException("too large")
            progressive = prog
            comps = (0 until n).map { i ->
                val o = start + 6 + 3 * i
                Component(u8(o), (u8(o + 1) shr 4).coerceIn(1, 4), (u8(o + 1) and 15).coerceIn(1, 4), u8(o + 2) and 3)
            }
            hMax = comps.maxOf { it.h }; vMax = comps.maxOf { it.v }
            mcusX = (width + 8 * hMax - 1) / (8 * hMax); mcusY = (height + 8 * vMax - 1) / (8 * vMax)
            for (c in comps) {
                c.blocksX = ((width * c.h + hMax - 1) / hMax + 7) / 8
                c.blocksY = ((height * c.v + vMax - 1) / vMax + 7) / 8
                c.paddedX = mcusX * c.h; c.paddedY = mcusY * c.v
                c.coef = ShortArray(c.paddedX * c.paddedY * 64)
            }
        }

        // ---- entropy-coded data ----

        private var bits = 0
        private var nbits = 0
        private var marker = false // a marker was reached: zeros from here

        private fun resetBits() { bits = 0; nbits = 0; marker = false }

        private fun fill() {
            while (nbits <= 24) {
                var b = 0
                if (!marker && pos < d.size) {
                    b = u8(pos)
                    if (b == 0xFF) {
                        val next = if (pos + 1 < d.size) u8(pos + 1) else 0xD9
                        if (next == 0) pos += 2 else { marker = true; b = 0 }
                    } else pos++
                }
                bits = bits or (b shl (24 - nbits))
                nbits += 8
            }
        }

        private fun bit(): Int {
            if (nbits == 0) fill()
            val b = (bits ushr 31) and 1
            bits = bits shl 1; nbits--
            return b
        }

        private fun receive(n: Int): Int {
            if (n == 0) return 0
            if (nbits < n) fill()
            val v = bits ushr (32 - n)
            bits = bits shl n; nbits -= n
            return v
        }

        private fun extend(v: Int, n: Int): Int = if (n == 0) 0 else if (v < (1 shl (n - 1))) v - (1 shl n) + 1 else v

        private fun symbol(t: Huffman): Int {
            if (nbits < 16) fill()
            val f = t.fast[bits ushr 23]
            if (f != 0) {
                val len = f shr 8
                bits = bits shl len; nbits -= len
                return f and 0xFF
            }
            var code = bits ushr 23 // the first 9 bits
            bits = bits shl 9; nbits -= 9
            var len = 9
            while (len < 16 && code > t.maxCode[len]) {
                code = (code shl 1) or bit()
                len++
            }
            if (code > t.maxCode[len]) throw FormatException("bad Huffman code")
            val k = t.valPtr[len] + code - t.minCode[len]
            if (k !in t.values.indices) throw FormatException("bad Huffman code")
            return t.values[k]
        }

        private fun readScan(start: Int) {
            val n = u8(start)
            if (n < 1 || n > 4) throw FormatException("bad scan")
            val scomps = (0 until n).map { i ->
                val id = u8(start + 1 + 2 * i); val t = u8(start + 2 + 2 * i)
                val c = comps.firstOrNull { it.id == id } ?: throw FormatException("unknown component")
                c.dcTable = dc[t shr 4]; c.acTable = ac[t and 15]
                c
            }
            val o = start + 1 + 2 * n
            val ss = u8(o); val se = u8(o + 1); val ah = u8(o + 2) shr 4; val al = u8(o + 2) and 15
            if (ss > 63 || se > 63 || se < ss) throw FormatException("bad spectral selection")
            for (c in comps) c.pred = 0
            eobRun = 0
            resetBits()
            val single = scomps.size == 1
            val total = if (single) scomps[0].blocksX * scomps[0].blocksY else mcusX * mcusY
            var done = 0
            while (done < total) {
                val count = if (restart > 0) minOf(restart, total - done) else total - done
                for (k in 0 until count) {
                    val m = done + k
                    if (single) {
                        val c = scomps[0]
                        block(c, m / c.blocksX, m % c.blocksX, ss, se, ah, al)
                    } else {
                        val my = m / mcusX; val mx = m % mcusX
                        for (c in scomps) for (by in 0 until c.v) for (bx in 0 until c.h) block(c, my * c.v + by, mx * c.h + bx, ss, se, ah, al)
                    }
                }
                done += count
                if (done < total) {
                    // To the next restart marker: predictions and runs start over.
                    while (pos + 1 < d.size && !(u8(pos) == 0xFF && u8(pos + 1) in 0xD0..0xD7)) {
                        if (u8(pos) == 0xFF && u8(pos + 1) != 0 && u8(pos + 1) != 0xFF) break
                        pos++
                    }
                    if (pos + 1 < d.size && u8(pos) == 0xFF && u8(pos + 1) in 0xD0..0xD7) pos += 2
                    for (c in comps) c.pred = 0
                    eobRun = 0
                    resetBits()
                }
            }
            // Past the scan's data, to the next marker.
            while (pos + 1 < d.size && !(u8(pos) == 0xFF && u8(pos + 1) != 0 && u8(pos + 1) !in 0xD0..0xD7)) pos++
        }

        private fun block(c: Component, row: Int, col: Int, ss: Int, se: Int, ah: Int, al: Int) {
            if (row >= c.paddedY || col >= c.paddedX) return
            val at = (row * c.paddedX + col) * 64
            val coef = c.coef
            if (!progressive) {
                val dcT = c.dcTable ?: throw FormatException("no DC table")
                val acT = c.acTable ?: throw FormatException("no AC table")
                val s = symbol(dcT)
                c.pred += extend(receive(s), s)
                coef[at] = c.pred.toShort()
                var k = 1
                while (k < 64) {
                    val rs = symbol(acT)
                    val r = rs shr 4; val sz = rs and 15
                    if (sz == 0) { if (r == 15) { k += 16; continue } else break }
                    k += r
                    if (k > 63) break
                    coef[at + ZIGZAG[k]] = extend(receive(sz), sz).toShort()
                    k++
                }
                return
            }
            if (ss == 0) {
                // DC: the first scan sets it, later ones refine it a bit at a time.
                if (ah == 0) {
                    val dcT = c.dcTable ?: throw FormatException("no DC table")
                    val s = symbol(dcT)
                    c.pred += extend(receive(s), s)
                    coef[at] = (c.pred shl al).toShort()
                } else if (bit() == 1) coef[at] = (coef[at].toInt() or (1 shl al)).toShort()
                return
            }
            val acT = c.acTable ?: throw FormatException("no AC table")
            if (ah == 0) {
                if (eobRun > 0) { eobRun--; return }
                var k = ss
                while (k <= se) {
                    val rs = symbol(acT)
                    val r = rs shr 4; val sz = rs and 15
                    if (sz == 0) {
                        if (r < 15) { eobRun = (1 shl r) - 1 + receive(r); break }
                        k += 16; continue
                    }
                    k += r
                    if (k > 63) break
                    coef[at + ZIGZAG[k]] = (extend(receive(sz), sz) * (1 shl al)).toShort()
                    k++
                }
                return
            }
            // AC refinement.
            val p1 = 1 shl al; val m1 = -1 shl al
            var k = ss
            if (eobRun <= 0) {
                while (k <= se) {
                    val rs = symbol(acT)
                    var r = rs shr 4; val sz = rs and 15
                    var value = 0
                    if (sz == 0) {
                        if (r < 15) { eobRun = (1 shl r) + receive(r); break }
                    } else value = if (bit() == 1) p1 else m1
                    while (k <= se) {
                        val z = at + ZIGZAG[k]
                        val cur = coef[z].toInt()
                        if (cur != 0) {
                            if (bit() == 1 && (cur and p1) == 0) coef[z] = (if (cur >= 0) cur + p1 else cur + m1).toShort()
                        } else {
                            if (r == 0) {
                                if (value != 0) coef[z] = value.toShort()
                                k++
                                break
                            }
                            r--
                        }
                        k++
                    }
                }
            }
            if (eobRun > 0) {
                while (k <= se) {
                    val z = at + ZIGZAG[k]
                    val cur = coef[z].toInt()
                    if (cur != 0 && bit() == 1 && (cur and p1) == 0) coef[z] = (if (cur >= 0) cur + p1 else cur + m1).toShort()
                    k++
                }
                eobRun--
            }
        }

        // ---- samples and colors ----

        /**
         * One component's samples, its blocks dequantized and inverse transformed with libjpeg's
         * floating-point AAN transform (jidctflt.c): the quantization table carries the scale
         * factors, and a column whose AC terms are all zero is its DC term throughout.
         */
        private fun samples(c: Component): ByteArray {
            val q = qt[c.tq] ?: throw FormatException("no quantization table")
            val mul = FloatArray(64) { q[it] * AAN[it / 8] * AAN[it % 8] }
            val stride = c.paddedX * 8
            val out = ByteArray(stride * c.paddedY * 8)
            val ws = FloatArray(64)
            val coef = c.coef
            for (by in 0 until c.blocksY) for (bx in 0 until c.blocksX) {
                val at = (by * c.paddedX + bx) * 64
                // Columns.
                for (col in 0 until 8) {
                    val i = at + col
                    if (coef[i + 8].toInt() == 0 && coef[i + 16].toInt() == 0 && coef[i + 24].toInt() == 0 && coef[i + 32].toInt() == 0 &&
                        coef[i + 40].toInt() == 0 && coef[i + 48].toInt() == 0 && coef[i + 56].toInt() == 0) {
                        val dc = coef[i] * mul[col]
                        for (r in 0 until 8) ws[r * 8 + col] = dc
                        continue
                    }
                    var t0 = coef[i] * mul[col]; var t1 = coef[i + 16] * mul[16 + col]
                    var t2 = coef[i + 32] * mul[32 + col]; var t3 = coef[i + 48] * mul[48 + col]
                    var t10 = t0 + t2; var t11 = t0 - t2
                    var t13 = t1 + t3; var t12 = (t1 - t3) * 1.414213562f - t13
                    t0 = t10 + t13; t3 = t10 - t13; t1 = t11 + t12; t2 = t11 - t12
                    val t4 = coef[i + 8] * mul[8 + col]; val t5 = coef[i + 24] * mul[24 + col]
                    val t6 = coef[i + 40] * mul[40 + col]; val t7 = coef[i + 56] * mul[56 + col]
                    val z13 = t6 + t5; val z10 = t6 - t5; val z11 = t4 + t7; val z12 = t4 - t7
                    val o7 = z11 + z13
                    t11 = (z11 - z13) * 1.414213562f
                    val z5 = (z10 + z12) * 1.847759065f
                    t10 = 1.082392200f * z12 - z5
                    t12 = -2.613125930f * z10 + z5
                    val o6 = t12 - o7; val o5 = t11 - o6; val o4 = t10 + o5
                    ws[col] = t0 + o7; ws[56 + col] = t0 - o7
                    ws[8 + col] = t1 + o6; ws[48 + col] = t1 - o6
                    ws[16 + col] = t2 + o5; ws[40 + col] = t2 - o5
                    ws[32 + col] = t3 + o4; ws[24 + col] = t3 - o4
                }
                // Rows, descaled by 8 and level-shifted.
                for (row in 0 until 8) {
                    val w = row * 8
                    var t10 = ws[w] + ws[w + 4]; var t11 = ws[w] - ws[w + 4]
                    val t13 = ws[w + 2] + ws[w + 6]; val t12 = (ws[w + 2] - ws[w + 6]) * 1.414213562f - t13
                    val t0 = t10 + t13; val t3 = t10 - t13; val t1 = t11 + t12; val t2 = t11 - t12
                    val z13 = ws[w + 5] + ws[w + 3]; val z10 = ws[w + 5] - ws[w + 3]
                    val z11 = ws[w + 1] + ws[w + 7]; val z12 = ws[w + 1] - ws[w + 7]
                    val o7 = z11 + z13
                    t11 = (z11 - z13) * 1.414213562f
                    val z5 = (z10 + z12) * 1.847759065f
                    t10 = 1.082392200f * z12 - z5
                    val t12b = -2.613125930f * z10 + z5
                    val o6 = t12b - o7; val o5 = t11 - o6; val o4 = t10 + o5
                    val o = (by * 8 + row) * stride + bx * 8
                    out[o] = clamp(t0 + o7); out[o + 7] = clamp(t0 - o7)
                    out[o + 1] = clamp(t1 + o6); out[o + 6] = clamp(t1 - o6)
                    out[o + 2] = clamp(t2 + o5); out[o + 5] = clamp(t2 - o5)
                    out[o + 4] = clamp(t3 + o4); out[o + 3] = clamp(t3 - o4)
                }
            }
            return out
        }

        private fun clamp(v: Float): Byte {
            val x = (v * 0.125f + 128.5f).toInt()
            return (if (x < 0) 0 else if (x > 255) 255 else x).toByte()
        }

        /**
         * [c]'s samples at full size. Halved chroma is enlarged as libjpeg does ("fancy" upsampling:
         * each output sample 3/4 the nearer input sample and 1/4 the next one, across and down),
         * which is what the JDK's and Android's decoders give; other ratios repeat samples.
         */
        private fun full(c: Component, plane: ByteArray): ByteArray {
            val stride = c.paddedX * 8
            val cw = (width * c.h + hMax - 1) / hMax; val ch = (height * c.v + vMax - 1) / vMax
            if (c.h == hMax && c.v == vMax) {
                val out = ByteArray(width * height)
                for (y in 0 until height) plane.copyInto(out, y * width, y * stride, y * stride + width)
                return out
            }
            val out = ByteArray(width * height)
            val sx = hMax / c.h; val sy = vMax / c.v
            val fancyX = sx == 2 && hMax % c.h == 0; val fancyY = sy == 2 && vMax % c.v == 0
            // Each output row from one or two input rows: the nearer three times and the other once
            // (fancyY), or the row four times; then across.
            val sum = IntArray(cw)
            for (y in 0 until height) {
                val iy = minOf(y / sy, ch - 1)
                val r0 = iy * stride
                if (fancyY) {
                    val ny = (if (y % 2 == 0) iy - 1 else iy + 1).coerceIn(0, ch - 1)
                    val r1 = ny * stride
                    for (x in 0 until cw) sum[x] = (plane[r0 + x].toInt() and 0xFF) * 3 + (plane[r1 + x].toInt() and 0xFF)
                } else for (x in 0 until cw) sum[x] = (plane[r0 + x].toInt() and 0xFF) * 4
                val o = y * width
                if (fancyX) {
                    val last = cw - 1
                    // In sixteenths, rounded as libjpeg rounds.
                    for (x in 0 until width) {
                        val ix = x shr 1
                        val here = sum[minOf(ix, last)]
                        val v = if (fancyY) {
                            if (x and 1 == 0) (if (ix == 0) here * 4 + 8 else here * 3 + sum[ix - 1] + 8) shr 4
                            else (if (ix >= last) here * 4 + 7 else here * 3 + sum[ix + 1] + 7) shr 4
                        } else {
                            // (sum is 4 x the sample here: (3a + b + 1) / 4 and (3a + c + 2) / 4.)
                            if (x and 1 == 0) (if (ix == 0) here shr 2 else (here * 3 + sum[ix - 1] + 4) shr 4)
                            else (if (ix >= last) here shr 2 else (here * 3 + sum[ix + 1] + 8) shr 4)
                        }
                        out[o + x] = v.toByte()
                    }
                } else {
                    val bias = if (!fancyY) 0 else if (y % 2 == 0) 1 else 2
                    for (x in 0 until width) out[o + x] = ((sum[minOf(x / sx, cw - 1)] + bias) shr 2).toByte()
                }
            }
            return out
        }

        private fun output(): Pixels {
            var sample = 1
            while (width.toLong() * height / (sample.toLong() * sample) > maxPixels) sample *= 2
            val p = comps.map { full(it, samples(it)) }
            val n = comps.size
            // RGB when Adobe's marker says so, or (without one) when the components are named R, G and B.
            val rgbIds = adobe == 0 || (adobe < 0 && n == 3 && comps.map { it.id } == listOf(82, 71, 66))
            val all = IntArray(width * height)
            when (n) {
                1 -> { val g = p[0]; for (i in all.indices) { val v = g[i].toInt() and 0xFF; all[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v } }
                3 -> {
                    val a0 = p[0]; val a1 = p[1]; val a2 = p[2]
                    if (rgbIds) for (i in all.indices) all[i] = rgb(a0[i].toInt() and 0xFF, a1[i].toInt() and 0xFF, a2[i].toInt() and 0xFF)
                    else for (i in all.indices) all[i] = ycc(a0[i].toInt() and 0xFF, a1[i].toInt() and 0xFF, a2[i].toInt() and 0xFF)
                }
                else -> {
                    // Adobe's inverted CMYK, each ink times black, as Android's decoder takes it;
                    // YCCK is made CMYK first as libjpeg does (YCC to RGB, inverted).
                    val a0 = p[0]; val a1 = p[1]; val a2 = p[2]; val a3 = p[3]
                    for (i in all.indices) {
                        val k = a3[i].toInt() and 0xFF
                        var c = a0[i].toInt() and 0xFF; var m = a1[i].toInt() and 0xFF; var ye = a2[i].toInt() and 0xFF
                        if (adobe == 2) {
                            val t = ycc(c, m, ye)
                            c = 255 - ((t shr 16) and 0xFF); m = 255 - ((t shr 8) and 0xFF); ye = 255 - (t and 0xFF)
                        }
                        all[i] = rgb(div255(c * k), div255(m * k), div255(ye * k))
                    }
                }
            }
            if (sample == 1) return Pixels(width, height, all)
            // Halved: each pixel the mean of the ones it stands for, sizes rounded up (as Android's inSampleSize).
            val ow = (width + sample - 1) / sample; val oh = (height + sample - 1) / sample
            val px = IntArray(ow * oh)
            for (y in 0 until oh) for (x in 0 until ow) {
                var r = 0; var g = 0; var bl = 0; var cnt = 0
                for (yy in y * sample until minOf(height, (y + 1) * sample)) for (xx in x * sample until minOf(width, (x + 1) * sample)) {
                    val c = all[yy * width + xx]
                    r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; bl += c and 0xFF; cnt++
                }
                px[y * ow + x] = rgb((r + cnt / 2) / cnt, (g + cnt / 2) / cnt, (bl + cnt / 2) / cnt)
            }
            return Pixels(ow, oh, px)
        }

        private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

        /** [x] / 255 for x up to 65535, without dividing (exact over that range; the product stays under 2^31). */
        private fun div255(x: Int) = (x * 0x8081) shr 23

        /** libjpeg's YCbCr to RGB (jdcolor.c), in its fixed-point tables. */
        private fun ycc(y: Int, cb: Int, cr: Int): Int {
            val r = y + CR_R[cr]; val g = y + ((CB_G[cb] + CR_G[cr]) shr 16); val b = y + CB_B[cb]
            return rgb(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
        }
    }
}
