package io.github.baeseungwon1010.officecanvas.xml

import io.github.baeseungwon1010.officecanvas.base.decodeText
import io.github.baeseungwon1010.officecanvas.base.utf16be

/**
 * XML 1.0 into a [Document], as a namespace-aware W3C DOM parser builds it (or a plain one, with
 * [namespaceAware] false), for files from other people: a document type declaration is refused
 * (no entities to expand, no files to fetch), and anything not well formed is an [XmlException].
 */
internal object XmlParser {

    class XmlException(message: String) : Exception(message)

    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"
    private const val XMLNS_NS = "http://www.w3.org/2000/xmlns/"
    private const val MAX_DEPTH = 10_000

    fun parse(bytes: ByteArray, namespaceAware: Boolean = true): Document = parse(decode(bytes), namespaceAware)

    /** The text of [b]: by its byte order mark, else the encoding its declaration names, else UTF-8. */
    fun decode(b: ByteArray): String {
        fun u8(i: Int) = b[i].toInt() and 0xFF
        if (b.size >= 3 && u8(0) == 0xEF && u8(1) == 0xBB && u8(2) == 0xBF) return b.decodeToString(3, b.size)
        if (b.size >= 2 && u8(0) == 0xFE && u8(1) == 0xFF) return utf16be(b, 2, b.size - 2)
        if (b.size >= 2 && u8(0) == 0xFF && u8(1) == 0xFE) return utf16le(b, 2)
        // No mark: "<?" in UTF-16 shows as zero bytes beside it.
        if (b.size >= 4 && u8(0) == 0 && u8(1) == '<'.code && u8(2) == 0) return utf16be(b, 0, b.size)
        if (b.size >= 4 && u8(0) == '<'.code && u8(1) == 0 && u8(3) == 0) return utf16le(b, 0)
        val head = io.github.baeseungwon1010.officecanvas.base.latin1(b, 0, minOf(b.size, 200))
        val enc = Regex("""^<\?xml[^>]*?encoding\s*=\s*["']([A-Za-z0-9._:-]+)["']""").find(head)?.groupValues?.get(1)?.lowercase()
        if (enc == null || enc == "utf-8" || enc == "utf8") return b.decodeToString()
        return decodeText(b, 0, b.size, enc) ?: throw XmlException("unsupported encoding $enc")
    }

    private fun utf16le(b: ByteArray, off: Int): String {
        val n = (b.size - off) / 2
        return CharArray(n) { (((b[off + 2 * it + 1].toInt() and 0xFF) shl 8) or (b[off + 2 * it].toInt() and 0xFF)).toChar() }.concatToString()
    }

    fun parse(text: String, namespaceAware: Boolean = true): Document = Reader(text, namespaceAware).document()

    private class Pending(val qname: String, val attrs: List<Pair<String, String>>)

    private class Reader(private val s: String, private val ns: Boolean) {
        private var i = 0
        private val doc = Document()
        // Open elements and the namespace bindings each declared.
        private val open = ArrayList<Element>()
        private val scopes = ArrayList<Map<String, String>>()
        private val text = StringBuilder()

        private fun fail(msg: String): Nothing = throw XmlException("$msg at $i")

        private fun current(): Node = open.lastOrNull() ?: doc

        private fun flushText() {
            if (text.isEmpty()) return
            if (open.isEmpty()) {
                if (text.any { !it.isXmlSpace() }) fail("text outside the root element")
            } else add(Text(text.toString()))
            text.setLength(0)
        }

        private fun add(n: Node) { val p = current(); n.parentNode = p; n.index = p.kids.size; p.kids += n }

        fun document(): Document {
            if (s.startsWith("<?xml") && s.length > 5 && s[5].isXmlSpace()) {
                val end = s.indexOf("?>")
                if (end < 0) fail("unterminated declaration")
                i = end + 2
            }
            var rootSeen = false
            while (i < s.length) {
                val c = s[i]
                if (c != '<') { readText(); continue }
                flushText()
                when {
                    s.startsWith("<!--", i) -> {
                        val end = s.indexOf("-->", i + 4)
                        if (end < 0) fail("unterminated comment")
                        add(Comment(s.substring(i + 4, end))); i = end + 3
                    }
                    s.startsWith("<![CDATA[", i) -> {
                        if (open.isEmpty()) fail("CDATA outside the root element")
                        val end = s.indexOf("]]>", i + 9)
                        if (end < 0) fail("unterminated CDATA")
                        add(CDATASection(newlines(s.substring(i + 9, end)))); i = end + 3
                    }
                    s.startsWith("<!", i) -> fail("document type declarations aren't read")
                    s.startsWith("<?", i) -> {
                        val end = s.indexOf("?>", i + 2)
                        if (end < 0) fail("unterminated processing instruction")
                        val body = s.substring(i + 2, end)
                        val sp = body.indexOfFirst { it.isXmlSpace() }
                        val target = if (sp < 0) body else body.substring(0, sp)
                        if (target.equals("xml", ignoreCase = true)) fail("misplaced XML declaration")
                        add(ProcessingInstruction(target, if (sp < 0) "" else body.substring(sp).trimStart()))
                        i = end + 2
                    }
                    s.startsWith("</", i) -> endTag()
                    else -> {
                        if (open.isEmpty() && rootSeen) fail("a second root element")
                        startTag(); rootSeen = true
                    }
                }
            }
            flushText()
            if (open.isNotEmpty()) fail("unclosed element <${open.last().tagName}>")
            if (!rootSeen) fail("no root element")
            return doc
        }

        private fun readText() {
            while (i < s.length && s[i] != '<') {
                val c = s[i]
                when (c) {
                    '&' -> text.append(entity())
                    '\r' -> { text.append('\n'); i++; if (i < s.length && s[i] == '\n') i++ }
                    else -> { text.append(c); i++ }
                }
            }
        }

