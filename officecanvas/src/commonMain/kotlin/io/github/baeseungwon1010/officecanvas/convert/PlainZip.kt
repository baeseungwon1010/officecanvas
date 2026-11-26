package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.base.ByteBuilder
import io.github.baeseungwon1010.officecanvas.base.ByteSink
import io.github.baeseungwon1010.officecanvas.base.Crc32
import io.github.baeseungwon1010.officecanvas.base.Deflate
import io.github.baeseungwon1010.officecanvas.base.DeflateStream
import io.github.baeseungwon1010.officecanvas.base.tempStore

/**
 * A zip writer that puts each entry's sizes and CRC in its local header, with no
 * data descriptors and no flags, as Hangul writes its packages: some readers of
 * .hwpx (LibreOffice's H2Orestart among them) refuse the data descriptors that
 * java.util.zip.ZipOutputStream writes after every compressed entry.
 */
internal class PlainZip(private val out: ByteSink) {

    private class Central(val name: ByteArray, val method: Int, val crc: Long, val csize: Long, val size: Long, val offset: Long)

    private val entries = ArrayList<Central>()
    private var offset = 0L

    fun add(name: String, data: ByteArray, compress: Boolean = true) {
        val crc = Crc32().update(data).value
        val body = if (compress) Deflate.deflate(data) else data
        // A compressed entry no smaller than the data is stored as it is.
        val stored = !compress || body.size >= data.size
        val payload = if (stored) data else body
        val method = if (stored) 0 else 8
        val header = header(name, stored, method, crc, payload.size.toLong(), data.size.toLong())
        header.writeTo(out)
        out.write(payload, 0, payload.size)
        entries += Central(name.encodeToByteArray(), method, crc, payload.size.toLong(), data.size.toLong(), offset)
        offset += header.size + payload.size
    }

    /**
     * Adds an entry that [write] writes, deflated into temporary storage first (the local
     * header needs the sizes and CRC before the data), so it is never in memory whole on Android.
     */
    fun addStreamed(name: String, write: (ByteSink) -> Unit) {
        val tmp = tempStore()
        try {
            val crc = Crc32()
            var size = 0L
            val z = DeflateStream(tmp.sink)
            write(ByteSink { b, off, len -> crc.update(b, off, len); size += len; z.write(b, off, len) })
            z.finish()
            val csize = tmp.size
            val header = header(name, false, 8, crc.value, csize, size)
            header.writeTo(out)
            tmp.copyTo { b, n -> out.write(b, 0, n) }
            entries += Central(name.encodeToByteArray(), 8, crc.value, csize, size, offset)
            offset += header.size + csize
        } finally {
            tmp.delete()
        }
    }

    private fun header(name: String, stored: Boolean, method: Int, crc: Long, csize: Long, size: Long): ByteBuilder {
        val nameBytes = name.encodeToByteArray()
        val h = ByteBuilder(30 + nameBytes.size)
        h.le32(0x04034b50); h.le16(if (stored) 10 else 20); h.le16(0); h.le16(method)
        h.le16(0); h.le16(0x21) // time 00:00:00, date 1980-01-01, as Hangul writes
        h.le32(crc); h.le32(csize); h.le32(size)
        h.le16(nameBytes.size); h.le16(0)
        h.write(nameBytes)
        return h
    }

    fun finish() {
        val dir = ByteBuilder()
        for (e in entries) {
            dir.le32(0x02014b50); dir.le16(20); dir.le16(if (e.method == 0) 10 else 20); dir.le16(0); dir.le16(e.method)
            dir.le16(0); dir.le16(0x21)
            dir.le32(e.crc); dir.le32(e.csize); dir.le32(e.size)
            dir.le16(e.name.size); dir.le16(0); dir.le16(0); dir.le16(0); dir.le16(0); dir.le32(0); dir.le32(e.offset)
            dir.write(e.name)
        }
        dir.writeTo(out)
        val end = ByteBuilder()
        end.le32(0x06054b50); end.le16(0); end.le16(0); end.le16(entries.size); end.le16(entries.size)
        end.le32(dir.size.toLong()); end.le32(offset); end.le16(0)
        end.writeTo(out)
    }
}
