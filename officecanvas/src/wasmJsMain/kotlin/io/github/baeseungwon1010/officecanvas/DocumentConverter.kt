package io.github.baeseungwon1010.officecanvas

import io.github.baeseungwon1010.officecanvas.base.ArraySource
import io.github.baeseungwon1010.officecanvas.base.ByteBuilder
import io.github.baeseungwon1010.officecanvas.convert.DocConversion

/**
 * Turns a Word or Hangul document (.docx, .hwpx, .hwp) into another of them in the browser, as
 * DocumentConverter does on Android, or a PDF into any of them. (Equations aren't drawn here yet.)
 */
object DocumentConverter {

    /** Documents longer than this are converted up to this many pages. */
    const val MAX_PAGES = DocConversion.MAX_PAGES

    /** The document [input] (a PDF, .docx, .hwpx or .hwp, told by its contents) in [format]. */
    fun convert(input: ByteArray, format: ConvertFormat): ByteArray {
        if (isPdf(input)) return PdfConverter.convert(input, format)
        val out = ByteBuilder(maxOf(1 shl 16, input.size))
        try {
            DocConversion.convert(ArraySource(input), out, format)
        } catch (e: DocConversion.NotADocumentException) {
            throw OfficeCanvasException(e.message ?: "not a Word or Hangul document", e)
        } catch (e: Exception) {
            throw OfficeCanvasException("could not convert the document: ${e.message}", e)
        }
        return out.toByteArray()
    }

    /**
     * The Word or Hangul document [input] (.docx, .hwpx or .hwp) as a PDF: its pages drawn as the
     * Android build draws them, text in the browser's fonts (selectable and searchable), pictures
     * for [dpi]. Equations are set as plain text, and only PNG and JPEG pictures are drawn.
     */
    fun toPdf(input: ByteArray, dpi: Int = 200): ByteArray {
        require(dpi in 36..1200) { "dpi must be 36..1200" }
        if (isPdf(input)) throw OfficeCanvasException("the file is a PDF already")
        val out = ByteBuilder(maxOf(1 shl 16, input.size))
        try {
            DocConversion.read(ArraySource(input)).use { src ->
                io.github.baeseungwon1010.officecanvas.pdf.DocumentPdf.write(src.doc, src.picture, io.github.baeseungwon1010.officecanvas.draw.WebText, out, dpi, MAX_PAGES)
            }
        } catch (e: DocConversion.NotADocumentException) {
            throw OfficeCanvasException(e.message ?: "not a Word or Hangul document", e)
        } catch (e: OfficeCanvasException) {
            throw e
        } catch (e: Exception) {
            throw OfficeCanvasException("could not write the PDF: ${e.message}", e)
        }
        return out.toByteArray()
    }

    /** A PDF: "%PDF-" in its first kilobyte, and not a zip or OLE2 file. */
    private fun isPdf(b: ByteArray): Boolean {
        if (b.size < 5 || b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() || b[0] == 0xD0.toByte() && b[1] == 0xCF.toByte()) return false
        return b.decodeToString(0, minOf(b.size, 1024)).contains("%PDF-")
    }
}
