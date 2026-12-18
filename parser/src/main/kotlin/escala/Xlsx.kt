package escala

import java.nio.file.Path
import java.time.LocalDate
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import java.nio.file.Paths
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

internal fun Element.elements(tag: String): List<Element> =
    getElementsByTagNameNS("*", tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
internal fun column(ref: String): Int = ref.takeWhile { it.isLetter() }.fold(0) { n, c -> n * 26 + c.code - 64 }
internal fun row(ref: String): Int = ref.dropWhile { it.isLetter() }.toInt()
internal data class Cell(val ref: String, val text: String, val numeric: Boolean, val dateStyle: Boolean, val formula: Boolean)
internal data class Sheet(
    val ordinal: Int,
    val name: String,
    val hidden: Boolean,
    val cells: List<Cell>,
    val merges: List<String>,
    val comments: Map<String, List<String>> = emptyMap(),
) {
    fun merged(ref: String): Boolean = merges.any {
        val ends = it.split(':'); val a = ends.first(); val b = ends.last()
        column(ref) in column(a)..column(b) && row(ref) in row(a)..row(b) && a != b
    }
}
internal data class Workbook(val sheets: List<Sheet>, val date1904: Boolean)

/** True when [zip] contains a supported spreadsheet workbook root (OOXML .xlsx or BIFF12 .xlsb). */
fun isSupportedSpreadsheetZip(zip: ZipFile): Boolean =
    zip.getEntry("[Content_Types].xml") != null &&
        (zip.getEntry("xl/workbook.xml") != null || zip.getEntry("xl/workbook.bin") != null)

/** Bounded OOXML (.xlsx) and BIFF12 (.xlsb) reader: values only, never evaluates formulas or opens external relationships. */
internal object Xlsx {
    fun read(path: Path): Workbook = ZipFile(path.toFile()).use { zip ->
        require(zip.size() <= 4096) { "XLSX_ENTRY_LIMIT" }
        var total = 0L
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
            runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
            runCatching { isXIncludeAware = false }
            isExpandEntityReferences = false
        }
        fun parseSafeXmlBytes(bytes: ByteArray): Element {
            require(bytes.size <= 8 * 1024 * 1024) { "XLSX_PART_LIMIT" }
            // Android JAXP does not support every desktop hardening flag. Fail closed
            // before DOM: only UTF-8 OOXML, no NUL/DTD/entity declarations.
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            require('\u0000' !in text && !Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(text)) { "XLSX_UNSAFE_XML" }
            val encoding = Regex("encoding\\s*=\\s*['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)
            require(encoding == null || encoding.equals("UTF-8", true)) { "XLSX_XML_ENCODING" }
            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> throw org.xml.sax.SAXException("XLSX_EXTERNAL_ENTITY") }
            builder.setErrorHandler(object : org.xml.sax.helpers.DefaultHandler() {
                override fun error(e: org.xml.sax.SAXParseException) { throw e }
                override fun fatalError(e: org.xml.sax.SAXParseException) { throw e }
            })
            return builder.parse(bytes.inputStream()).documentElement
        }
        // Dispatch to bounded BIFF12 (.xlsb) reader when workbook.bin is present without workbook.xml.
        if (zip.getEntry("xl/workbook.xml") == null && zip.getEntry("xl/workbook.bin") != null) {
            return Xlsb.read(zip, ::parseSafeXmlBytes)
        }
        fun xml(name: String): Element {
            val entry = zip.getEntry(name) ?: error("XLSX_MISSING_PART")
            val bytes = zip.getInputStream(entry).use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(output.size() + n <= 8 * 1024 * 1024) { "XLSX_PART_LIMIT" }
                    output.write(buffer, 0, n)
                }
                output.toByteArray() }
            require(bytes.size <= 8 * 1024 * 1024) { "XLSX_PART_LIMIT" }
            total += bytes.size
            require(total <= 64 * 1024 * 1024) { "XLSX_TOTAL_LIMIT" }
            return parseSafeXmlBytes(bytes)
        }
        val strings = if (zip.getEntry("xl/sharedStrings.xml") != null)
            xml("xl/sharedStrings.xml").elements("si").map { si -> si.elements("t").joinToString("") { it.textContent } } else emptyList()
        val dateStyles = mutableSetOf<Int>()
        if (zip.getEntry("xl/styles.xml") != null) {
            val styles = xml("xl/styles.xml")
            val formats = styles.elements("numFmt").associate { it.getAttribute("numFmtId").toInt() to it.getAttribute("formatCode") }
            styles.elements("cellXfs").firstOrNull()?.elements("xf")?.forEachIndexed { index, xf ->
                val id = xf.getAttribute("numFmtId").toIntOrNull() ?: 0
                val fmt = formats[id].orEmpty().replace(Regex("\"[^\"]*\"|\\\\.|\\[[^]]*]"), "").lowercase()
                if (id in 14..17 || id in 22..22 || id in 27..36 || id in 50..58 || ('y' in fmt || 'd' in fmt)) dateStyles += index
            }
        }
        val book = xml("xl/workbook.xml")
        val rels = xml("xl/_rels/workbook.xml.rels").elements("Relationship")
            .filter { it.getAttribute("TargetMode") != "External" }.associate { it.getAttribute("Id") to it.getAttribute("Target") }
        val sheets = book.elements("sheet").mapIndexed { index, sheet ->
            val id = sheet.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
            val target = rels[id] ?: error("XLSX_EXTERNAL_OR_MISSING_SHEET")
            val part = Paths.get(if (target.startsWith('/')) target.drop(1) else "xl/$target").normalize().toString().replace('\\', '/')
            require(part.startsWith("xl/") && !part.contains("../")) { "XLSX_INVALID_TARGET" }
            val doc = xml(part)
            val cells = doc.elements("sheetData").flatMap { it.elements("c") }.map { c ->
                val ref = c.getAttribute("r")
                require(Regex("[A-Z]{1,3}[1-9][0-9]{0,6}").matches(ref)) { "XLSX_INVALID_CELL" }
                val type = c.getAttribute("t")
                val value = c.elements("v").firstOrNull()?.textContent.orEmpty()
                val text = when (type) {
                    "s" -> strings.getOrNull(value.toIntOrNull() ?: -1) ?: error("XLSX_INVALID_STRING")
                    "inlineStr" -> c.elements("is").flatMap { it.elements("t") }.joinToString("") { it.textContent }
                    else -> value
                }
                Cell(ref, text, type == "n" || type.isEmpty(), (c.getAttribute("s").toIntOrNull() ?: 0) in dateStyles, c.elements("f").isNotEmpty())
            }
            require(cells.size <= 100000 && cells.map { it.ref }.distinct().size == cells.size) { "XLSX_CELL_LIMIT_OR_DUPLICATE" }
            Sheet(index + 1, sheet.getAttribute("name"), sheet.getAttribute("state") in setOf("hidden", "veryHidden"), cells,
                doc.elements("mergeCell").map { it.getAttribute("ref") })
        }
        Workbook(sheets, book.elements("workbookPr").firstOrNull()?.getAttribute("date1904") in setOf("1", "true"))
    }
}

internal fun excelDate(value: String, date1904: Boolean): LocalDate? = runCatching {
    val serial = value.toBigDecimal().longValueExact()
    require(serial >= 0 && serial < 3000000 && (date1904 || serial != 60L))
    if (date1904) LocalDate.of(1904, 1, 1).plusDays(serial)
    else LocalDate.of(1899, 12, 31).plusDays(serial - if (serial > 60) 1 else 0)
}.getOrNull()
