package io.github.baeseungwon1010.officecanvas.util

import io.github.baeseungwon1010.officecanvas.base.MappedSource
import io.github.baeseungwon1010.officecanvas.base.ZipArchive
import java.io.InputStream

/** Reads a whole stream, or null when it is longer than [limit] bytes. */
internal fun InputStream.readCapped(limit: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = read(buf)
        if (n < 0) break
        total += n
        if (total > limit) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** [file] opened as a zip, read where asked through a mapping of it. */
internal fun openZip(file: java.io.File): ZipArchive {
    val src = MappedSource(file)
    return try { ZipArchive(src) } catch (e: Throwable) { src.close(); throw e }
}
