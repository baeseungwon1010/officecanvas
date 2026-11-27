package io.github.baeseungwon1010.officecanvas.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The parts of untrusted documents go through our own parser, the same on every platform. */
class SafeXmlTest {

    @Test
    fun `svg and namespace-unaware parsing work`() {
        val doc = SafeXml.parse("<svg viewBox=\"0 0 1 1\"><rect/></svg>".toByteArray(), namespaceAware = false)
        assertEquals("svg", doc!!.documentElement.tagName)
    }

    @Test
    fun `DOCTYPE is refused, in UTF-8 and UTF-16`() {
        val dtd = "<!DOCTYPE r [<!ENTITY a \"x\">]><r>&a;</r>"
        assertNull(SafeXml.parse(dtd.toByteArray()))
        assertNull(SafeXml.parse(dtd.toByteArray(Charsets.UTF_16LE)))
        assertNull(SafeXml.parse(dtd.toByteArray(Charsets.UTF_16BE)))
    }

    @Test
    fun `broken XML is null, not an exception`() {
        assertNull(SafeXml.parse("<a><b></a>".toByteArray()))
        assertNull(SafeXml.parse(ByteArray(0)))
    }
}
