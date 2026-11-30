package io.github.baeseungwon1010.officecanvas.base

/**
 * Deflate (RFC 1951): matches found through hash chains, each block coded with its own
 * Huffman codes (or fixed ones, or stored, whichever is smallest). Raw, or with the zlib
 * wrapper (RFC 1950) for PDF and PNG streams.
 */
internal object Deflate {

    /**
     * [data] deflated. [fast] hashes only the ends of long matches: much faster on a picture's empty
     * rows, a little bigger on other repetitive data.
     */
    fun deflate(data: ByteArray, zlib: Boolean = false, fast: Boolean = false): ByteArray {
        // At once, from the array itself (a stream would copy it a piece at a time into its window).
        val out = BitWriter(data.size / 3 + 64)
        if (zlib) { out.byte(0x78); out.byte(0x9C) }
        Encoder(data, 0, data.size, out, last = true, fast).run()
        out.flush()
        if (zlib) out.bytes.be32(adler32(1L, data, 0, data.size))
        return out.bytes.toByteArray()
    }

    /** Adler-32 (RFC 1950) of [len] bytes at [off] continued from [adler]; the sums are taken modulo 65521 only every 5552 bytes, as zlib does. */
    fun adler32(adler: Long, x: ByteArray, off: Int, len: Int): Long {
        var a = adler and 0xFFFF; var b = adler ushr 16
        var i = off
        val end = off + len
        while (i < end) {
            val stop = minOf(end, i + 5552)
            while (i < stop) { a += x[i++].toInt() and 0xFF; b += a }
            a %= 65521; b %= 65521
        }
        return (b shl 16) or a
    }

    class BitWriter(initial: Int) {
        val bytes = ByteBuilder(initial)
        private var acc = 0L
        private var n = 0
        fun bits(v: Int, len: Int) {
            acc = acc or ((v.toLong() and ((1L shl len) - 1)) shl n); n += len
            while (n >= 8) { bytes.write((acc and 0xFF).toInt()); acc = acc ushr 8; n -= 8 }
        }
        /** A Huffman code, sent most significant bit first. */
        fun code(c: Int, len: Int) { var r = 0; for (i in 0 until len) r = r or (((c ushr i) and 1) shl (len - 1 - i)); bits(r, len) }
        fun flush() { if (n > 0) { bytes.write((acc and 0xFF).toInt()); acc = 0; n = 0 } }
        fun byte(b: Int) = bytes.write(b)
    }

    const val WINDOW = 32768
    private const val MIN_MATCH = 3
    private const val MAX_MATCH = 258
    private const val HASH_BITS = 15
    private const val MAX_CHAIN = 64
    private const val GOOD_ENOUGH = 128
    /** Matches longer than this have only their ends hashed, when fast. */
    private const val LONG_MATCH = 32
    /** Symbols in a block before it is coded. */
    private const val BLOCK_SYMBOLS = 1 shl 15

    /** Codes [data] from [start] to [end], with the bytes before [start] (up to a window) to match against. */
    class Encoder(val data: ByteArray, private val start: Int, private val end: Int, val out: BitWriter, private val last: Boolean, private val fast: Boolean = false) {
        // Tables no bigger than the data needs: a document may have hundreds of small pictures to deflate.
        private val span = (end - maxOf(0, start - WINDOW)).coerceAtLeast(1)
        private val hashBits = (32 - (span - 1).countLeadingZeroBits()).coerceIn(8, HASH_BITS)
        private val head = IntArray(1 shl hashBits).also { it.fill(-1) }
        // (Positions in reach are fewer than this apart, so none share a slot.)
        private val prevMask = minOf(WINDOW, 1 shl (32 - (span - 1).countLeadingZeroBits())) - 1
        private val prev = IntArray(prevMask + 1)
        // A block's symbols: a literal byte, or (length, distance) with length >= 3.
        private val cap = minOf(BLOCK_SYMBOLS, end - start + 1)
        private val lit = IntArray(cap)
        private val dist = IntArray(cap)
        private var nsym = 0
        private var blockStart = start

        // Multiplicative, so a short table still mixes all three bytes.
        private fun hash(i: Int) = (((data.u8(i) shl 16) or (data.u8(i + 1) shl 8) or data.u8(i + 2)) * -0x61c88647) ushr (32 - hashBits)

