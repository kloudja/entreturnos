package pt.entreturnos.kmpproof

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Pure-Kotlin BIFF12 (.xlsb) synthetic fixture generator for cross-platform commonTest and JVM oracle parity. */
internal object SyntheticXlsbFixture {
    private fun MutableList<Byte>.putU16(v: Int) {
        add((v and 0xFF).toByte()); add(((v ushr 8) and 0xFF).toByte())
    }
    private fun MutableList<Byte>.putU32(v: Int) {
        add((v and 0xFF).toByte()); add(((v ushr 8) and 0xFF).toByte())
        add(((v ushr 16) and 0xFF).toByte()); add(((v ushr 24) and 0xFF).toByte())
    }
    private fun MutableList<Byte>.putF64(v: Double) {
        val bits = v.toBits()
        for (i in 0 until 8) add(((bits ushr (i * 8)) and 0xFFL).toByte())
    }
    private fun MutableList<Byte>.putXlWideString(s: String) {
        putU32(s.length)
        for (ch in s) {
            val code = ch.code
            add((code and 0xFF).toByte())
            add(((code ushr 8) and 0xFF).toByte())
        }
    }
    private fun MutableList<Byte>.putRec(id: Int, payload: List<Byte>) {
        if (id < 0x80) {
            add(id.toByte())
        } else {
            add(((id and 0x7F) or 0x80).toByte())
            add(((id ushr 7) and 0x7F).toByte())
        }
        var len = payload.size
        while (true) {
            var b = len and 0x7F
            len = len ushr 7
            if (len != 0) b = b or 0x80
            add(b.toByte())
            if (len == 0) break
        }
        addAll(payload)
    }

    private fun colName(n: Int): String = if (n <= 26) ('A'.code + n - 1).toChar().toString() else colName((n - 1) / 26) + colName((n - 1) % 26 + 1)

    fun buildLouresSyntheticXlsbBytes(): ByteArray {
        val cells = linkedMapOf<String, String>(
            "L1" to "Telemedicina Setembro",
            "A2" to "UCSP Norte",
            "A3" to "Enfermeiros",
            "A4" to "Ana Exemplo",
            "A5" to "Beatriz Modelo",
            "A8" to "UCSP Sul",
            "A9" to "Enfermeiros",
            "A10" to "Ana Exemplo",
        )
        for (hr in listOf(3, 9)) {
            (1..30).forEach { d -> cells["${colName(d + 1)}$hr"] = "$d" }
        }
        cells["C4"] = "M/T"     // Day 2: 08:00-13:00 + 14:00-17:00
        cells["D4"] = "M"       // Day 3: M at UCSP Norte
        cells["D10"] = "T"      // Day 3: T at UCSP Sul
        cells["E4"] = "FE"      // Non-working
        cells["F4"] = "Dç"      // Non-working with cedilla
        cells["G4"] = "LM"      // Non-working
        cells["AM5"] = "Dia 02/09 saiu às 16h30" // Colleague's note (must not quarantine Ana)

        val sst = LinkedHashMap<String, Int>()
        fun intern(s: String): Int = sst.getOrPut(s) { sst.size }
        cells.values.forEach { if (it.toDoubleOrNull() == null) intern(it) }

        val wb = mutableListOf<Byte>()
        wb.putRec(0x0099, mutableListOf<Byte>().apply { putU32(0) })
        wb.putRec(0x009C, mutableListOf<Byte>().apply {
            putU32(0); putU32(1); putXlWideString("rId1"); putXlWideString("Setembro 2032 ")
        })

        val sstBuf = mutableListOf<Byte>()
        for (str in sst.keys) {
            sstBuf.putRec(0x0013, mutableListOf<Byte>().apply { add(0); putXlWideString(str) })
        }

        val stylesBuf = mutableListOf<Byte>()
        stylesBuf.putRec(0x0269, mutableListOf<Byte>().apply { putU32(1) })
        stylesBuf.putRec(0x002F, listOf(0, 0, 0, 0))
        stylesBuf.putRec(0x026A, emptyList())

        val ws = mutableListOf<Byte>()
        for ((r, rowCells) in cells.entries.groupBy { row(it.key) }.entries.sortedBy { it.key }) {
            ws.putRec(0x0000, mutableListOf<Byte>().apply { putU32(r - 1) })
            for ((ref, value) in rowCells.sortedBy { column(it.key) }) {
                val cIdx = column(ref) - 1
                val num = value.toDoubleOrNull()
                if (num != null) {
                    ws.putRec(0x0005, mutableListOf<Byte>().apply { putU32(cIdx); putU32(0); putF64(num) })
                } else {
                    ws.putRec(0x0007, mutableListOf<Byte>().apply { putU32(cIdx); putU32(0); putU32(intern(value)) })
                }
            }
        }

        val relNs = "http://schemas.openxmlformats.org/package/2006/relationships"
        val docRel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val ct = "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"bin\" ContentType=\"application/vnd.ms-excel.sheet.binary.macroEnabled.main\"/>" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "</Types>"
        val wbRels = "<Relationships xmlns=\"$relNs\"><Relationship Id=\"rId1\" Type=\"$docRel/worksheet\" Target=\"worksheets/sheet1.bin\"/></Relationships>"

        return writeStoredZip(
            listOf(
                "[Content_Types].xml" to ct.encodeToByteArray(),
                "xl/workbook.bin" to wb.toByteArray(),
                "xl/_rels/workbook.bin.rels" to wbRels.encodeToByteArray(),
                "xl/sharedStrings.bin" to sstBuf.toByteArray(),
                "xl/styles.bin" to stylesBuf.toByteArray(),
                "xl/worksheets/sheet1.bin" to ws.toByteArray(),
            ),
        )
    }

