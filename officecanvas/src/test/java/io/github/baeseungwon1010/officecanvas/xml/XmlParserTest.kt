package io.github.baeseungwon1010.officecanvas.xml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Our XML parser against the JDK's DOM parser: every XML part of the test documents (and of the
 * documents in -Pofficecanvas.xmlCorpus, directories separated by commas) gives the same tree,
 * namespace-aware or not; what the JDK refuses, ours refuses too.
 */
class XmlParserTest {

    private fun jdk(bytes: ByteArray, ns: Boolean): org.w3c.dom.Document? = try {
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = ns; isExpandEntityReferences = false; isCoalescing = false }
            .newDocumentBuilder().apply { setErrorHandler(null) }.parse(bytes.inputStream())
    } catch (e: Exception) { null }

    private fun ours(bytes: ByteArray, ns: Boolean): Document? = try { XmlParser.parse(bytes, ns) } catch (e: XmlParser.XmlException) { null }

    private fun desc(n: org.w3c.dom.Node): String = when (n.nodeType) {
        org.w3c.dom.Node.ELEMENT_NODE -> (n as org.w3c.dom.Element).let { e ->
            val attrs = (0 until e.attributes.length).map { e.attributes.item(it) }.map { "${it.nodeName}|${it.localName}|${it.namespaceURI}|${it.nodeValue}" }.sorted()
            "E ${e.tagName}|${e.localName}|${e.namespaceURI}|${e.prefix} $attrs"
        }
        org.w3c.dom.Node.TEXT_NODE -> "T ${n.nodeValue}"
        org.w3c.dom.Node.CDATA_SECTION_NODE -> "C ${n.nodeValue}"
        org.w3c.dom.Node.COMMENT_NODE -> "# ${n.nodeValue}"
        org.w3c.dom.Node.PROCESSING_INSTRUCTION_NODE -> "? ${n.nodeName} ${n.nodeValue}"
        else -> "? ${n.nodeType}"
    }

    private fun desc(n: Node): String = when (n) {
        is Element -> {
            val attrs = (0 until n.attributes.length).map { n.attributes.item(it)!! }.map { "${it.nodeName}|${it.localName}|${it.namespaceURI}|${it.nodeValue}" }.sorted()
            "E ${n.tagName}|${n.localName}|${n.namespaceURI}|${n.prefix} $attrs"
        }
        is CDATASection -> "C ${n.nodeValue}"
        is Text -> "T ${n.nodeValue}"
        is Comment -> "# ${n.nodeValue}"
        is ProcessingInstruction -> "? ${n.nodeName} ${n.nodeValue}"
        else -> "? ${n.nodeType}"
    }

    /** The two trees node by node; the first difference, or null. */
    private fun diff(a: org.w3c.dom.Node, b: Node, path: String): String? {
        val da = desc(a); val db = desc(b)
        if (da != db) return "$path: JDK «${da.take(200)}» ours «${db.take(200)}»"
        var x = a.firstChild; var y = b.firstChild; var k = 0
        while (x != null || y != null) {
            if (x == null || y == null) return "$path[$k]: JDK ${x?.let { desc(it).take(120) }} ours ${y?.let { desc(it).take(120) }}"
            diff(x, y, "$path/$k")?.let { return it }
            x = x.nextSibling; y = y.nextSibling; k++
        }
        return null
    }

    private fun compare(name: String, bytes: ByteArray) {
        for (ns in listOf(true, false)) {
            // A document type declaration is refused, as SafeXml always did (the JDK would read it).
            val a = if (io.github.baeseungwon1010.officecanvas.util.SafeXml.hasDoctype(bytes)) null else jdk(bytes, ns)
            val b = ours(bytes, ns)
            assertEquals("$name ns=$ns: one refused it", a == null, b == null)
            if (a == null || b == null) continue
            diff(a.documentElement, b.documentElement!!, "")?.let { throw AssertionError("$name ns=$ns: $it") }
            assertEquals(name, a.documentElement.textContent, b.documentElement!!.textContent)
        }
    }

    private fun zipsIn(dir: File): List<File> = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("docx", "pptx", "hwpx", "xlsx") }.toList()

    @Test
    fun `every XML part of the documents parses as the JDK parses it`() {
        val dirs = listOf(File("src/test/resources")) + (System.getProperty("officecanvas.xmlCorpus")?.split(',')?.map { File(it) } ?: emptyList())
        var parts = 0
        for (f in dirs.flatMap { zipsIn(it) }) {
            val zip = try { ZipFile(f) } catch (e: Exception) { continue }
            zip.use { z ->
                for (e in z.entries()) {
                    if (e.isDirectory || !(e.name.endsWith(".xml") || e.name.endsWith(".rels") || e.name.endsWith(".hpf"))) continue
                    if (e.size > 32 shl 20) continue
                    compare("${f.name}:${e.name}", z.getInputStream(e).readBytes()); parts++
                }
            }
        }
        println("XmlParserTest: $parts parts")
        assertTrue(parts > 50)
    }

    @Test
    fun `edge cases parse as the JDK parses them, and bad XML is refused by both`() {
        val cases = listOf(
            """<?xml version="1.0" encoding="UTF-8"?><a xmlns="urn:x" xmlns:p="urn:p" p:k="1&#10;2" k='a&#9;b c'>t&amp;&lt;&#x1F600;<![CDATA[<raw>]]><!-- c --><?pi data?><b xmlns=""/><p:c/></a>""",
            "<a>\r\nline\rend</a>", "<a k=\"x\r\ny\"/>", "﻿<a/>", "<a><b></a>", "<a>&nbsp;</a>", "<a></a><b/>", "<!DOCTYPE a [<!ENTITY x \"y\">]><a>&x;</a>",
            "<p:a/>", "<a b='1' b='2'/>", "<a>&#0;</a>", "text<a/>", "<a/>  <!-- after -->  ", "<a xmlns:p=''/>", "<a xml:lang='ko'/>",
        )
        for ((k, c) in cases.withIndex()) compare("case $k", c.encodeToByteArray())
        // UTF-16 with a byte order mark.
        compare("utf16", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "<a k='한'>글</a>".toByteArray(Charsets.UTF_16LE))
    }
}