        /** The entity or character reference at [i], decoded. */
        private fun entity(): String {
            val end = s.indexOf(';', i)
            if (end < 0 || end - i > 12) fail("bad reference")
            val name = s.substring(i + 1, end)
            i = end + 1
            return when {
                name == "lt" -> "<"; name == "gt" -> ">"; name == "amp" -> "&"; name == "quot" -> "\""; name == "apos" -> "'"
                name.startsWith("#x") -> ref(name.substring(2).toIntOrNull(16))
                name.startsWith("#") -> ref(name.substring(1).toIntOrNull())
                else -> fail("undeclared entity &$name;")
            }
        }

        private fun ref(cp: Int?): String {
            if (cp == null || cp < 0 || cp > 0x10FFFF || cp in 0xD800..0xDFFF || (cp < 0x20 && cp != 9 && cp != 10 && cp != 13) || cp == 0xFFFE || cp == 0xFFFF) fail("bad character reference")
            return if (cp < 0x10000) cp.toChar().toString() else charArrayOf((0xD800 + ((cp - 0x10000) shr 10)).toChar(), (0xDC00 + ((cp - 0x10000) and 0x3FF)).toChar()).concatToString()
        }

        private fun name(): String {
            val start = i
            while (i < s.length) {
                val c = s[i]
                if (c.isXmlSpace() || c == '/' || c == '>' || c == '=' || c == '<' || c == '"' || c == '\'') break
                i++
            }
            if (i == start) fail("a name expected")
            return s.substring(start, i)
        }

        private fun skipSpace() { while (i < s.length && s[i].isXmlSpace()) i++ }

        private fun startTag() {
            i++ // '<'
            val qname = name()
            val attrs = ArrayList<Pair<String, String>>()
            var selfClosing = false
            while (true) {
                skipSpace()
                if (i >= s.length) fail("unterminated tag <$qname>")
                if (s[i] == '>') { i++; break }
                if (s.startsWith("/>", i)) { i += 2; selfClosing = true; break }
                val an = name()
                skipSpace()
                if (i >= s.length || s[i] != '=') fail("attribute $an without a value")
                i++; skipSpace()
                if (i >= s.length || (s[i] != '"' && s[i] != '\'')) fail("unquoted attribute $an")
                val q = s[i++]
                val v = StringBuilder()
                while (true) {
                    if (i >= s.length) fail("unterminated attribute $an")
                    val c = s[i]
                    when {
                        c == q -> { i++; break }
                        c == '<' -> fail("'<' in attribute $an")
                        c == '&' -> v.append(entity())
                        // Line ends and tabs in a value are spaces (a reference to one stays itself).
                        c == '\r' -> { v.append(' '); i++; if (i < s.length && s[i] == '\n') i++ }
                        c == '\n' || c == '\t' -> { v.append(' '); i++ }
                        else -> { v.append(c); i++ }
                    }
                }
                if (attrs.any { it.first == an }) fail("attribute $an given twice")
                attrs += an to v.toString()
            }
            if (open.size >= MAX_DEPTH) fail("nested too deeply")
            val el = element(Pending(qname, attrs))
            add(el)
            if (!selfClosing) open += el else if (ns) scopes.removeAt(scopes.size - 1)
        }

        private fun element(p: Pending): Element {
            if (!ns) {
                val el = Element(p.qname, null, null, null)
                for ((n, v) in p.attrs) el.attrList += Attr(n, null, null, null, v)
                return el
            }
            val scope = HashMap<String, String>()
            for ((n, v) in p.attrs) {
                if (n == "xmlns") scope[""] = v
                else if (n.startsWith("xmlns:")) { if (v.isEmpty()) fail("empty namespace for ${n.substring(6)}"); scope[n.substring(6)] = v }
            }
            scopes += scope
            fun lookup(prefix: String): String? {
                if (prefix == "xml") return XML_NS
                if (prefix == "xmlns") return XMLNS_NS
                for (k in scopes.indices.reversed()) scopes[k][prefix]?.let { return it }
                return null
            }
            val colon = p.qname.indexOf(':')
            val prefix = if (colon > 0) p.qname.substring(0, colon) else null
            val local = if (colon > 0) p.qname.substring(colon + 1) else p.qname
            val uri = if (prefix != null) lookup(prefix) ?: fail("unbound prefix $prefix") else lookup("")?.takeIf { it.isNotEmpty() }
            val el = Element(p.qname, local, uri, prefix)
            for ((n, v) in p.attrs) {
                val ac = n.indexOf(':')
                val attr = when {
                    n == "xmlns" -> Attr(n, "xmlns", XMLNS_NS, null, v)
                    ac > 0 -> {
                        val ap = n.substring(0, ac)
                        Attr(n, n.substring(ac + 1), lookup(ap) ?: fail("unbound prefix $ap"), ap, v)
                    }
                    else -> Attr(n, n, null, null, v)
                }
                el.attrList += attr
            }
            return el
        }

        private fun endTag() {
            i += 2
            val qname = name()
            skipSpace()
            if (i >= s.length || s[i] != '>') fail("bad end tag </$qname>")
            i++
            val el = open.removeLastOrNull() ?: fail("end tag </$qname> with nothing open")
            if (el.tagName != qname) fail("</$qname> closes <${el.tagName}>")
            if (ns) scopes.removeAt(scopes.size - 1)
        }

        private fun newlines(t: String) = if ('\r' in t) t.replace("\r\n", "\n").replace('\r', '\n') else t
    }

    private fun Char.isXmlSpace() = this == ' ' || this == '\t' || this == '\n' || this == '\r'
}
