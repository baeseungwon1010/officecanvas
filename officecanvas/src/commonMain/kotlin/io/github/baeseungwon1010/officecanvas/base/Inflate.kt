package io.github.baeseungwon1010.officecanvas.base

/**
 * Inflate (RFC 1951), with the zlib wrapper (RFC 1950) unless raw.
 *
 * Tolerant as a reader of other people's files must be: data cut short gives what was decoded,
 * and so does bad data after some output; only bad data with nothing decoded is an error. The
 * zlib checksum isn't checked (a damaged stream still gives its text).
 */
internal object Inflate {

    class DataException(message: String) : Exception(message)

    /**
     * [data] inflated, stopping once more than [limit] bytes are out (the rest left undecoded).
     * @throws DataException when the data is bad before anything was decoded.
     */
    fun inflate(data: ByteArray, raw: Boolean, limit: Int = Int.MAX_VALUE): ByteArray {
        val d = Decoder(data, limit)
        try {
            if (!raw) {
                if (data.size < 2) return ByteArray(0)
                val cmf = data.u8(0); val flg = data.u8(1)
                if (cmf and 0x0F != 8 || (cmf * 256 + flg) % 31 != 0) throw DataException("incorrect header check")
                if (flg and 0x20 != 0) throw DataException("a preset dictionary is needed")
                d.pos = 2
            }
            d.run()
        } catch (e: DataException) {
            if (d.outLen == 0) throw e
        } catch (e: End) {
            // cut short, or past the limit: what was decoded stands
        }
        return d.out.copyOf(d.outLen)
    }

    private class End : Exception()

    private class Decoder(private val input: ByteArray, private val limit: Int) {
        var pos = 0
        private var bits = 0L
        private var count = 0
        var out = ByteArray(maxOf(1024, minOf(input.size * 4, 1 shl 26)))
        var outLen = 0

        /** [n] (up to 32) bits are there to take; false at the end of the input. */
        private fun need(n: Int): Boolean {
            while (count < n) {
                if (pos >= input.size) return false
                bits = bits or ((input[pos++].toLong() and 0xFF) shl count); count += 8
            }
            return true
        }

        private fun take(n: Int): Int {
            if (n == 0) return 0
            if (!need(n)) throw End()
            val v = (bits and ((1L shl n) - 1)).toInt()
            bits = bits ushr n; count -= n
            return v
        }

        private fun room(n: Int) {
            if (outLen + n > out.size) {
                val want = maxOf(out.size.toLong() * 2, outLen.toLong() + n)
                if (want > Int.MAX_VALUE - 8) throw End()
                out = out.copyOf(want.toInt())
            }
        }

        fun run() {
            do {
                val last = take(1)
                when (take(2)) {
                    0 -> stored()
                    1 -> codes(FIXED_LIT, FIXED_DIST)
                    2 -> dynamic()
                    else -> throw DataException("invalid block type")
                }
                if (outLen > limit) throw End()
            } while (last == 0)
        }

        private fun stored() {
            // To the byte boundary: the rest of this byte goes, whole bytes read ahead go back.
            pos -= count / 8; bits = 0; count = 0
            if (pos + 4 > input.size) throw End()
            val len = input.u8(pos) or (input.u8(pos + 1) shl 8)
            val nlen = input.u8(pos + 2) or (input.u8(pos + 3) shl 8)
            if (len != nlen.inv() and 0xFFFF) throw DataException("invalid stored block lengths")
            pos += 4
            val n = minOf(len, input.size - pos)
            room(n); input.copyInto(out, outLen, pos, pos + n); outLen += n; pos += n
            if (n < len) throw End()
        }

        /** The next symbol of [h]. */
        private fun symbol(h: Huffman): Int {
            if (!need(h.maxLen)) {
                // Near the end of the input: the code may still be shorter than the longest.
                if (count == 0) throw End()
            }
            val e = h.table[(bits and h.mask.toLong()).toInt()]
            val len = e and 0xF
            if (len == 0 || len > count) { if (len == 0) throw DataException("invalid code") else throw End() }
            bits = bits ushr len; count -= len
            return e ushr 4
        }

