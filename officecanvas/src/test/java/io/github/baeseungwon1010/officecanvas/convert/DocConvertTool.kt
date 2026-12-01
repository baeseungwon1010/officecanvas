package io.github.baeseungwon1010.officecanvas.convert

import io.github.baeseungwon1010.officecanvas.ConvertFormat
import io.github.baeseungwon1010.officecanvas.DocumentConverter
import io.github.baeseungwon1010.officecanvas.base.MappedSource
import io.github.baeseungwon1010.officecanvas.hwpx.HwpxElement
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Not a test: converts each .docx, .hwpx and .hwp in -Pofficecanvas.input (a file or a
 * directory) to -Pofficecanvas.output/<name>.<format> (-Pofficecanvas.format: docx, hwpx or
 * hwp), with the time each took in <output>/TIMES, and the source as read (paragraphs, by
 * the parsers' paragraph ends, and tables' cell texts) in <output>/<name>.src.json, to
 * score the conversion against.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DocConvertTool {

    @Test
    fun convert() {
        val input = System.getProperty("officecanvas.input").orEmpty()
        assumeTrue("set -Pofficecanvas.input=<document or dir> to convert", input.isNotEmpty())
        val out = File(System.getProperty("officecanvas.output").orEmpty().ifEmpty { "build/doc-convert" }).apply { mkdirs() }
        val exts = setOf("docx", "hwpx", "hwp")
        val files = File(input).let { f -> if (f.isDirectory) f.listFiles().orEmpty().filter { it.extension.lowercase() in exts }.sortedBy { it.name } else listOf(f) }
        val format = ConvertFormat.valueOf((System.getProperty("officecanvas.format") ?: "docx").uppercase())
        val times = StringBuilder()
        for (f in files) {
            try { File(out, f.nameWithoutExtension + ".src.json").writeText(sourceJson(f)) } catch (e: Throwable) { }
            val t0 = System.nanoTime()
            val status = try { "ok ${DocumentConverter.convert(f, File(out, f.nameWithoutExtension + "." + format.name.lowercase()), format)}" } catch (e: Throwable) { e.toString().replace('\n', ' ') }
            times.append("${f.name}\t${(System.nanoTime() - t0) / 1_000_000}\t$status\n")
        }
        File(out, "TIMES").writeText(times.toString())
    }

    private fun sourceJson(f: File): String {
        val paras = ArrayList<String>()
        val tables = ArrayList<List<List<String>>>()
        // The last table at each depth, for the rest of one a page broke to join.
        val lastAt = HashMap<Int, Int>()
        fun walk(els: List<HwpxElement>, depth: Int = 0) {
            val sb = StringBuilder()
            for (e in els) when (e) {
                is HwpxElement.TextRun -> { sb.append(e.text); if (e.lastLine && !e.lineBreak) { paras += sb.toString(); sb.setLength(0) } }
                is HwpxElement.Table -> {
                    // (The rest of a table a page broke is the same table, its repeated header rows left out.)
                    val rows = e.cells.drop(if (e.continued) e.repeatedRows else 0).map { row -> row.filterNotNull().map { c -> c.elements.filterIsInstance<HwpxElement.TextRun>().joinToString("") { it.text } } }
                    val at = lastAt[depth]
                    if (e.continued && at != null) tables[at] = tables[at] + rows else { tables += rows; lastAt[depth] = tables.size - 1 }
                    for (row in e.cells.drop(if (e.continued) e.repeatedRows else 0)) for (c in row.filterNotNull()) walk(c.elements, depth + 1)
                }
                is HwpxElement.Drawing -> walk(e.content, depth + 1)
                else -> {}
            }
            if (sb.isNotEmpty()) paras += sb.toString()
        }
        DocConversion.read(MappedSource(f)).use { src -> for (p in src.doc.pages) walk(p.elements) }
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t").replace(Regex("[\\u0000-\\u001f]"), " ") + "\""
        return "{\"paras\":[" + paras.joinToString(",") { q(it) } + "],\"tables\":[" +
            tables.joinToString(",") { t -> "[" + t.joinToString(",") { r -> "[" + r.joinToString(",") { q(it) } + "]" } + "]" } + "]}"
    }
}
