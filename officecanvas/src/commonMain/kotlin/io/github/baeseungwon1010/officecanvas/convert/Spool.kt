package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.base.ByteSink
import io.github.baeseungwon1010.officecanvas.base.TempStore
import io.github.baeseungwon1010.officecanvas.base.tempStore

/**
 * XML written out page by page to temporary storage (a file on Android), so a long document's
 * body is never in memory whole, then copied into the package with its marks filled in: a mark
 * is a name between two NULs, which XML text can't contain otherwise (DocxWriter.esc drops them).
 */
internal class Spool {
    private var store: TempStore? = null

    fun append(text: CharSequence) {
        if (text.isEmpty()) return
        val s = store ?: tempStore().also { store = it }
        val b = text.toString().encodeToByteArray()
        s.sink.write(b, 0, b.size)
    }

    /** Writes what was spooled to [to] as UTF-8, each mark replaced by its value in [marks] (unknown ones dropped). */
    fun copyTo(to: ByteSink, marks: Map<String, String>) {
        val s = store ?: return
        // A NUL is one byte in UTF-8 and in no other character's bytes, so marks are found in the bytes.
        val mark = io.github.baeseungwon1010.officecanvas.base.ByteBuilder(32)
        var inMark = false
        s.copyTo { buf, n ->
            var start = 0
            for (i in 0 until n) {
                if (buf[i].toInt() != 0) continue
                if (inMark) {
                    mark.write(buf, start, i - start)
                    val value = marks["\u0000" + mark.decodeUtf8() + "\u0000"] ?: ""
                    val v = value.encodeToByteArray(); to.write(v, 0, v.size)
                    mark.reset()
                } else to.write(buf, start, i - start)
                inMark = !inMark
                start = i + 1
            }
            if (inMark) mark.write(buf, start, n - start) else to.write(buf, start, n - start)
        }
    }

    /** Drops the temporary storage. */
    fun delete() {
        store?.delete()
        store = null
    }
}