        private fun codes(lit: Huffman, dist: Huffman) {
            while (true) {
                val s = symbol(lit)
                if (s < 256) {
                    if (outLen == out.size) room(1)
                    out[outLen++] = s.toByte()
                } else if (s == 256) {
                    return
                } else {
                    val k = s - 257
                    if (k >= 29) throw DataException("invalid literal/length code")
                    val len = LBASE[k] + take(LEXT[k])
                    val dk = symbol(dist)
                    if (dk >= 30) throw DataException("invalid distance code")
                    val d = DBASE[dk] + take(DEXT[dk])
                    if (d > outLen) throw DataException("invalid distance too far back")
                    room(len)
                    var from = outLen - d
                    if (d >= len) { out.copyInto(out, outLen, from, from + len); outLen += len }
                    else repeat(len) { out[outLen++] = out[from++] }
                    if (outLen > limit) throw End()
                }
            }
        }

        private fun dynamic() {
            val nlit = take(5) + 257; val ndist = take(5) + 1; val ncode = take(4) + 4
            if (nlit > 286 || ndist > 30) throw DataException("too many length or distance symbols")
            val cl = IntArray(19)
            for (i in 0 until ncode) cl[ORDER[i]] = take(3)
            val clh = Huffman.of(cl) ?: throw DataException("invalid code lengths set")
            val lengths = IntArray(nlit + ndist)
            var i = 0
            while (i < lengths.size) {
                val s = symbol(clh)
                when {
                    s < 16 -> lengths[i++] = s
                    else -> {
                        val (v, n) = when (s) {
                            16 -> { if (i == 0) throw DataException("invalid bit length repeat"); lengths[i - 1] to 3 + take(2) }
                            17 -> 0 to 3 + take(3)
                            else -> 0 to 11 + take(7)
                        }
                        if (i + n > lengths.size) throw DataException("invalid bit length repeat")
                        repeat(n) { lengths[i++] = v }
                    }
                }
            }
            if (lengths[256] == 0) throw DataException("invalid code -- missing end-of-block")
            val lit = Huffman.of(lengths.copyOfRange(0, nlit)) ?: throw DataException("invalid literal/lengths set")
            val dist = Huffman.of(lengths.copyOfRange(nlit, nlit + ndist)) ?: throw DataException("invalid distances set")
            codes(lit, dist)
        }
    }

    /** A canonical Huffman code as a table indexed by the next [maxLen] bits (low bit first): symbol shl 4 or length. */
    private class Huffman(val table: IntArray, val maxLen: Int) {
        val mask = (1 shl maxLen) - 1

        companion object {
            fun of(lengths: IntArray): Huffman? {
                val maxLen = lengths.maxOrNull()?.takeIf { it > 0 } ?: return Huffman(IntArray(2), 1)
                val count = IntArray(16)
                for (l in lengths) count[l]++
                count[0] = 0
                // Over-subscribed codes are bad; incomplete ones are allowed (a single distance code).
                var left = 1
                for (l in 1..15) { left = left shl 1; left -= count[l]; if (left < 0) return null }
                val next = IntArray(16)
                var code = 0
                for (l in 1..15) { code = (code + count[l - 1]) shl 1; next[l] = code }
                val table = IntArray(1 shl maxLen)
                for ((sym, len) in lengths.withIndex()) {
                    if (len == 0) continue
                    val c = next[len]++
                    // The code's bits reversed (Deflate sends codes most significant bit first).
                    var r = 0
                    for (b in 0 until len) r = r or (((c ushr b) and 1) shl (len - 1 - b))
                    val entry = (sym shl 4) or len
                    var k = r
                    while (k < table.size) { table[k] = entry; k += 1 shl len }
                }
                return Huffman(table, maxLen)
            }
        }
    }

    private val ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
    private val LBASE = intArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
    private val LEXT = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
    private val DBASE = intArrayOf(1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577)
    private val DEXT = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)
    private val FIXED_LIT = Huffman.of(IntArray(288) { when { it < 144 -> 8; it < 256 -> 9; it < 280 -> 7; else -> 8 } })!!
    private val FIXED_DIST = Huffman.of(IntArray(30) { 5 })!!
}