    val louresKmpConfig = KmpSourceConfig(
        sourceId = "source-3",
        personKey = "person-ana",
        exactName = "Ana Exemplo",
        allowCombinedCodes = true,
        dictionary = KmpCodeDictionary(
            listOf(
                KmpCodeDefinition("M", KmpCodeKind.WORKING, LocalTime(8, 0), LocalTime(13, 0), 0),
                KmpCodeDefinition("T", KmpCodeKind.WORKING, LocalTime(14, 0), LocalTime(17, 0), 0),
                KmpCodeDefinition("FE", KmpCodeKind.NON_WORKING),
                KmpCodeDefinition("LM", KmpCodeKind.NON_WORKING),
                KmpCodeDefinition("Dç", KmpCodeKind.NON_WORKING),
            ),
        ),
        requireInSheetLegend = false,
        scopeTimeNotesToPersonRow = true,
        trackSubUnitBlocks = true,
    )
}

class KmpXlsbProofTest {
    private val parser = KmpScheduleParser()

    @Test
    fun syntheticLouresXlsbParsesMultiUnitPresetAndScopedNotesCrossPlatform() {
        val bytes = SyntheticXlsbFixture.buildLouresSyntheticXlsbBytes()
        val result = parser.parseBytes(bytes, SyntheticXlsbFixture.louresKmpConfig)

        assertEquals(1, result.inspectedSheets)
        assertEquals(2, result.matchedRows)
        assertEquals(4, result.shifts.size)
        assertEquals(listOf(LocalDate(2032, 9, 2), LocalDate(2032, 9, 2), LocalDate(2032, 9, 3), LocalDate(2032, 9, 3)), result.shifts.map { it.localDate })
        assertEquals(960L, result.shifts.sumOf { it.workedMinutes!! })
        assertEquals(setOf("UCSP Norte", "UCSP Sul"), result.shifts.mapNotNull { it.sourceEvidence.single().subUnit }.toSet())
        assertTrue(result.warnings.none { it.personKey != null })
        assertTrue(result.warnings.any { it.code == "UNSTRUCTURED_TIME_NOTE" && it.cell == "AM5" && it.personKey == null })
    }

    @Test
    fun corruptXlsbFailsClosed() {
        val badXlsb = writeStoredZip(
            listOf(
                "[Content_Types].xml" to "<Types/>".encodeToByteArray(),
                "xl/workbook.bin" to byteArrayOf(0x9C.toByte(), 0x01, 0xFF.toByte()),
            ),
        )
        val res = parser.parseBytes(badXlsb, SyntheticXlsbFixture.louresKmpConfig)
        assertTrue(res.shifts.isEmpty())
        assertEquals(listOf("UNREADABLE_XLSX"), res.warnings.map { it.code })
    }
}
