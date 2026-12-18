package pt.entreturnos.kmpproof

import kotlin.math.abs

/**
 * Pure-Kotlin multiplatform BIFF12 (.xlsb) reader for commonMain (Android + iOS).
 * Matches JVM Xlsb bounds and semantics: values only, never evaluates formulas,
 * enforces part/total byte and cell limits via [BoundedZipArchive] and [StrictXml].
 */
internal object KmpXlsb {
    private const val MAX_CELLS_PER_SHEET = 100_000
    private const val MAX_STRING_CHARS = 1_048_576

    private const val BRT_ROW_HDR = 0x0000
    private const val BRT_CELL_RK = 0x0002
    private const val BRT_CELL_ERROR = 0x0003
    private const val BRT_CELL_BOOL = 0x0004
    private const val BRT_CELL_REAL = 0x0005
    private const val BRT_CELL_ST = 0x0006
    private const val BRT_CELL_ISST = 0x0007
    private const val BRT_FMLA_STRING = 0x0008
    private const val BRT_FMLA_NUM = 0x0009
    private const val BRT_FMLA_BOOL = 0x000A
    private const val BRT_FMLA_ERROR = 0x000B
    private const val BRT_CELL_BLANK = 0x0001
    private const val BRT_AC_BEGIN = 0x0025
    private const val BRT_AC_END = 0x0026
    private const val BRT_CELL_RSTRING = 0x003E
    private const val BRT_BEGIN_SHEET_DATA = 0x0091
    private const val BRT_END_SHEET_DATA = 0x0092
    private const val BRT_ARR_FMLA = 0x01AA
    private const val BRT_SHR_FMLA = 0x01AB
    private const val BRT_TABLE = 0x01AC
    private const val BRT_RW_DESCENT = 0x0400
    private const val BRT_SST_ITEM = 0x0013
    private const val BRT_FMT = 0x002C
    private const val BRT_XF = 0x002F
    private const val BRT_WB_PROP = 0x0099
    private const val BRT_BUNDLE_SH = 0x009C
    private const val BRT_MERGE_CELL = 0x00B0
    private const val BRT_BEGIN_CELL_XFS = 0x0269
    private const val BRT_END_CELL_XFS = 0x026A

    private val FMT_STRIP_REGEX = Regex("\"[^\"]*\"|\\\\.|\\[[^]]*]")