        private fun insert(i: Int) {
            if (i + 2 >= end) return
            val h = hash(i)
            prev[i and prevMask] = head[h]
            head[h] = i
        }

        fun run() {
            for (k in maxOf(0, start - WINDOW) until start) insert(k)
            var i = start
            val n = end
            while (i < n) {
                var bestLen = 0; var bestDist = 0
                if (i + MIN_MATCH <= n) {
                    var cand = head[hash(i)]
                    var chain = MAX_CHAIN
                    val maxLen = minOf(MAX_MATCH, n - i)
                    while (cand >= 0 && i - cand <= WINDOW && chain-- > 0) {
                        if (data[cand + bestLen] == data[i + bestLen]) {
                            var l = 0
                            while (l < maxLen && data[cand + l] == data[i + l]) l++
                            if (l > bestLen) { bestLen = l; bestDist = i - cand; if (l >= GOOD_ENOUGH || l == maxLen) break }
                        }
                        val p = prev[cand and prevMask]
                        if (p >= cand) break
                        cand = p
                    }
                }
                if (bestLen >= MIN_MATCH) {
                    lit[nsym] = bestLen; dist[nsym] = bestDist; nsym++
                    if (!fast || bestLen <= LONG_MATCH) for (k in 0 until bestLen) insert(i + k)
                    else { for (k in 0 until 4) insert(i + k); for (k in bestLen - 4 until bestLen) insert(i + k) }
                    i += bestLen
                } else {
                    lit[nsym] = data.u8(i); dist[nsym] = 0; nsym++
                    insert(i); i++
                }
                if (nsym == BLOCK_SYMBOLS && i < n) { block(i, last = false); blockStart = i }
            }
            block(n, last = last)
        }

        private fun block(end: Int, last: Boolean) {
            if (nsym == 0 && !last) return
            val litFreq = IntArray(286); val distFreq = IntArray(30)
            for (k in 0 until nsym) {
                if (dist[k] == 0) litFreq[lit[k]]++ else { litFreq[257 + lenCode(lit[k])]++; distFreq[distCode(dist[k])]++ }
            }
            litFreq[256]++
            val litLen = lengths(litFreq, 15); val distLen = lengths(distFreq, 15)
            if (distLen.all { it == 0 }) distLen[0] = 1
            // The header of a dynamic block: code lengths run-length coded.
            var nlit = 286; while (nlit > 257 && litLen[nlit - 1] == 0) nlit--
            var ndist = 30; while (ndist > 1 && distLen[ndist - 1] == 0) ndist--
            val all = litLen.copyOf(nlit) + distLen.copyOf(ndist)
            val rle = ArrayList<IntArray>() // symbol, extra value
            var j = 0
            while (j < all.size) {
                val v = all[j]; var run = 1
                while (j + run < all.size && all[j + run] == v) run++
                var r = run
                if (v == 0) {
                    while (r >= 11) { val t = minOf(r, 138); rle += intArrayOf(18, t - 11); r -= t }
                    if (r >= 3) { rle += intArrayOf(17, r - 3); r = 0 }
                } else {
                    rle += intArrayOf(v, 0); r--
                    while (r >= 3) { val t = minOf(r, 6); rle += intArrayOf(16, t - 3); r -= t }
                }
                repeat(r) { rle += intArrayOf(v, 0) }
                j += run
            }
            val clFreq = IntArray(19); for (s in rle) clFreq[s[0]]++
            val clLen = lengths(clFreq, 7)
            var ncl = 19; while (ncl > 4 && clLen[ORDER[ncl - 1]] == 0) ncl--
            val litCode = codes(litLen); val distCode = codes(distLen); val clCode = codes(clLen)

            fun bodyBits(ll: IntArray, dl: IntArray): Long {
                var b = 0L
                for (s in 0 until 286) b += litFreq[s].toLong() * (ll[s] + if (s >= 257) LEXT[s - 257] else 0)
                for (s in 0 until 30) b += distFreq[s].toLong() * (dl[s] + DEXT[s])
                return b
            }
            val dynBits = 3 + 14 + ncl * 3L + rle.sumOf { (clLen[it[0]] + when (it[0]) { 16 -> 2; 17 -> 3; 18 -> 7; else -> 0 }).toLong() } + bodyBits(litLen, distLen)
            val fixedBits = 3 + bodyBits(FIXED_LIT_LEN, FIXED_DIST_LEN)
            val storedBytes = end - blockStart
            val storedBits = 3 + 7 + 32 + storedBytes * 8L + (storedBytes / 65535) * 40
            val bfinal = if (last) 1 else 0
            when {
                storedBits <= minOf(dynBits, fixedBits) -> {
                    var s = blockStart
                    do {
                        val len = minOf(65535, end - s)
                        val fin = if (last && s + len >= end) 1 else 0
                        out.bits(fin, 1); out.bits(0, 2); out.flush()
                        out.byte(len and 0xFF); out.byte(len ushr 8); out.byte(len.inv() and 0xFF); out.byte((len.inv() ushr 8) and 0xFF)
                        out.bytes.write(data, s, len)
                        s += len
                    } while (s < end)
                }
                fixedBits <= dynBits -> { out.bits(bfinal, 1); out.bits(1, 2); symbols(FIXED_LIT_CODE, FIXED_LIT_LEN, FIXED_DIST_CODE, FIXED_DIST_LEN) }
                else -> {
                    out.bits(bfinal, 1); out.bits(2, 2)
                    out.bits(nlit - 257, 5); out.bits(ndist - 1, 5); out.bits(ncl - 4, 4)
                    for (k in 0 until ncl) out.bits(clLen[ORDER[k]], 3)
                    for (s in rle) {
                        out.code(clCode[s[0]], clLen[s[0]])
                        when (s[0]) { 16 -> out.bits(s[1], 2); 17 -> out.bits(s[1], 3); 18 -> out.bits(s[1], 7) }
                    }
                    symbols(litCode, litLen, distCode, distLen)
                }
            }
            nsym = 0
        }

