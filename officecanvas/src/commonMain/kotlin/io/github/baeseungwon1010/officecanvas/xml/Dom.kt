package io.github.baeseungwon1010.officecanvas.xml

/**
 * A small XML DOM, with the names and behaviour of the W3C DOM the document readers were
 * written against (org.w3c.dom on the JVM), so they read the same on every platform.
 */
internal abstract class Node internal constructor() {
    abstract val nodeType: Short
    open val nodeName: String get() = ""
    open val nodeValue: String? get() = null
    open val localName: String? get() = null
    open val namespaceURI: String? get() = null
    open val prefix: String? get() = null
    var parentNode: Node? = null
        internal set
    internal val kids = ArrayList<Node>(0)
    /** Where this node is among its parent's children. */
    internal var index = -1
    val childNodes: NodeList get() = NodeList(kids)
    val firstChild: Node? get() = kids.firstOrNull()
    val lastChild: Node? get() = kids.lastOrNull()
    val nextSibling: Node?
        get() = parentNode?.kids?.getOrNull(index + 1)
    val previousSibling: Node?
        get() = if (index > 0) parentNode?.kids?.getOrNull(index - 1) else null
    fun hasChildNodes() = kids.isNotEmpty()

    /** The text of this node and everything in it. */
    open val textContent: String
        get() = StringBuilder().also { appendText(it) }.toString()

    internal open fun appendText(sb: StringBuilder) { for (k in kids) if (k.nodeType != COMMENT_NODE && k.nodeType != PROCESSING_INSTRUCTION_NODE) k.appendText(sb) }

    companion object {
        const val ELEMENT_NODE: Short = 1
        const val ATTRIBUTE_NODE: Short = 2
        const val TEXT_NODE: Short = 3
        const val CDATA_SECTION_NODE: Short = 4
        const val PROCESSING_INSTRUCTION_NODE: Short = 7
        const val COMMENT_NODE: Short = 8
        const val DOCUMENT_NODE: Short = 9
    }
}

internal class NodeList internal constructor(private val nodes: List<Node>) {
    val length: Int get() = nodes.size
    fun item(i: Int): Node = nodes[i]
}

internal class Document internal constructor() : Node() {
    override val nodeType = DOCUMENT_NODE
    override val nodeName get() = "#document"
    /** The root element; [XmlParser] makes no document without one. */
    val documentElement: Element get() = kids.first { it is Element } as Element
    override val textContent: String get() = ""
}

internal class Attr internal constructor(
    override val nodeName: String,
    override val localName: String?,
    override val namespaceURI: String?,
    override val prefix: String?,
    val value: String
) : Node() {
    override val nodeType = ATTRIBUTE_NODE
    override val nodeValue: String get() = value
    val name: String get() = nodeName
    override val textContent: String get() = value
}

internal class NamedNodeMap internal constructor(private val attrs: List<Attr>) {
    val length: Int get() = attrs.size
    fun item(i: Int): Attr = attrs[i]
    fun getNamedItem(name: String): Attr? = attrs.firstOrNull { it.nodeName == name }
}

internal class Element internal constructor(
    val tagName: String,
    override val localName: String?,
    override val namespaceURI: String?,
    override val prefix: String?
) : Node() {
    override val nodeType = ELEMENT_NODE
    override val nodeName get() = tagName
    internal val attrList = ArrayList<Attr>(0)
    val attributes: NamedNodeMap get() = NamedNodeMap(attrList)

    /** The attribute's value by its qualified name, "" when it has none (as the DOM gives). */
    fun getAttribute(name: String): String = attrList.firstOrNull { it.nodeName == name }?.value ?: ""
    fun hasAttribute(name: String): Boolean = attrList.any { it.nodeName == name }
    fun getAttributeNode(name: String): Attr? = attrList.firstOrNull { it.nodeName == name }

    /** The attribute's value by namespace and local name, "" when it has none. */
    fun getAttributeNS(ns: String?, local: String): String = attrNS(ns, local)?.value ?: ""
    fun hasAttributeNS(ns: String?, local: String): Boolean = attrNS(ns, local) != null
    private fun attrNS(ns: String?, local: String) =
        attrList.firstOrNull { it.localName == local && it.namespaceURI == ns.takeUnless { n -> n.isNullOrEmpty() } }

    /** Descendant elements in document order by namespace and local name ("*" matches any). */
    fun getElementsByTagNameNS(ns: String?, local: String): NodeList {
        val out = ArrayList<Node>()
        fun walk(n: Node) { for (k in n.kids) if (k is Element) {
            if ((ns == "*" || k.namespaceURI == ns.takeUnless { it.isNullOrEmpty() }) && (local == "*" || k.localName == local)) out += k
            walk(k)
        } }
        walk(this)
        return NodeList(out)
    }

    /** Descendant elements in document order by qualified name ("*" matches any). */
    fun getElementsByTagName(name: String): NodeList {
        val out = ArrayList<Node>()
        fun walk(n: Node) { for (k in n.kids) if (k is Element) { if (name == "*" || k.tagName == name) out += k; walk(k) } }
        walk(this)
        return NodeList(out)
    }
}

internal open class Text internal constructor(private val data: String) : Node() {
    override val nodeType = TEXT_NODE
    override val nodeName get() = "#text"
    override val nodeValue: String get() = data
    val wholeText: String get() = data
    override fun appendText(sb: StringBuilder) { sb.append(data) }
}

internal class CDATASection internal constructor(data: String) : Text(data) {
    override val nodeType = CDATA_SECTION_NODE
    override val nodeName get() = "#cdata-section"
}

internal class Comment internal constructor(private val data: String) : Node() {
    override val nodeType = COMMENT_NODE
    override val nodeName get() = "#comment"
    override val nodeValue: String get() = data
    override val textContent: String get() = data
}

internal class ProcessingInstruction internal constructor(val target: String, private val data: String) : Node() {
    override val nodeType = PROCESSING_INSTRUCTION_NODE
    override val nodeName get() = target
    override val nodeValue: String get() = data
    override val textContent: String get() = data
}
