package io.github.baeseungwon1010.officecanvas.docx

import io.github.baeseungwon1010.officecanvas.hwpx.HwpxDoc
import io.github.baeseungwon1010.officecanvas.util.openZip
import java.io.File

internal fun DocxParser.parse(file: File): HwpxDoc {
    val zip = try { openZip(file) } catch (e: Exception) { throw DocxParser.ParseException("not a .docx: ${e.message}") }
    var keep = false
    try {
        return parse(zip).also { keep = true }
    } finally {
        if (!keep) zip.close()
    }
}
