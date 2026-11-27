package pt.entreturnos.kmpproof

internal data class XmlElement(
    val localName: String,
    val attributes: Map<String, String>,
    val children: List<XmlElement>,
    val textContent: String,
) {
    fun attr(name: String): String =
        attributes[name] ?: attributes.entries.firstOrNull { it.key.substringAfter(':') == name }?.value.orEmpty()

    fun elements(tag: String): List<XmlElement> {
        val result = mutableListOf<XmlElement>()
        fun walk(node: XmlElement) {
            for (child in node.children) {
                if (child.localName == tag) result += child
                walk(child)
            }
        }
        walk(this)
        return result
    }
}

private val UNSAFE_XML_DECL = Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE)
private val XML_ENCODING = Regex("encoding\\s*=\\s*['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE)

/** Fail-closed UTF-8 XML parser for OOXML parts. Disallows DTDs, custom entities, and non-UTF-8 encodings. */
internal object StrictXml {
    fun parse(bytes: ByteArray): XmlElement {
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        require('\u0000' !in text && !UNSAFE_XML_DECL.containsMatchIn(text)) { "XLSX_UNSAFE_XML" }
        val encoding = XML_ENCODING.find(text)?.groupValues?.get(1)
        require(encoding == null || encoding.equals("UTF-8", ignoreCase = true)) { "XLSX_XML_ENCODING" }
        val parser = Cursor(text.removePrefix("\uFEFF"))
        parser.skipProlog()
        val root = parser.parseElement()
        parser.skipMisc()
        require(parser.eof()) { "XLSX_TRAILING_XML" }
        return root
    }

    private class Cursor(private val s: String) {
        var pos = 0

        fun eof(): Boolean = pos >= s.length

        private fun peek(): Char = if (pos < s.length) s[pos] else error("XLSX_MALFORMED_XML")

        private fun startsWith(prefix: String): Boolean = s.startsWith(prefix, pos)

        private fun skipWs() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\r' || s[pos] == '\n')) pos++
        }

        fun skipProlog() {
            skipMisc()
            while (startsWith("<?")) {
                val end = s.indexOf("?>", pos + 2)
                require(end >= 0) { "XLSX_MALFORMED_XML" }
                pos = end + 2
                skipMisc()
            }
        }

        fun skipMisc() {
            while (true) {
                skipWs()
                if (startsWith("<!--")) {
                    val end = s.indexOf("-->", pos + 4)
                    require(end >= 0) { "XLSX_MALFORMED_XML" }
                    pos = end + 3
                } else if (startsWith("<?")) {
                    val end = s.indexOf("?>", pos + 2)
                    require(end >= 0) { "XLSX_MALFORMED_XML" }
                    pos = end + 2
                } else {
                    break
                }
            }
        }

        private fun readName(): String {
            val start = pos
            while (pos < s.length) {
                val c = s[pos]
                if (c.isLetterOrDigit() || c == '_' || c == '-' || c == '.' || c == ':') pos++ else break
            }
            require(pos > start) { "XLSX_MALFORMED_XML" }
            return s.substring(start, pos)
        }

        private fun readAttrValue(): String {
            val quote = peek()
            require(quote == '"' || quote == '\'') { "XLSX_MALFORMED_XML" }
            pos++
            val sb = StringBuilder()
            while (pos < s.length && s[pos] != quote) {
                if (s[pos] == '&') sb.append(readEntity())
                else {
                    sb.append(s[pos])
                    pos++
                }
            }
            require(pos < s.length && s[pos] == quote) { "XLSX_MALFORMED_XML" }
            pos++
            return sb.toString()
        }

        private fun readEntity(): String {
            require(s[pos] == '&') { "XLSX_MALFORMED_XML" }
            val semi = s.indexOf(';', pos + 1)
            require(semi > pos + 1) { "XLSX_MALFORMED_XML" }
            val ref = s.substring(pos + 1, semi)
            pos = semi + 1
            return when {
                ref == "amp" -> "&"
                ref == "lt" -> "<"
                ref == "gt" -> ">"
                ref == "quot" -> "\""
                ref == "apos" -> "'"
                ref.startsWith("#x") || ref.startsWith("#X") -> {
                    val cp = ref.substring(2).toInt(16)
                    codePointToString(cp)
                }
                ref.startsWith("#") -> {
                    val cp = ref.substring(1).toInt(10)
                    codePointToString(cp)
                }
                else -> error("XLSX_EXTERNAL_ENTITY")
            }
        }

        fun parseElement(): XmlElement {
            require(peek() == '<') { "XLSX_MALFORMED_XML" }
            pos++
            val rawName = readName()
            val localName = rawName.substringAfter(':')
            val attrs = LinkedHashMap<String, String>()
            while (true) {
                skipWs()
                if (startsWith("/>")) {
                    pos += 2
                    return XmlElement(localName, attrs, emptyList(), "")
                }
                if (peek() == '>') {
                    pos++
                    break
                }
                val attrName = readName()
                skipWs()
                require(peek() == '=') { "XLSX_MALFORMED_XML" }
                pos++
                skipWs()
                attrs[attrName] = readAttrValue()
            }

            val children = mutableListOf<XmlElement>()
            val text = StringBuilder()
            while (true) {
                require(!eof()) { "XLSX_MALFORMED_XML" }
                if (startsWith("</")) {
                    pos += 2
                    val closeName = readName()
                    skipWs()
                    require(closeName == rawName && peek() == '>') { "XLSX_MALFORMED_XML" }
                    pos++
                    break
                } else if (startsWith("<!--")) {
                    val end = s.indexOf("-->", pos + 4)
                    require(end >= 0) { "XLSX_MALFORMED_XML" }
                    pos = end + 3
                } else if (startsWith("<![CDATA[")) {
                    val end = s.indexOf("]]>", pos + 9)
                    require(end >= 0) { "XLSX_MALFORMED_XML" }
                    text.append(s.substring(pos + 9, end))
                    pos = end + 3
                } else if (startsWith("<?")) {
                    val end = s.indexOf("?>", pos + 2)
                    require(end >= 0) { "XLSX_MALFORMED_XML" }
                    pos = end + 2
                } else if (peek() == '<') {
                    val child = parseElement()
                    children += child
                    text.append(child.textContent)
                } else if (peek() == '&') {
                    text.append(readEntity())
                } else {
                    text.append(s[pos])
                    pos++
                }
            }
            return XmlElement(localName, attrs, children, text.toString())
        }
    }
}

private fun codePointToString(cp: Int): String {
    require(cp in 0x09..0x10FFFF && cp != 0) { "XLSX_UNSAFE_XML" }
    return if (cp <= 0xFFFF) {
        cp.toChar().toString()
    } else {
        val v = cp - 0x10000
        charArrayOf((0xD800 + (v ushr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
    }
}