        private fun symbols(lc: IntArray, ll: IntArray, dc: IntArray, dl: IntArray) {
            for (k in 0 until nsym) {
                if (dist[k] == 0) out.code(lc[lit[k]], ll[lit[k]])
                else {
                    val c = lenCode(lit[k]); out.code(lc[257 + c], ll[257 + c]); out.bits(lit[k] - LBASE[c], LEXT[c])
                    val d = distCode(dist[k]); out.code(dc[d], dl[d]); out.bits(dist[k] - DBASE[d], DEXT[d])
                }
            }
            out.code(lc[256], ll[256])
        }
    }

    private fun lenCode(len: Int): Int = LEN_CODE[len]
    private fun distCode(d: Int): Int = if (d <= 256) DIST_CODE[d - 1] else DIST_CODE[256 + ((d - 1) ushr 7)]

    /** Code lengths for [freq] (Huffman's, then held to [limit] bits). */
    private fun lengths(freq: IntArray, limit: Int): IntArray {
        val len = IntArray(freq.size)
        val used = freq.indices.filter { freq[it] > 0 }
        if (used.isEmpty()) return len
        if (used.size == 1) { len[used[0]] = 1; return len }
        // Huffman's tree by repeatedly joining the two lightest.
        val n = used.size
        val weight = LongArray(2 * n); val parent = IntArray(2 * n) { -1 }
        for ((k, s) in used.withIndex()) weight[k] = freq[s].toLong()
        val heap = IntHeap(2 * n) { a, b -> weight[a].compareTo(weight[b]).let { if (it != 0) it else a.compareTo(b) } }
        for (k in 0 until n) heap.add(k)
        var next = n
        while (heap.size > 1) {
            val a = heap.poll(); val b = heap.poll()
            weight[next] = weight[a] + weight[b]; parent[a] = next; parent[b] = next
            heap.add(next++)
        }
        val depth = IntArray(n) { k -> var d = 0; var p = k; while (parent[p] >= 0) { p = parent[p]; d++ }; d }
        // Held to the limit: the counts per length shifted as zlib's and JPEG's encoders do.
        val count = IntArray(maxOf(limit, depth.maxOrNull()!!) + 2)
        for (d in depth) count[d]++
        for (l in count.size - 1 downTo limit + 1) {
            while (count[l] > 0) {
                var j = l - 2
                while (count[j] == 0) j--
                count[l] -= 2; count[l - 1]++; count[j + 1] += 2; count[j]--
            }
        }
        // Lengths to symbols: the most frequent get the shortest.
        val order = (0 until n).sortedWith(compareBy({ -freq[used[it]] }, { used[it] }))
        var k = 0
        for (l in 1..limit) repeat(count[l]) { len[used[order[k++]]] = l }
        return len
    }

