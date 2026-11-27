package io.github.baeseungwon1010.officecanvas.hwp

import io.github.baeseungwon1010.officecanvas.hwpx.HwpxDoc
import io.github.baeseungwon1010.officecanvas.ole.Ole2Reader
import io.github.baeseungwon1010.officecanvas.ole.open
import io.github.baeseungwon1010.officecanvas.util.SafeXml
import io.github.baeseungwon1010.officecanvas.util.readCapped
import java.io.File

internal fun HwpParser.parse(file: File): HwpxDoc {
    val ole = try {
        Ole2Reader.open(file)
    } catch (e: Ole2Reader.FormatException) {
        throw HwpParser.ParseException("not a .hwp: ${e.message}", e)
    }
    // The file stays open while pictures may be drawn (they are read from it
    // then); OfficeCanvas closes it through HwpxDoc.resources.
    var keep = false
    try {
        return parse(ole).also { keep = it.resources != null }
    } finally {
        if (!keep) ole.close()
    }
}

/** True when [file] is HWPML: XML whose root is `<HWPML>`. */
internal fun HwpmlParser.isHwpml(file: File): Boolean {
    val head = ByteArray(1024)
    val n = file.inputStream().use { it.read(head) }
    return isHwpml(head, n)
}

internal fun HwpmlParser.parse(file: File): HwpxDoc {
    val bytes = file.inputStream().use { it.readCapped(SafeXml.MAX_PART_BYTES) }
        ?: throw HwpmlParser.ParseException("the HWPML document is larger than ${SafeXml.MAX_PART_BYTES shr 20} MB")
    return parse(bytes)
}
