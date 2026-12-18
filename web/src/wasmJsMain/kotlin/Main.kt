import io.github.baeseungwon1010.officecanvas.ConvertFormat
import io.github.baeseungwon1010.officecanvas.DocumentConverter
import io.github.baeseungwon1010.officecanvas.OfficeCanvasException
import io.github.baeseungwon1010.officecanvas.PdfConverter

// Bytes cross between JavaScript and WebAssembly four at a time, through a DataView.
@JsFun("(a) => new DataView(a.buffer, a.byteOffset, a.byteLength)")
private external fun view(a: JsAny): JsAny
@JsFun("(a) => a.length")
private external fun length(a: JsAny): Int
@JsFun("(v, i) => v.getInt32(i, true)")
private external fun int32(v: JsAny, i: Int): Int
@JsFun("(v, i) => v.getUint8(i)")
private external fun uint8(v: JsAny, i: Int): Int
@JsFun("(n) => new Uint8Array(n)")
private external fun newBytes(n: Int): JsAny
@JsFun("(v, i, x) => v.setInt32(i, x, true)")
private external fun setInt32(v: JsAny, i: Int, x: Int)
@JsFun("(v, i, x) => v.setUint8(i, x)")
private external fun setUint8(v: JsAny, i: Int, x: Int)

private fun bytesOf(a: JsAny): ByteArray {
    val n = length(a); val v = view(a)
    val b = ByteArray(n)
    var i = 0
    while (i + 4 <= n) {
        val x = int32(v, i)
        b[i] = x.toByte(); b[i + 1] = (x shr 8).toByte(); b[i + 2] = (x shr 16).toByte(); b[i + 3] = (x shr 24).toByte()
        i += 4
    }
    while (i < n) { b[i] = uint8(v, i).toByte(); i++ }
    return b
}

private fun jsBytes(b: ByteArray): JsAny {
    val a = newBytes(b.size); val v = view(a)
    var i = 0
    while (i + 4 <= b.size) {
        setInt32(v, i, (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or ((b[i + 2].toInt() and 0xFF) shl 16) or (b[i + 3].toInt() shl 24))
        i += 4
    }
    while (i < b.size) { setUint8(v, i, b[i].toInt() and 0xFF); i++ }
    return a
}

/**
 * A PDF (Uint8Array) converted into a document (Uint8Array) in [format]: "docx", "hwpx" or "hwp";
 * or, when it can't be, the reason as a string. (An exception thrown here would reach JavaScript
 * without its message.)
 */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun convertPdf(pdf: JsAny, format: String): JsAny {
    val f = when (format.lowercase()) { "docx" -> ConvertFormat.DOCX; "hwpx" -> ConvertFormat.HWPX; "hwp" -> ConvertFormat.HWP; else -> return "unknown format: $format".toJsString() }
    val out = try {
        PdfConverter.convert(bytesOf(pdf), f)
    } catch (e: OfficeCanvasException) {
        return (e.message ?: "could not convert the PDF").toJsString()
    } catch (e: Throwable) {
        return "could not convert the PDF: ${e.message ?: e::class.simpleName}".toJsString()
    }
    return jsBytes(out)
}

/**
 * A document (Uint8Array: a PDF, .docx, .hwpx or .hwp) converted into [format], as [convertPdf]
 * does a PDF, or a Word or Hangul document into "pdf"; or, when it can't be, the reason as a string.
 */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun convertDocument(input: JsAny, format: String): JsAny {
    val f = when (format.lowercase()) { "docx" -> ConvertFormat.DOCX; "hwpx" -> ConvertFormat.HWPX; "hwp" -> ConvertFormat.HWP; "pdf" -> null; else -> return "unknown format: $format".toJsString() }
    val out = try {
        if (f == null) DocumentConverter.toPdf(bytesOf(input)) else DocumentConverter.convert(bytesOf(input), f)
    } catch (e: OfficeCanvasException) {
        return (e.message ?: "could not convert the document").toJsString()
    } catch (e: Throwable) {
        return "could not convert the document: ${e.message ?: e::class.simpleName}".toJsString()
    }
    return jsBytes(out)
}

fun main() {}
