package io.github.baeseungwon1010.officecanvas.metafile

import io.github.baeseungwon1010.officecanvas.base.LeBuffer
import io.github.baeseungwon1010.officecanvas.base.le16
import io.github.baeseungwon1010.officecanvas.base.le32

/** The byte-level wrapping that makes Office's bare picture data into files a decoder reads. */
internal object MetaBytes {

    internal val PLACEABLE_KEY = 0x9AC6CDD7L.toInt()

    /** Wraps raw WMF bytes (header + records, no placeable header) with one, using [left]..[bottom] as the extent. */
    fun placeable(wmf: ByteArray, left: Int, top: Int, right: Int, bottom: Int): ByteArray {
        val out = LeBuffer(22 + wmf.size)
        out.putInt(PLACEABLE_KEY).putShort(0)
        out.putShort(left.toShort()).putShort(top.toShort()).putShort(right.toShort()).putShort(bottom.toShort())
        out.putShort(1440).putInt(0).putShort(0)
        out.put(wmf)
        return out.array()
    }

    /** A bare DIB with a BITMAPFILEHEADER prepended, or null if the header is implausible. */
    fun dibToBmp(dib: ByteArray): ByteArray? {
        if (dib.size < 40) return null
        val headerSize = dib.le32(0)
        if (headerSize < 40 || headerSize > dib.size) return null
        val bits = dib.le16(14)
        val compression = dib.le32(16)
        val used = dib.le32(32)
        val palette = if (used != 0) used else if (bits <= 8) 1 shl bits else 0
        val masks = if (compression == 3 && headerSize == 40) 12 else 0
        val offBits = 14 + headerSize + masks + palette * 4
        val out = LeBuffer(14 + dib.size)
        out.put('B'.code.toByte()).put('M'.code.toByte()).putInt(14 + dib.size).putInt(0).putInt(offBits)
        out.put(dib)
        return out.array()
    }
}
