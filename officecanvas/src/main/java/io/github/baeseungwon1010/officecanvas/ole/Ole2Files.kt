package io.github.baeseungwon1010.officecanvas.ole

import io.github.baeseungwon1010.officecanvas.base.MappedSource
import io.github.baeseungwon1010.officecanvas.util.Limits
import java.io.File

/** Opens [file], reading only its header, FAT and directory; streams are read from
 *  a mapping of the file when asked for. Close the reader when done. */
internal fun Ole2Reader.Companion.open(file: File): Ole2Reader {
    if (file.length() > Limits.MAX_PPT_BYTES) throw Ole2Reader.FormatException("file too large: ${file.length()} bytes")
    val src = MappedSource(file)
    return try { Ole2Reader(src) } catch (e: Throwable) { src.close(); throw e }
}