    fun read(zip: BoundedZipArchive): KmpWorkbook {
        val sharedStrings = mutableListOf<String>()
        if (zip.contains("xl/sharedStrings.bin")) {
            forEachRecord(zip.readEntry("xl/sharedStrings.bin")) { id, payload ->
                if (id == BRT_SST_ITEM && payload.size >= 5) {
                    sharedStrings += readXlWideString(payload, 1).first
                }
            }
        }

        val dateStyles = mutableSetOf<Int>()
        if (zip.contains("xl/styles.bin")) {
            val numFmts = mutableMapOf<Int, String>()
            val cellXfs = mutableListOf<Int>()
            var inCellXfs = false
            forEachRecord(zip.readEntry("xl/styles.bin")) { id, payload ->
                when (id) {
                    BRT_FMT -> if (payload.size >= 6) {
                        numFmts[u16(payload, 0)] = readXlWideString(payload, 2).first
                    }
                    BRT_BEGIN_CELL_XFS -> inCellXfs = true
                    BRT_END_CELL_XFS -> inCellXfs = false
                    BRT_XF -> if (inCellXfs && payload.size >= 4) {
                        cellXfs += u16(payload, 2)
                    }
                }
            }
            cellXfs.forEachIndexed { index, numFmtId ->
                val fmt = numFmts[numFmtId].orEmpty().replace(FMT_STRIP_REGEX, "").lowercase()
                if (numFmtId in 14..17 || numFmtId == 22 || numFmtId in 27..36 || numFmtId in 50..58 || ('y' in fmt || 'd' in fmt)) {
                    dateStyles += index
                }
            }
        }

        val relsDoc = StrictXml.parse(zip.readEntry("xl/_rels/workbook.bin.rels"))
        val rels = relsDoc.elements("Relationship")
            .filter { it.attr("TargetMode") != "External" }
            .associate { it.attr("Id") to it.attr("Target") }

        var date1904 = false
        data class SheetMeta(val name: String, val hidden: Boolean, val part: String)
        val sheetMetas = mutableListOf<SheetMeta>()
        forEachRecord(zip.readEntry("xl/workbook.bin")) { id, payload ->
            when (id) {
                BRT_WB_PROP -> if (payload.size >= 4) {
                    date1904 = (u32(payload, 0) and 1) != 0
                }
                BRT_BUNDLE_SH -> if (payload.size >= 16) {
                    val hsState = u32(payload, 0)
                    val (relId, nextOff) = readXlWideString(payload, 8)
                    val (name, _) = readXlWideString(payload, nextOff)
                    val target = rels[relId] ?: error("XLSX_EXTERNAL_OR_MISSING_SHEET")
                    val part = resolveXlPart("xl/", target)
                    sheetMetas += SheetMeta(name, hsState != 0, part)
                }
            }
        }

        val sheets = sheetMetas.mapIndexed { index, meta ->
            val cells = mutableListOf<KmpCell>()
            val seenRefs = HashSet<String>()
            val merges = mutableListOf<String>()
            var currentRow = -1
            var inSheetData = false
            var acDepth = 0

            forEachRecord(zip.readEntry(meta.part)) { id, payload ->
                when (id) {
                    BRT_BEGIN_SHEET_DATA -> inSheetData = true
                    BRT_END_SHEET_DATA -> inSheetData = false
                    BRT_AC_BEGIN -> if (inSheetData) acDepth++
                    BRT_AC_END -> if (inSheetData && acDepth > 0) acDepth--
                    BRT_ROW_HDR -> {
                        require(payload.size >= 4) { "XLSB_TRUNCATED_ROW" }
                        currentRow = u32(payload, 0)
                        require(currentRow in 0..1_048_575) { "XLSX_INVALID_CELL" }
                    }
                    BRT_CELL_BLANK, BRT_ARR_FMLA, BRT_SHR_FMLA, BRT_TABLE, BRT_RW_DESCENT -> Unit
                    BRT_MERGE_CELL -> {
                        require(payload.size >= 16) { "XLSB_TRUNCATED_MERGE" }
                        val r1 = u32(payload, 0); val r2 = u32(payload, 4)
                        val c1 = u32(payload, 8); val c2 = u32(payload, 12)
                        require(r1 in 0..1_048_575 && r2 in r1..1_048_575 && c1 in 0..16383 && c2 in c1..16383) { "XLSX_INVALID_CELL" }
                        merges += "${colLetters(c1)}${r1 + 1}:${colLetters(c2)}${r2 + 1}"
                    }
                    BRT_CELL_RK, BRT_CELL_ERROR, BRT_CELL_BOOL, BRT_CELL_REAL, BRT_CELL_ST, BRT_CELL_ISST, BRT_CELL_RSTRING,
                    BRT_FMLA_STRING, BRT_FMLA_NUM, BRT_FMLA_BOOL, BRT_FMLA_ERROR -> {
                        require(currentRow >= 0 && payload.size >= 8) { "XLSB_INVALID_CELL_RECORD" }
                        val col = u32(payload, 0)
                        require(col in 0..16383) { "XLSX_INVALID_CELL" }
                        val styleRef = u32(payload, 4) and 0x00FFFFFF
                        val ref = "${colLetters(col)}${currentRow + 1}"
                        require(seenRefs.add(ref) && cells.size < MAX_CELLS_PER_SHEET) { "XLSX_CELL_LIMIT_OR_DUPLICATE" }
                        val isFormula = id in BRT_FMLA_STRING..BRT_FMLA_ERROR
                        val isNumeric = id == BRT_CELL_RK || id == BRT_CELL_REAL || id == BRT_FMLA_NUM
                        val text = when (id) {
                            BRT_CELL_RK -> {
                                require(payload.size >= 12) { "XLSB_TRUNCATED_CELL" }
                                formatDouble(decodeRk(u32(payload, 8)))
                            }
                            BRT_CELL_REAL, BRT_FMLA_NUM -> {
                                require(payload.size >= 16) { "XLSB_TRUNCATED_CELL" }
                                formatDouble(f64(payload, 8))
                            }
                            BRT_CELL_BOOL, BRT_FMLA_BOOL -> {
                                require(payload.size >= 9) { "XLSB_TRUNCATED_CELL" }
                                if (payload[8].toInt() != 0) "TRUE" else "FALSE"
                            }
                            BRT_CELL_ST, BRT_FMLA_STRING -> readXlWideString(payload, 8).first
                            BRT_CELL_RSTRING -> {
                                require(payload.size >= 13) { "XLSB_TRUNCATED_CELL" }
                                readXlWideString(payload, 9).first
                            }
                            BRT_CELL_ISST -> {
                                require(payload.size >= 12) { "XLSB_TRUNCATED_CELL" }
                                val isst = u32(payload, 8)
                                sharedStrings.getOrNull(isst) ?: error("XLSX_INVALID_STRING")
                            }
                            else -> ""
                        }
                        cells += KmpCell(ref, text, isNumeric, styleRef in dateStyles, isFormula)
                    }
                    else -> {
                        if (inSheetData && acDepth == 0) error("XLSB_UNSUPPORTED_SHEET_DATA_RECORD")
                    }
                }
            }

            val comments = mutableMapOf<String, MutableList<String>>()
            val sheetFileName = meta.part.substringAfterLast('/')
            val sheetDir = meta.part.substringBeforeLast('/')
            val sheetRelsPath = "$sheetDir/_rels/$sheetFileName.rels"
            if (zip.contains(sheetRelsPath)) {
                val sheetRels = StrictXml.parse(zip.readEntry(sheetRelsPath)).elements("Relationship")
                    .filter { it.attr("TargetMode") != "External" }
                for (rel in sheetRels) {
                    val target = rel.attr("Target")
                    if (target.contains("threadedComment", ignoreCase = true)) {
                        val commentPart = resolveXlPart("$sheetDir/", target)
                        if (zip.contains(commentPart)) {
                            val tcDoc = StrictXml.parse(zip.readEntry(commentPart))
                            for (tc in tcDoc.elements("threadedComment")) {
                                val ref = tc.attr("ref")
                                val text = tc.elements("text").firstOrNull()?.textContent.orEmpty().trim()
                                if (ref.isNotBlank() && text.isNotBlank()) {
                                    comments.getOrPut(ref) { mutableListOf() }.add(text)
                                }
                            }
                        }
                    }
                }
            }

            KmpSheet(index + 1, meta.name, meta.hidden, cells, merges, comments)
        }

        return KmpWorkbook(sheets, date1904)
    }

