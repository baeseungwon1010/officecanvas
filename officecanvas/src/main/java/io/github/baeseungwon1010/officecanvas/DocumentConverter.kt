package io.github.baeseungwon1010.officecanvas

import io.github.baeseungwon1010.officecanvas.base.ByteSink
import io.github.baeseungwon1010.officecanvas.base.MappedSource
import io.github.baeseungwon1010.officecanvas.convert.DocConversion
import io.github.baeseungwon1010.officecanvas.docx.DocxParser
import io.github.baeseungwon1010.officecanvas.hwp.HwpParser
import io.github.baeseungwon1010.officecanvas.hwp.HwpmlParser
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxParser
import java.io.File
import java.io.OutputStream

/**
 * Turns a Word or Hangul document (.docx, .hwpx, .hwp) into another of them, or a PDF into
 * any of them (as [PdfConverter] does). The document is laid out as it is drawn and put back
 * together from its pages: paragraphs with their alignment, indents, spacing, fonts, sizes,
 * weights and colors; tables cell for cell, with merged cells, borders and shading; pictures;
 * the header and footer, with the page number as a field; shapes and equations as pictures.
 * Where the text only ran onto the next page it goes on; where the document broke the page,
 * the page breaks.
 *
 * ```
 * DocumentConverter.convert(File(dir, "report.hwp"), File(dir, "report.docx"), ConvertFormat.DOCX)
 * ```
 *
 * Not carried over yet: a text box's place (its text joins the flow),
 * footnotes as notes, and styles and list numbering as such (the text and its look are kept).
 * Conversion runs on the calling thread.
 */
object DocumentConverter {

    /** Documents longer than this are converted up to this many pages. */
    const val MAX_PAGES = DocConversion.MAX_PAGES

    /**
     * Converts [input] (a PDF, .docx, .hwpx or .hwp, told by its contents) into [output] in [format].
     *
     * @return the number of pages converted.
     * @throws OfficeCanvasException if the file is none of those, needs a password, or is damaged beyond reading.
     */
    @JvmStatic
    fun convert(input: File, output: File, format: ConvertFormat): Int {
        val tmp = File(output.parentFile, output.name + ".part")
        try {
            val pages = tmp.outputStream().buffered().use { convert(input, it, format) }
            if (output.exists()) output.delete()
            if (!tmp.renameTo(output)) { tmp.copyTo(output, overwrite = true); tmp.delete() }
            return pages
        } finally {
            tmp.delete()
        }
    }

    /** Converts [input], writing the document to [output] (which is left open). */
    @JvmStatic
    fun convert(input: File, output: OutputStream, format: ConvertFormat): Int {
        if (isPdf(input)) return PdfConverter.convert(input, output, format)
        try {
            return DocConversion.convert(MappedSource(input), ByteSink { b, off, len -> output.write(b, off, len) }, format).also { output.flush() }
        } catch (e: OfficeCanvasException) {
            throw e
        } catch (e: DocConversion.NotADocumentException) {
            throw OfficeCanvasException("${input.name}: ${e.message}", e)
        } catch (e: DocxParser.ParseException) {
            throw OfficeCanvasException("${input.name} isn't a readable Word document: ${e.message}", e)
        } catch (e: HwpxParser.ParseException) {
            throw OfficeCanvasException("${input.name} isn't a readable Hangul document: ${e.message}", e)
        } catch (e: HwpParser.ParseException) {
            throw OfficeCanvasException("${input.name} isn't a readable Hangul document: ${e.message}", e)
        } catch (e: HwpmlParser.ParseException) {
            throw OfficeCanvasException("${input.name} isn't a readable Hangul document: ${e.message}", e)
        } catch (e: Exception) {
            throw OfficeCanvasException("could not convert ${input.name}: ${e.message}", e)
        } catch (e: OutOfMemoryError) {
            throw OfficeCanvasException("ran out of memory converting ${input.name}", e)
        } catch (e: StackOverflowError) {
            throw OfficeCanvasException("${input.name} is nested too deeply to convert", e)
        }
    }

    /** A PDF: "%PDF-" in its first kilobyte (readers allow junk before it), and not a zip or OLE2 file. */
    private fun isPdf(f: File): Boolean {
        val head = ByteArray(1024)
        val n = f.inputStream().use { it.read(head) }
        if (n < 5 || head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() || head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte()) return false
        return head.decodeToString(0, n).contains("%PDF-")
    }
}
