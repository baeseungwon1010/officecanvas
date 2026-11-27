package io.github.baeseungwon1010.officecanvas.base

import io.github.baeseungwon1010.officecanvas.base.MappedSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Our zip reader against java.util.zip.ZipFile, on the test documents and -Pofficecanvas.xmlCorpus. */
class ZipArchiveTest {

    @Test
    fun `entries and their bytes are the JDK's`() {
        val dirs = listOf(File("src/test/resources")) + (System.getProperty("officecanvas.xmlCorpus")?.split(',')?.map { File(it) } ?: emptyList())
        var files = 0; var entries = 0
        for (f in dirs.flatMap { d -> d.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("docx", "pptx", "hwpx", "xlsx", "zip") } }) {
            val jdk = try { ZipFile(f) } catch (e: Exception) { continue }
            jdk.use { z ->
                ZipArchive(MappedSource(f)).use { ours ->
                    val names = z.entries().asSequence().map { it.name }.toList()
                    assertEquals(f.name, names, ours.entries().map { it.name })
                    for (e in z.entries()) {
                        if (e.isDirectory || e.size > 64 shl 20) continue
                        val o = ours.getEntry(e.name)!!
                        assertEquals("${f.name}:${e.name}", e.size, o.size)
                        assertArrayEquals("${f.name}:${e.name}", z.getInputStream(e).readBytes(), ours.readCapped(o, 64 shl 20))
                        entries++
                    }
                }
            }
            files++
        }
        println("ZipArchiveTest: $files files, $entries entries")
        assertTrue(files >= 7)
    }

    @Test
    fun `a capped read gives nothing, and garbage isn't a zip`() {
        val f = File("src/test/resources/docx_samples/sample.docx")
        ZipArchive(MappedSource(f)).use { z ->
            val doc = z.getEntry("word/document.xml")!!
            assertNull(z.readCapped(doc, (doc.size - 1).toInt()))
            assertEquals(doc.size.toInt(), z.readCapped(doc, doc.size.toInt())!!.size)
        }
        try { ZipArchive(ArraySource(ByteArray(100) { it.toByte() })); throw AssertionError("read garbage") } catch (e: ZipArchive.ZipException) { }
    }
}
