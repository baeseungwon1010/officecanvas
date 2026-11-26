package io.github.baeseungwon1010.officecanvas.base

/** CRC-32 (the zip and PNG one, polynomial 0xEDB88320). */
internal class Crc32 {
    private var c = -1

    fun update(b: ByteArray, off: Int = 0, len: Int = b.size - off): Crc32 {
        var x = c
        for (i in off until off + len) x = TABLE[(x xor b[i].toInt()) and 0xFF] xor (x ushr 8)
        c = x
        return this
    }

    val value: Long get() = c.inv().toLong() and 0xFFFFFFFFL

    private companion object {
        val TABLE = IntArray(256) { n -> var x = n; repeat(8) { x = if (x and 1 != 0) (x ushr 1) xor 0xEDB88320.toInt() else x ushr 1 }; x }
    }
}
