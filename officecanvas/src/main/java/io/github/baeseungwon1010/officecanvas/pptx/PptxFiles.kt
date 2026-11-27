package io.github.baeseungwon1010.officecanvas.pptx

import io.github.baeseungwon1010.officecanvas.slide.Deck
import io.github.baeseungwon1010.officecanvas.util.openZip
import java.io.File

internal fun PptxParser.parse(file: File): Deck = openZip(file).use { parse(it) }
