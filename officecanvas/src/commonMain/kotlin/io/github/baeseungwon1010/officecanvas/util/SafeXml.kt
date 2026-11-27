package io.github.baeseungwon1010.officecanvas.util

import io.github.baeseungwon1010.officecanvas.xml.Document
import io.github.baeseungwon1010.officecanvas.xml.XmlParser
import io.github.baeseungwon1010.officecanvas.base.ZipArchive

/**
 * XML parsing for parts of untrusted documents.
 *
 * Office and Hangul XML never carries a DOCTYPE, so any part with one is refused
 * (here, and again by [XmlParser], which expands only the predefined and numeric
 * references): no entity expansion, no external entities. The parser is our own
 * common code, the same on every platform; the JVM's and Android's parsers differed
 * in which hardening options they accepted.
 */
internal object SafeXml {

    /** Larger parts are refused: real slide, section and drawing parts are well under
     *  a few MB, and a DOM costs many times its text size. */
    const val MAX_PART_BYTES = 32 shl 20

    fun parse(bytes: ByteArray, namespaceAware: Boolean = true): Document? {
        if (bytes.size > MAX_PART_BYTES || hasDoctype(bytes)) return null
        return try {
            XmlParser.parse(bytes, namespaceAware)
        } catch (e: Exception) {  // XmlException, or anything a damaged part trips
            null
        }
    }

    fun parse(zip: ZipArchive, path: String, namespaceAware: Boolean = true): Document? =
        zip.getEntry(path)?.let { zip.readCapped(it, MAX_PART_BYTES) }?.let { parse(it, namespaceAware) }

    private val DOCTYPE = "<!DOCTYPE".encodeToByteArray()

    /** "<!DOCTYPE" in UTF-8 or UTF-16 (either byte order). */
    fun hasDoctype(bytes: ByteArray): Boolean {
        fun at(i: Int, step: Int, shift: Int): Boolean {
            for (k in DOCTYPE.indices) {
                val p = i + k * step + shift
                if (p >= bytes.size || bytes[p] != DOCTYPE[k]) return false
                if (step == 2 && bytes[i + k * step + (1 - shift)] != 0.toByte()) return false
            }
            return true
        }
        for (i in bytes.indices) {
            if (bytes[i] == '<'.code.toByte() && at(i, 1, 0)) return true
            if (i + 1 < bytes.size && bytes[i] == '<'.code.toByte() && bytes[i + 1] == 0.toByte() && at(i, 2, 0)) return true
            if (i + 1 < bytes.size && bytes[i] == 0.toByte() && bytes[i + 1] == '<'.code.toByte() && at(i, 2, 1)) return true
        }
        return false
    }
}

