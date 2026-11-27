package io.github.baeseungwon1010.officecanvas.base

/** The part of java.util.BitSet the readers use: bits that grow as they are set. */
internal class BitSet {
    private var words = LongArray(1)

    operator fun get(i: Int): Boolean = i >= 0 && (i ushr 6) < words.size && words[i ushr 6] and (1L shl i) != 0L

    fun set(i: Int) {
        require(i >= 0) { "negative bit index $i" }
        val w = i ushr 6
        if (w >= words.size) words = words.copyOf(maxOf(w + 1, words.size * 2))
        words[w] = words[w] or (1L shl i)
    }
}