    private fun resolveXlPart(baseDir: String, target: String): String {
        val raw = if (target.startsWith('/')) target.drop(1) else "$baseDir$target"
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
        val normalized = parts.joinToString("/")
        require(normalized.startsWith("xl/") && !normalized.contains("../")) { "XLSX_INVALID_TARGET" }
        return normalized
    }

    private inline fun forEachRecord(data: ByteArray, onRecord: (id: Int, payload: ByteArray) -> Unit) {
        var pos = 0
        val n = data.size
        while (pos < n) {
            val b0 = data[pos++].toInt() and 0xFF
            var recId = b0 and 0x7F
            if ((b0 and 0x80) != 0) {
                require(pos < n) { "XLSB_TRUNCATED_ID" }
                val b1 = data[pos++].toInt() and 0xFF
                recId = recId or ((b1 and 0x7F) shl 7)
            }
            var recLen = 0
            var shift = 0
            var done = false
            for (i in 0 until 4) {
                require(pos < n) { "XLSB_TRUNCATED_LEN" }
                val b = data[pos++].toInt() and 0xFF
                recLen = recLen or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) {
                    done = true
                    break
                }
                shift += 7
            }
            require(done && recLen >= 0 && pos + recLen <= n) { "XLSB_TRUNCATED_PAYLOAD" }
            val payload = data.copyOfRange(pos, pos + recLen)
            pos += recLen
            onRecord(recId, payload)
        }
    }

    private fun u16(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)

    private fun f64(buf: ByteArray, offset: Int): Double {
        var bits = 0L
        for (i in 0 until 8) {
            bits = bits or ((buf[offset + i].toLong() and 0xFFL) shl (i * 8))
        }
        return Double.fromBits(bits)
    }

    private fun readXlWideString(buf: ByteArray, offset: Int): Pair<String, Int> {
        require(offset + 4 <= buf.size) { "XLSB_TRUNCATED_STRING" }
        val cch = u32(buf, offset)
        require(cch in 0..MAX_STRING_CHARS) { "XLSB_STRING_LIMIT" }
        val byteLen = cch * 2
        val start = offset + 4
        require(start + byteLen <= buf.size) { "XLSB_TRUNCATED_STRING" }
        val chars = CharArray(cch) { idx ->
            val o = start + idx * 2
            ((buf[o].toInt() and 0xFF) or ((buf[o + 1].toInt() and 0xFF) shl 8)).toChar()
        }
        return chars.concatToString() to (start + byteLen)
    }

    private fun decodeRk(rk: Int): Double {
        val div100 = (rk and 1) != 0
        val isInt = (rk and 2) != 0
        var value = if (isInt) {
            (rk shr 2).toDouble()
        } else {
            Double.fromBits((rk.toLong() and 0xFFFFFFFCL) shl 32)
        }
        if (div100) value /= 100.0
        return value
    }

    private fun formatDouble(value: Double): String {
        if (!value.isFinite()) return ""
        val longVal = value.toLong()
        return if (abs(value - longVal.toDouble()) == 0.0) longVal.toString() else value.toString()
    }

    internal fun colLetters(zeroBasedCol: Int): String {
        var c = zeroBasedCol + 1
        val sb = StringBuilder()
        while (c > 0) {
            val rem = (c - 1) % 26
            sb.append(('A'.code + rem).toChar())
            c = (c - 1) / 26
        }
        return sb.reverse().toString()
    }
}
