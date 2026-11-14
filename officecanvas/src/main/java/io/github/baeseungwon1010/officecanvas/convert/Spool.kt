package io.github.baeseungwon1010.officecanvas.convert

import java.io.File
import java.io.Writer

/**
 * XML written out page by page to a temporary file, so a long document's body is
 * never in memory whole, then copied into the package with its marks filled in:
 * a mark is a name between two NULs, which XML text can't contain otherwise
 * (DocxWriter.esc drops them).
 */
internal class Spool {
    private var file: File? = null
    private var out: Writer? = null

    fun append(text: CharSequence) {
        if (text.isEmpty()) return
        val w = out ?: File.createTempFile("officecanvas-spool", ".xml").let { f ->
            file = f
            java.io.OutputStreamWriter(java.io.FileOutputStream(f), Charsets.UTF_8).buffered(1 shl 16).also { out = it }
        }
        w.append(text)
    }

    /** Writes what was spooled to [to], each mark replaced by its value in [marks] (unknown ones dropped). */
    fun copyTo(to: Writer, marks: Map<String, String>) {
        out?.close()
        out = null
        val f = file ?: return
        java.io.InputStreamReader(java.io.FileInputStream(f), Charsets.UTF_8).buffered(1 shl 16).use { r ->
            val mark = StringBuilder()
            var inMark = false
            val buf = CharArray(1 shl 14)
            while (true) {
                val n = r.read(buf)
                if (n < 0) break
                var start = 0
                for (i in 0 until n) {
                    if (buf[i] != '\u0000') continue
                    if (inMark) {
                        mark.append(buf, start, i - start).append('\u0000')
                        to.write(marks[mark.toString()] ?: "")
                        mark.setLength(0)
                    } else {
                        to.write(buf, start, i - start)
                        mark.append('\u0000')
                    }
                    inMark = !inMark
                    start = i + 1
                }
                if (inMark) mark.append(buf, start, n - start) else to.write(buf, start, n - start)
            }
        }
    }

    /** Drops the temporary file. */
    fun delete() {
        try { out?.close() } catch (e: java.io.IOException) { }
        out = null
        file?.delete()
        file = null
    }
}
