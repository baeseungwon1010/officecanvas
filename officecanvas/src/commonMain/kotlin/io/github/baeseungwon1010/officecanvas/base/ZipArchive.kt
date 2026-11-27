package io.github.baeseungwon1010.officecanvas.base

/**
 * A zip file read from its central directory (what java.util.zip.ZipFile does): entries by name,
 * each read whole up to a limit, stored or deflated. ZIP64 sizes and offsets are read too.
 * For files from other people: entries are capped in number, and an entry whose data would run
 * past the file, or that is encrypted or compressed some other way, reads as nothing.
 */
internal class ZipArchive(private val src: ByteSource) : AutoCloseable {

    class ZipException(message: String) : Exception(message)

    class Entry internal constructor(
        val name: String, val method: Int, val flags: Int,
        val compressedSize: Long, val size: Long, internal val localOffset: Long
    ) {
        val isDirectory get() = name.endsWith("/")
    }

    private val list = ArrayList<Entry>()
    private val byName = HashMap<String, Entry>()

    init { readDirectory() }

    fun entries(): List<Entry> = list

    /** The entry named [name] (the first of that name), or null. */
    fun getEntry(name: String): Entry? = byName[name]

    /** [entry]'s bytes; null when they are more than [limit], or can't be read. */
    fun readCapped(entry: Entry, limit: Int): ByteArray? {
        if (entry.flags and 1 != 0) return null // encrypted
        val at = entry.localOffset
        if (at < 0 || at + 30 > src.size || u32(at.toInt()) != 0x04034b50L) return null
        val start = at + 30 + u16(at.toInt() + 26) + u16(at.toInt() + 28)
        val csize = entry.compressedSize
        if (start + csize > src.size || csize > Int.MAX_VALUE - 8) return null
        return when (entry.method) {
            0 -> if (csize > limit) null else src.copy(start.toInt(), csize.toInt())
            8 -> try {
                val out = Inflate.inflate(src.copy(start.toInt(), csize.toInt()), raw = true, limit = limit)
                if (out.size > limit) null else out
            } catch (e: Inflate.DataException) { null }
            else -> null
        }
    }

    override fun close() = src.close()

    private fun u16(i: Int): Int = (src[i].toInt() and 0xFF) or ((src[i + 1].toInt() and 0xFF) shl 8)
    private fun u32(i: Int): Long = (u16(i).toLong()) or (u16(i + 2).toLong() shl 16)
    private fun u64(i: Int): Long = u32(i) or (u32(i + 4) shl 32)

    private fun readDirectory() {
        val n = src.size
        if (n < 22) throw ZipException("not a zip file")
        // The end of central directory record: at the end, after a comment of up to 64 KB.
        var eocd = -1
        var i = n - 22
        val stop = maxOf(0, n - 22 - 65535)
        while (i >= stop) { if (src[i].toInt() == 0x50 && u32(i) == 0x06054b50L) { eocd = i; break }; i-- }
        if (eocd < 0) throw ZipException("not a zip file")
        var count = u16(eocd + 10).toLong()
        var dirSize = u32(eocd + 12)
        var dirOffset = u32(eocd + 16)
        // ZIP64: a locator just before, pointing at the ZIP64 end record.
        if (eocd >= 20 && u32(eocd - 20) == 0x07064b50L) {
            val z = u64(eocd - 12)
            if (z in 0..(n - 56L) && u32(z.toInt()) == 0x06064b50L) {
                count = u64(z.toInt() + 32); dirSize = u64(z.toInt() + 40); dirOffset = u64(z.toInt() + 48)
            }
        }
        if (count > MAX_ENTRIES || dirOffset < 0 || dirOffset + dirSize > n) throw ZipException("bad central directory")
        var p = dirOffset.toInt()
        for (k in 0 until count) {
            if (p + 46 > n || u32(p) != 0x02014b50L) throw ZipException("bad central directory entry")
            val flags = u16(p + 8); val method = u16(p + 10)
            var csize = u32(p + 20); var size = u32(p + 24)
            val nameLen = u16(p + 28); val extraLen = u16(p + 30); val commentLen = u16(p + 32)
            var offset = u32(p + 42)
            if (p + 46 + nameLen + extraLen > n) throw ZipException("bad central directory entry")
            val nameBytes = src.copy(p + 46, nameLen)
            val name = if (flags and 0x800 != 0) nameBytes.decodeToString() else cp437(nameBytes)
            // ZIP64 extra field: the sizes and offset that didn't fit, in that order.
            var e = p + 46 + nameLen
            val extraEnd = e + extraLen
            while (e + 4 <= extraEnd) {
                val id = u16(e); val len = u16(e + 2)
                if (id == 1) {
                    var q = e + 4
                    if (size == 0xFFFFFFFFL && q + 8 <= e + 4 + len) { size = u64(q); q += 8 }
                    if (csize == 0xFFFFFFFFL && q + 8 <= e + 4 + len) { csize = u64(q); q += 8 }
                    if (offset == 0xFFFFFFFFL && q + 8 <= e + 4 + len) { offset = u64(q) }
                }
                e += 4 + len
            }
            val entry = Entry(name, method, flags, csize, size, offset)
            list += entry
            if (name !in byName) byName[name] = entry
            p += 46 + nameLen + extraLen + commentLen
        }
    }

    /** Names without the UTF-8 flag: ASCII as it is, other bytes as code page 437 has them. */
    private fun cp437(b: ByteArray): String {
        if (b.all { it >= 0 }) return b.decodeToString()
        return CharArray(b.size) { val c = b[it].toInt() and 0xFF; if (c < 0x80) c.toChar() else CP437_HIGH[c - 0x80] }.concatToString()
    }

    private companion object {
        const val MAX_ENTRIES = 200_000L
        const val CP437_HIGH = "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■ "
    }
}
