package io.github.baeseungwon1010.officecanvas.ppt

import io.github.baeseungwon1010.officecanvas.ole.Ole2Reader
import io.github.baeseungwon1010.officecanvas.ole.open
import io.github.baeseungwon1010.officecanvas.slide.Deck
import java.io.File

internal fun PptParser.parse(file: File): Deck {
    val ole = try {
        Ole2Reader.open(file)
    } catch (e: Ole2Reader.FormatException) {
        throw PptParser.ParseException("not a .ppt: ${e.message}", e)
    }
    // The file stays open while the deck's pictures may be drawn (they are read
    // from it then); OfficeCanvas closes it through Deck.resources.
    var keep = false
    try {
        return parse(ole).also { keep = it.resources != null }
    } finally {
        if (!keep) ole.close()
    }
}
