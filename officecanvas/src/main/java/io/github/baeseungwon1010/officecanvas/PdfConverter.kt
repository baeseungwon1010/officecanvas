package io.github.baeseungwon1010.officecanvas

import io.github.baeseungwon1010.officecanvas.base.ByteSink
import io.github.baeseungwon1010.officecanvas.base.MappedSource
import io.github.baeseungwon1010.officecanvas.convert.PdfConversion
import io.github.baeseungwon1010.officecanvas.pdf.PdfCrypt
import io.github.baeseungwon1010.officecanvas.pdf.PdfDocument
import io.github.baeseungwon1010.officecanvas.util.Limits
import java.io.File
import java.io.OutputStream

/**
 * Turns a PDF into an editable document: its text read with each font's encoding,
 * rebuilt into paragraphs (alignment, indents, spacing, fonts, sizes, weights and
 * colors), tables (from the PDF's rulings, with merged cells, borders and shading),
 * and pictures, page by page in reading order. Scanned pages without a text layer
 * come out as their pictures.
 *
 * ```
 * PdfConverter.convert(pdf, File(dir, "out.docx"), ConvertFormat.DOCX)
 * ```
 *
 * Conversion runs on the calling thread. Android's graphics draw the PDF's drawings as
 * pictures and lay the document out once more to keep each PDF page to one page;
 * without them (a plain JVM) both are left out.
 */
object PdfConverter {

    /** Documents longer than this are converted up to this many pages. */
    const val MAX_PAGES = Limits.MAX_PAGES

    /**
     * Converts [pdf] into [output] in [format].
     *
     * @return the number of pages converted.
     * @throws OfficeCanvasException if the file isn't a PDF, needs a password, or is damaged beyond reading.
     */
    @JvmStatic
    fun convert(pdf: File, output: File, format: ConvertFormat): Int {
        val tmp = File(output.parentFile, output.name + ".part")
        try {
            val pages = tmp.outputStream().buffered().use { convert(pdf, it, format) }
            if (output.exists()) output.delete()
            if (!tmp.renameTo(output)) { tmp.copyTo(output, overwrite = true); tmp.delete() }
            return pages
        } finally {
            tmp.delete()
        }
    }

    /** Converts [pdf], writing the document to [output] (which is left open). */
    @JvmStatic
    fun convert(pdf: File, output: OutputStream, format: ConvertFormat): Int {
        try {
            return PdfConversion.convert(MappedSource(pdf), ByteSink { b, off, len -> output.write(b, off, len) }, format).also { output.flush() }
        } catch (e: OfficeCanvasException) {
            throw e
        } catch (e: PdfConversion.NoPagesException) {
            throw OfficeCanvasException("${pdf.name} has no pages", e)
        } catch (e: PdfCrypt.PasswordException) {
            throw OfficeCanvasException("${pdf.name} needs a password to open", e)
        } catch (e: PdfDocument.ParseException) {
            throw OfficeCanvasException("${pdf.name} isn't a readable PDF: ${e.message}", e)
        } catch (e: Exception) {
            throw OfficeCanvasException("could not convert ${pdf.name}: ${e.message}", e)
        } catch (e: OutOfMemoryError) {
            throw OfficeCanvasException("ran out of memory converting ${pdf.name}", e)
        } catch (e: StackOverflowError) {
            throw OfficeCanvasException("${pdf.name} is nested too deeply to convert", e)
        }
    }
}
