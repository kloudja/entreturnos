package pt.entreturnos.kmpproof

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

internal fun column(ref: String): Int = ref.takeWhile { it.isLetter() }.fold(0) { n, c -> n * 26 + c.code - 64 }
internal fun row(ref: String): Int = ref.dropWhile { it.isLetter() }.toInt()

internal data class KmpCell(
    val ref: String,
    val text: String,
    val numeric: Boolean,
    val dateStyle: Boolean,
    val formula: Boolean,
)

internal data class KmpSheet(
    val ordinal: Int,
    val name: String,
    val hidden: Boolean,
    val cells: List<KmpCell>,
    val merges: List<String>,
    val comments: Map<String, List<String>> = emptyMap(),
) {
    fun merged(ref: String): Boolean = merges.any {
        val ends = it.split(':')
        val a = ends.first()
        val b = ends.last()
        column(ref) in column(a)..column(b) && row(ref) in row(a)..row(b) && a != b
    }
}

internal data class KmpWorkbook(val sheets: List<KmpSheet>, val date1904: Boolean)

private val CELL_REF_REGEX = Regex("[A-Z]{1,3}[1-9][0-9]{0,6}")
private val FMT_STRIP_REGEX = Regex("\"[^\"]*\"|\\\\.|\\[[^]]*]")

/** Bounded cross-platform OOXML reader: values only, never evaluates formulas or opens external relationships. */
internal object KmpXlsx {
    fun read(bytes: ByteArray): KmpWorkbook {
        val zip = BoundedZipArchive.open(bytes)
        if (!zip.contains("xl/workbook.xml") && zip.contains("xl/workbook.bin")) {
            return KmpXlsb.read(zip)
        }
        fun xml(name: String): XmlElement = StrictXml.parse(zip.readEntry(name))

        val strings = if (zip.contains("xl/sharedStrings.xml")) {
            xml("xl/sharedStrings.xml").elements("si").map { si ->
                si.elements("t").joinToString("") { it.textContent }
            }
        } else {
            emptyList()
        }

        val dateStyles = mutableSetOf<Int>()
        if (zip.contains("xl/styles.xml")) {
            val styles = xml("xl/styles.xml")
            val formats = styles.elements("numFmt").associate {
                it.attr("numFmtId").toInt() to it.attr("formatCode")
            }
            styles.elements("cellXfs").firstOrNull()?.elements("xf")?.forEachIndexed { index, xf ->
                val id = xf.attr("numFmtId").toIntOrNull() ?: 0
                val fmt = formats[id].orEmpty().replace(FMT_STRIP_REGEX, "").lowercase()
                if (id in 14..17 || id == 22 || id in 27..36 || id in 50..58 || ('y' in fmt || 'd' in fmt)) {
                    dateStyles += index
                }
            }
        }

        val book = xml("xl/workbook.xml")
        val rels = xml("xl/_rels/workbook.xml.rels").elements("Relationship")
            .filter { it.attr("TargetMode") != "External" }
            .associate { it.attr("Id") to it.attr("Target") }

        val sheets = book.elements("sheet").mapIndexed { index, sheet ->
            val id = sheet.attr("r:id").ifEmpty { sheet.attr("id") }
            val target = rels[id] ?: error("XLSX_EXTERNAL_OR_MISSING_SHEET")
            val part = normalizeZipTarget(if (target.startsWith('/')) target.drop(1) else "xl/$target")
            require(part.startsWith("xl/") && !part.contains("../")) { "XLSX_INVALID_TARGET" }
            val doc = xml(part)
            val cells = doc.elements("sheetData").flatMap { it.elements("c") }.map { c ->
                val ref = c.attr("r")
                require(CELL_REF_REGEX.matches(ref)) { "XLSX_INVALID_CELL" }
                val type = c.attr("t")
                val value = c.elements("v").firstOrNull()?.textContent.orEmpty()
                val text = when (type) {
                    "s" -> strings.getOrNull(value.toIntOrNull() ?: -1) ?: error("XLSX_INVALID_STRING")
                    "inlineStr" -> c.elements("is").flatMap { it.elements("t") }.joinToString("") { it.textContent }
                    else -> value
                }
                KmpCell(
                    ref = ref,
                    text = text,
                    numeric = type == "n" || type.isEmpty(),
                    dateStyle = (c.attr("s").toIntOrNull() ?: 0) in dateStyles,
                    formula = c.elements("f").isNotEmpty(),
                )
            }
            require(cells.size <= 100000 && cells.map { it.ref }.distinct().size == cells.size) {
                "XLSX_CELL_LIMIT_OR_DUPLICATE"
            }
            KmpSheet(
                ordinal = index + 1,
                name = sheet.attr("name"),
                hidden = sheet.attr("state") in setOf("hidden", "veryHidden"),
                cells = cells,
                merges = doc.elements("mergeCell").map { it.attr("ref") },
            )
        }
        val date1904 = book.elements("workbookPr").firstOrNull()?.attr("date1904") in setOf("1", "true")
        return KmpWorkbook(sheets, date1904)
    }
}

private fun normalizeZipTarget(raw: String): String {
    val parts = mutableListOf<String>()
    for (segment in raw.replace('\\', '/').split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> {
                require(parts.isNotEmpty()) { "XLSX_INVALID_TARGET" }
                parts.removeAt(parts.lastIndex)
            }
            else -> parts += segment
        }
    }
    return parts.joinToString("/")
}

internal fun excelDate(value: String, date1904: Boolean): LocalDate? = runCatching {
    val trimmed = value.trim()
    val serial = parseExactIntegerSerial(trimmed) ?: return null
    require(serial in 0 until 3000000 && (date1904 || serial != 60L))
    if (date1904) LocalDate(1904, 1, 1).plus(serial.toInt(), DateTimeUnit.DAY)
    else LocalDate(1899, 12, 31).plus((serial - if (serial > 60) 1 else 0).toInt(), DateTimeUnit.DAY)
}.getOrNull()

private fun parseExactIntegerSerial(raw: String): Long? {
    if (raw.isEmpty()) return null
    val dot = raw.indexOf('.')
    if (dot < 0) return raw.toLongOrNull()
    val intPart = raw.substring(0, dot)
    val fracPart = raw.substring(dot + 1)
    if (fracPart.isEmpty() || fracPart.any { it != '0' }) return null
    return intPart.toLongOrNull()
}
