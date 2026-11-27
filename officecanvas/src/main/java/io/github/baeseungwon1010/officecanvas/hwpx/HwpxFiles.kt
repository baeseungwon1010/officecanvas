package io.github.baeseungwon1010.officecanvas.hwpx

import io.github.baeseungwon1010.officecanvas.util.openZip
import java.io.File

internal fun HwpxParser.parse(file: File): HwpxDoc = openZip(file).use { parse(it) }