    /** Canonical codes for [len]. */
    private fun codes(len: IntArray): IntArray {
        val count = IntArray(16); for (l in len) count[l]++
        count[0] = 0
        val next = IntArray(16); var code = 0
        for (l in 1..15) { code = (code + count[l - 1]) shl 1; next[l] = code }
        return IntArray(len.size) { if (len[it] == 0) 0 else next[len[it]]++ }
    }

    /** A small binary heap of ints by a comparator. */
    private class IntHeap(cap: Int, private val cmp: (Int, Int) -> Int) {
        private val a = IntArray(cap); var size = 0
        fun add(v: Int) { var i = size++; a[i] = v; while (i > 0) { val p = (i - 1) / 2; if (cmp(a[i], a[p]) >= 0) break; val t = a[i]; a[i] = a[p]; a[p] = t; i = p } }
        fun poll(): Int {
            val r = a[0]; a[0] = a[--size]; var i = 0
            while (true) {
                val l = 2 * i + 1; val rr = l + 1; var m = i
                if (l < size && cmp(a[l], a[m]) < 0) m = l
                if (rr < size && cmp(a[rr], a[m]) < 0) m = rr
                if (m == i) break
                val t = a[i]; a[i] = a[m]; a[m] = t; i = m
            }
            return r
        }
    }

    private val ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
    private val LBASE = intArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
    private val LEXT = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
    private val DBASE = intArrayOf(1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577)
    private val DEXT = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)
    /** The length code (0..28) of each match length up to 258. */
    private val LEN_CODE = IntArray(259) { len -> if (len < 3) 0 else { var c = 28; while (LBASE[c] > len) c--; c } }
    /** The distance code of each distance: distances 1..256 at [d - 1], and longer ones at [256 + (d - 1) / 128]. */
    private val DIST_CODE = IntArray(512).also { t ->
        fun code(d: Int): Int { var c = 29; while (DBASE[c] > d) c--; return c }
        for (d in 1..256) t[d - 1] = code(d)
        for (k in 2 until 256) t[256 + k] = code(k * 128 + 1)
    }
    private val FIXED_LIT_LEN = IntArray(286) { when { it < 144 -> 8; it < 256 -> 9; it < 280 -> 7; else -> 8 } }
    private val FIXED_DIST_LEN = IntArray(30) { 5 }
    private val FIXED_LIT_CODE = codes(FIXED_LIT_LEN + IntArray(2) { 8 }).copyOf(286)
    private val FIXED_DIST_CODE = codes(FIXED_DIST_LEN)
}

/** Deflates what is written to it into [sink] a piece at a time, so a long document is never in memory whole. */
internal class DeflateStream(private val sink: ByteSink, private val zlib: Boolean = false) : ByteSink {
    private val buf = ByteArray(Deflate.WINDOW + CHUNK)
    private var have = 0
    private var dict = 0
    private val out = Deflate.BitWriter(CHUNK / 2)
    private var a = 1
    private var b = 0
    private var started = false

    override fun write(b: ByteArray, off: Int, len: Int) {
        var o = off; var n = len
        while (n > 0) {
            val k = minOf(n, buf.size - have)
            b.copyInto(buf, have, o, o + k)
            adler(b, o, k)
            have += k; o += k; n -= k
            if (have == buf.size) code(last = false)
        }
    }

    fun finish() {
        code(last = true)
        out.flush()
        if (zlib) out.bytes.be32((b.toLong() shl 16) or a.toLong())
        drain()
    }

    private fun adler(x: ByteArray, off: Int, len: Int) {
        if (!zlib) return
        val r = Deflate.adler32((b.toLong() shl 16) or a.toLong(), x, off, len)
        a = (r and 0xFFFF).toInt(); b = (r ushr 16).toInt()
    }

    private fun code(last: Boolean) {
        if (!started) { started = true; if (zlib) { out.byte(0x78); out.byte(0x9C) } }
        Deflate.Encoder(buf, dict, have, out, last).run()
        drain()
        // The last window's bytes stay, for the next piece to match against.
        val keep = minOf(Deflate.WINDOW, have)
        buf.copyInto(buf, 0, have - keep, have)
        dict = keep; have = keep
    }

    private fun drain() { out.bytes.writeTo(sink); out.bytes.reset() }

    private companion object { const val CHUNK = 1 shl 20 }
}
