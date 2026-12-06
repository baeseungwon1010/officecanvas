package io.github.baeseungwon1010.officecanvas

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Writes documents as PDFs, for looking at and comparing outside the tests:
 * `-Pofficecanvas.input=<file or dir> -Pofficecanvas.output=<dir>`. Each file's time goes to `TIMES`.
 * Skipped when given nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfExportTool {
    @Test
    fun export() {
        val input = System.getProperty("officecanvas.input")?.let(::File)
        val output = System.getProperty("officecanvas.output")?.let(::File)
        assumeTrue(input != null && output != null)
        output!!.mkdirs()
        val files = if (input!!.isDirectory) input.listFiles()!!.filter { it.isFile }.sortedBy { it.name } else listOf(input)
        val times = StringBuilder()
        for (f in files) {
            val t0 = System.nanoTime()
            val result = try {
                OfficeCanvas.toPdf(RuntimeEnvironment.getApplication(), f, File(output, f.name + ".pdf")).toString()
            } catch (e: Exception) { "FAIL ${e.message}" }
            times.append(f.name).append('\t').append(result).append('\t').append((System.nanoTime() - t0) / 1_000_000).append(" ms\n")
        }
        File(output, "TIMES").appendText(times.toString())
    }
}
