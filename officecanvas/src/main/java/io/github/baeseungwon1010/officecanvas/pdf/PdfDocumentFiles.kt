package io.github.baeseungwon1010.officecanvas.pdf

import io.github.baeseungwon1010.officecanvas.base.MappedSource
import java.io.File

/** The PDF in [f], mapped, not read into memory. */
internal fun PdfDocument.Companion.open(f: File): PdfDocument = open(MappedSource(f))
