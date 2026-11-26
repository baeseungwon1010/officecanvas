package io.github.baeseungwon1010.officecanvas

import io.github.baeseungwon1010.officecanvas.base.ArraySource
import io.github.baeseungwon1010.officecanvas.base.ByteBuilder
import io.github.baeseungwon1010.officecanvas.convert.PdfConversion
import io.github.baeseungwon1010.officecanvas.pdf.PdfCrypt
import io.github.baeseungwon1010.officecanvas.pdf.PdfDocument

/** Thrown when a document can't be converted: not a PDF, needing a password, or damaged beyond reading. */
class OfficeCanvasException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Turns a PDF into an editable document in the browser, as PdfConverter does on Android: its text,
 * paragraphs, tables and pictures, page by page. (Here vector drawings, CMYK or masked JPEGs, and
 * the layout check that keeps each PDF page to one page are left out for now.)
 */
object PdfConverter {

    /** Documents longer than this are converted up to this many pages. */
    const val MAX_PAGES = PdfConversion.MAX_PAGES

    /** The PDF [pdf] as a document in [format]. */
    fun convert(pdf: ByteArray, format: ConvertFormat): ByteArray {
        val out = ByteBuilder(maxOf(1 shl 16, pdf.size / 2))
        try {
            PdfConversion.convert(ArraySource(pdf), out, format)
        } catch (e: PdfConversion.NoPagesException) {
            throw OfficeCanvasException("the PDF has no pages", e)
        } catch (e: PdfCrypt.PasswordException) {
            throw OfficeCanvasException("the PDF needs a password to open", e)
        } catch (e: PdfDocument.ParseException) {
            throw OfficeCanvasException("not a readable PDF: ${e.message}", e)
        } catch (e: Exception) {
            throw OfficeCanvasException("could not convert the PDF: ${e.message}", e)
        }
        return out.toByteArray()
    }
}
