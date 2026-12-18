package escala

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalTime
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun putVarInt(out: ByteArrayOutputStream, value: Int) {
    var v = value
    while (true) {
        var b = v and 0x7F
        v = v ushr 7
        if (v != 0) b = b or 0x80
        out.write(b)
        if (v == 0) break
    }
}

private fun putRec(out: ByteArrayOutputStream, id: Int, payload: ByteArray) {
    if (id < 0x80) {
        out.write(id)
    } else {
        out.write((id and 0x7F) or 0x80)
        out.write((id ushr 7) and 0x7F)
    }
    putVarInt(out, payload.size)
    out.write(payload)
}

private fun xlWideStringBytes(text: String): ByteArray {
    val utf16 = text.toByteArray(Charsets.UTF_16LE)
    val buf = ByteBuffer.allocate(4 + utf16.size).order(ByteOrder.LITTLE_ENDIAN)
    buf.putInt(text.length)
    buf.put(utf16)
    return buf.array()
}

private fun leInt(vararg values: Int): ByteArray {
    val buf = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    values.forEach { buf.putInt(it) }
    return buf.array()
}

internal data class SyntheticXlsbSheet(
    val name: String,
    val hidden: Boolean = false,
    val cells: Map<String, String>,
    val formulas: Set<String> = emptySet(),
    val comments: Map<String, String> = emptyMap(),
)

/** Builds a 100% synthetic BIFF12 (.xlsb) workbook for deterministic offline tests. */
internal fun buildSyntheticXlsbBytes(sheets: List<SyntheticXlsbSheet>, date1904: Boolean = false): ByteArray {
    val sst = LinkedHashMap<String, Int>()
    fun intern(s: String): Int = sst.getOrPut(s) { sst.size }
    sheets.forEach { s -> s.cells.values.forEach { if (it.toDoubleOrNull() == null) intern(it) } }

    val zipOut = ByteArrayOutputStream()
    ZipOutputStream(zipOut).use { zip ->
        fun part(name: String, data: ByteArray) {
            zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
        }
        val relNs = "http://schemas.openxmlformats.org/package/2006/relationships"
        val docRel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

        part("[Content_Types].xml", (
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"bin\" ContentType=\"application/vnd.ms-excel.sheet.binary.macroEnabled.main\"/>" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "</Types>"
            ).toByteArray())

        // xl/workbook.bin
        val wb = ByteArrayOutputStream()
        putRec(wb, 0x0099, leInt(if (date1904) 1 else 0)) // BrtWbProp
        sheets.forEachIndexed { i, s ->
            val p = ByteArrayOutputStream()
            p.write(leInt(if (s.hidden) 1 else 0, i + 1))
            p.write(xlWideStringBytes("rId${i + 1}"))
            p.write(xlWideStringBytes(s.name))
            putRec(wb, 0x009C, p.toByteArray()) // BrtBundleSh
        }
        part("xl/workbook.bin", wb.toByteArray())

        // xl/_rels/workbook.bin.rels
        val wbRels = "<Relationships xmlns=\"$relNs\">" +
            sheets.indices.joinToString("") { i ->
                "<Relationship Id=\"rId${i + 1}\" Type=\"$docRel/worksheet\" Target=\"worksheets/sheet${i + 1}.bin\"/>"
            } + "</Relationships>"
        part("xl/_rels/workbook.bin.rels", wbRels.toByteArray())

        // xl/sharedStrings.bin
        val sstBuf = ByteArrayOutputStream()
        for (str in sst.keys) {
            val item = ByteArrayOutputStream()
            item.write(0) // flags
            item.write(xlWideStringBytes(str))
            putRec(sstBuf, 0x0013, item.toByteArray())
        }
        part("xl/sharedStrings.bin", sstBuf.toByteArray())

        // xl/styles.bin (minimal CellXFs with style 0 general)
        val stylesBuf = ByteArrayOutputStream()
        putRec(stylesBuf, 0x0269, leInt(1)) // BrtBeginCellXFs
        putRec(stylesBuf, 0x002F, byteArrayOf(0, 0, 0, 0)) // BrtXF general
        putRec(stylesBuf, 0x026A, ByteArray(0)) // BrtEndCellXFs
        part("xl/styles.bin", stylesBuf.toByteArray())

        // Worksheets
        var commentIndex = 0
        sheets.forEachIndexed { idx, sheet ->
            val ws = ByteArrayOutputStream()
            val byRow = sheet.cells.entries.groupBy { row(it.key) }.toSortedMap()
            for ((r, entries) in byRow) {
                putRec(ws, 0x0000, leInt(r - 1)) // BrtRowHdr
                for ((ref, value) in entries.sortedBy { column(it.key) }) {
                    val colIdx = column(ref) - 1
                    val isFormula = ref in sheet.formulas
                    val numVal = value.toDoubleOrNull()
                    if (isFormula) {
                        if (numVal != null) {
                            val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                            b.putInt(colIdx); b.putInt(0); b.putDouble(numVal)
                            putRec(ws, 0x0009, b.array())
                        } else {
                            val p = ByteArrayOutputStream()
                            p.write(leInt(colIdx, 0)); p.write(xlWideStringBytes(value))
                            putRec(ws, 0x0008, p.toByteArray())
                        }
                    } else if (numVal != null) {
                        val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                        b.putInt(colIdx); b.putInt(0); b.putDouble(numVal)
                        putRec(ws, 0x0005, b.array()) // BrtCellReal
                    } else {
                        val sstIdx = intern(value)
                        putRec(ws, 0x0007, leInt(colIdx, 0, sstIdx)) // BrtCellIsst
                    }
                }
            }
            part("xl/worksheets/sheet${idx + 1}.bin", ws.toByteArray())

            if (sheet.comments.isNotEmpty()) {
                commentIndex++
                val sRel = "<Relationships xmlns=\"$relNs\">" +
                    "<Relationship Id=\"rTc1\" Type=\"http://schemas.microsoft.com/office/2017/10/relationships/threadedComment\" Target=\"../threadedComments/threadedComment$commentIndex.xml\"/>" +
                    "</Relationships>"
                part("xl/worksheets/_rels/sheet${idx + 1}.bin.rels", sRel.toByteArray())
                val tcXml = "<ThreadedComments xmlns=\"http://schemas.microsoft.com/office/spreadsheetml/2018/threadedcomments\">" +
                    sheet.comments.entries.joinToString("") { (ref, txt) ->
                        "<threadedComment ref=\"$ref\"><text>$txt</text></threadedComment>"
                    } + "</ThreadedComments>"
                part("xl/threadedComments/threadedComment$commentIndex.xml", tcXml.toByteArray())
            }
        }
    }
    return zipOut.toByteArray()
}

private fun pdfEscape(text: String): String =
    text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")

private data class PdfDrawText(val x: Double, val yTopDown: Double, val text: String, val rgb: String = "0 0 0")

/** Builds a minimal 100% synthetic vector PDF matching SISQUAL coordinate conventions (optional FlateDecode). */
private fun buildSyntheticVectorPdf(pages: List<List<PdfDrawText>>, compress: Boolean = false): ByteArray {
    val out = ByteArrayOutputStream()
    out.write("%PDF-1.4\n".toByteArray(Charsets.ISO_8859_1))
    var objNum = 1
    for (pageItems in pages) {
        val sb = StringBuilder()
        sb.append("q\n1 0 0 -1 0 842 cm\n")
        for (item in pageItems) {
            sb.append("BT\n${item.rgb} rg\n/F0 -8 Tf\n1 0 0 1 ${item.x} ${item.yTopDown} Tm\n(${pdfEscape(item.text)}) Tj\nET\n")
        }
        sb.append("Q\n")
        val raw = sb.toString().toByteArray(Charsets.ISO_8859_1)
        val payload = if (compress) {
            val z = ByteArrayOutputStream()
            DeflaterOutputStream(z).use { it.write(raw) }
            z.toByteArray()
        } else raw
        val filter = if (compress) "/Filter /FlateDecode " else ""
        out.write("$objNum 0 obj\n<< ${filter}/Length ${payload.size} >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
        out.write(payload)
        out.write("\nendstream\nendobj\n".toByteArray(Charsets.ISO_8859_1))
        objNum++
    }
    out.write("%%EOF\n".toByteArray(Charsets.ISO_8859_1))
    return out.toByteArray()
}

private fun colName(n: Int): String = if (n <= 26) ('A'.code + n - 1).toChar().toString() else colName((n - 1) / 26) + colName((n - 1) % 26 + 1)

internal fun runMultiInstitutionTests(dir: Path): Int {
    var passed = 0
    fun test(name: String, block: () -> Unit) { block(); passed++; println("PASS $name") }

    val parser = ScheduleParser()
    val pdfParser = SisqualPdfParser()

    test("XLSB person labels and workplace pause fallback") {
        val cells = linkedMapOf(
            "A1" to "Maio 2032", "A2" to "Enfermeiros", "A3" to "Pessoa Fictícia",
            "H3" to "M", "A4" to "M - 09:00 às 13:00",
        )
        (1..31).forEach { day -> cells["${colName(day + 1)}2"] = day.toString() }
        val path = Files.createTempFile(dir, "synthetic-break-", ".xlsb")
        Files.write(path, buildSyntheticXlsbBytes(listOf(SyntheticXlsbSheet("Maio 2032", cells = cells))))
        check(listPersonLabels(path) == listOf("Pessoa Fictícia"))
        val config = SourceConfig("workplace", "synthetic-person", "Pessoa Fictícia", defaultUnpaidBreakMinutes = 30)
        check(parser.parse(path, config).shifts.single().workedMinutes == 210L)
        check(parser.parse(path, config.copy(defaultUnpaidBreakMinutes = null)).shifts.single().workedMinutes == null)
    }

    test("synthetic ULS Loures XLSB: multi-unit blocks, preset without legend, absences, scoped time notes & overlaps") {
        // Synthetic sheet 1 (visible, trailing space in tab name like real Loures)
        val sepCells = linkedMapOf<String, String>(
            "L1" to "Telemedicina Setembro",
            "A2" to "UCSP Norte",
            "A3" to "Enfermeiros",
            "A4" to "Ana Exemplo",
            "A5" to "Beatriz Modelo",
            "A6" to "Auxiliares (AO)",
            "A9" to "UCSP Centro",
            "A10" to "Enfermeiros",
            "A11" to "Ana Exemplo",
            "A12" to "UCSP Sul",
            "A13" to "Enfermeiros",
            "A14" to "Ana Exemplo",
        )
        for (hdrRow in listOf(3, 6, 10, 13)) {
            (1..30).forEach { d -> sepCells["${colName(d + 1)}$hdrRow"] = "$d" }
        }
        // Ana Exemplo shifts across UCSP Norte, Centro & Sul:
        // Day 2: M/T at UCSP Norte (08:00-13:00 + 14:00-17:00 = 480 min)
        // Day 3: M at UCSP Norte + T at UCSP Sul (valid split across 2 UCSPs, 480 min, no overlap)
        // Day 4: M/T at UCSP Norte + M at UCSP Centro (overlap across 2 UCSPs -> MUST emit SHIFT_OVERLAP)
        // Day 5..9: Non-working absence codes FE, Fe, LM, Dç, LC, FA -> zero shifts, zero unknown warnings
        // Day 10: unconfirmed '*' -> MUST emit UNKNOWN_OR_AMBIGUOUS_CODE
        sepCells["C4"] = "M/T"
        sepCells["D4"] = "M"
        sepCells["D14"] = "T"
        sepCells["E4"] = "M/T"
        sepCells["E11"] = "M"
        sepCells["F4"] = "FE"
        sepCells["G4"] = "Fe"
        sepCells["H4"] = "LM"
        sepCells["I4"] = "Dç"
        sepCells["J4"] = "LC"
        sepCells["K4"] = "FA"
        sepCells["L4"] = "*"
        // Another colleague (Beatriz Modelo, row 5) has an unstructured coordinator time note in col AM!
        // Under scoped mode this must NOT quarantine Ana Exemplo's sheet.
        sepCells["AM5"] = "Dia 02/09 saiu às 16h15"

        // Synthetic hidden sheet (Aug 2032) with Ana Exemplo having a threaded comment with clock time on her own row
        val augCells = linkedMapOf<String, String>(
            "A2" to "UCSP Norte",
            "A3" to "Enfermeiros",
            "A4" to "Ana Exemplo",
            "C4" to "M",
        )
        (1..31).forEach { d -> augCells["${colName(d + 1)}3"] = "$d" }

        val xlsbBytes = buildSyntheticXlsbBytes(
            listOf(
                SyntheticXlsbSheet("Agosto 2032", hidden = true, cells = augCells, comments = mapOf("C4" to "Entrou às 08h30")),
                SyntheticXlsbSheet("Setembro 2032 ", hidden = false, cells = sepCells),
            ),
        )
        val xlsbFile = Files.createTempFile(dir, "synthetic-loures-", ".xlsb")
        Files.write(xlsbFile, xlsbBytes)

        val louresPreset = PresetRegistry.find(PresetRegistry.PRECISE_ULS_LOURES)!!
        val cfg = louresPreset.toSourceConfig("source-3", "person-ana", "Ana Exemplo", includeHidden = false)
        val res = parser.parse(xlsbFile, cfg)

        check(res.inspectedSheets == 1 && res.matchedRows == 3)
        // Day 2: 2 shifts (M+T Norte), Day 3: 2 shifts (M Norte + T Sul), Day 4: 3 shifts (M+T Norte + M Centro) => 7 shifts total
        check(res.shifts.size == 7) { "Expected 7 shifts, got ${res.shifts.size}" }
        val subUnits = res.shifts.mapNotNull { it.sourceEvidence.firstOrNull()?.subUnit }.toSet()
        check(subUnits == setOf("UCSP Norte", "UCSP Centro", "UCSP Sul")) { "Got subUnits=$subUnits" }
        check(res.shifts.all { it.sourceEvidence.single().timeBasis == TimeBasis.PRESET_DICTIONARY })
        check(res.shifts.all { it.unpaidBreakMinutes == 0 })
        // Day 2 total worked = 480 min; Day 3 split across Norte+Sul = 480 min
        check(res.shifts.filter { it.localDate == LocalDate.of(2032, 9, 2) }.sumOf { it.workedMinutes!! } == 480L)
        check(res.shifts.filter { it.localDate == LocalDate.of(2032, 9, 3) }.sumOf { it.workedMinutes!! } == 480L)
        // Day 4 overlap across UCSP Norte and UCSP Centro MUST raise SHIFT_OVERLAP
        check(res.warnings.any { it.code == "SHIFT_OVERLAP" && it.localDate == LocalDate.of(2032, 9, 4) })
        // '*' on day 10 MUST raise UNKNOWN_OR_AMBIGUOUS_CODE, while FE/Fe/LM/Dç/LC/FA raise ZERO unknown warnings
        val unknownDays = res.warnings.filter { it.code == "UNKNOWN_OR_AMBIGUOUS_CODE" }.map { it.localDate }
        check(unknownDays == listOf(LocalDate.of(2032, 9, 11))) { "Unexpected unknownDays=$unknownDays" }
        // Colleague Beatriz's note in AM5 is non-personal and did NOT wipe out Ana's shifts
        check(res.warnings.none { it.code == "UNSTRUCTURED_TIME_NOTE" && it.personKey != null })
        check(res.warnings.any { it.code == "UNSTRUCTURED_TIME_NOTE" && it.personKey == null && it.cell == "AM5" })

        // Including hidden August sheet surfaces Ana's own threaded comment as a personal UNSTRUCTURED_TIME_NOTE
        // AND suspends the commented cell C4 so unconfirmed times never enter totals!
        val withHidden = parser.parse(xlsbFile, cfg.copy(includeHidden = true))
        check(withHidden.inspectedSheets == 2)
        check(withHidden.warnings.any { it.code == "UNSTRUCTURED_TIME_NOTE" && it.personKey == "person-ana" && it.cell == "C4" })
        check(withHidden.shifts.none { it.localDate == LocalDate.of(2032, 8, 2) }) { "Commented cell C4 must be suspended!" }

        // Own-row unstructured clock note suspends that row's shifts while preserving other rows
        val ownNoteCells = linkedMapOf<String, String>(
            "A2" to "UCSP Norte", "A3" to "Enfermeiros", "A4" to "Ana Exemplo", "C4" to "M", "AM4" to "Saiu às 12h15",
            "A7" to "UCSP Sul", "A8" to "Enfermeiros", "A9" to "Ana Exemplo", "D9" to "T",
        )
        for (hr in listOf(3, 8)) (1..30).forEach { d -> ownNoteCells["${colName(d + 1)}$hr"] = "$d" }
        val ownNoteFile = Files.createTempFile(dir, "synthetic-own-note-", ".xlsb")
        Files.write(ownNoteFile, buildSyntheticXlsbBytes(listOf(SyntheticXlsbSheet("Setembro 2032", cells = ownNoteCells))))
        val ownNoteRes = parser.parse(ownNoteFile, cfg)
        check(ownNoteRes.warnings.any { it.code == "UNSTRUCTURED_TIME_NOTE" && it.personKey == "person-ana" && it.cell == "AM4" })
        check(ownNoteRes.shifts.size == 1 && ownNoteRes.shifts.single().localDate == LocalDate.of(2032, 9, 3)) // Only clean row 9 survives!

        // Same-block homonym collision (2 rows matching via exactName + alias under the same headerRow) rejects that block
        val dupBlockCells = linkedMapOf<String, String>(
            "A2" to "UCSP Norte", "A3" to "Enfermeiros", "A4" to "Ana Exemplo", "C4" to "M", "A5" to "Ana E.", "D5" to "T",
        )
        (1..30).forEach { d -> dupBlockCells["${colName(d + 1)}3"] = "$d" }
        val dupBlockFile = Files.createTempFile(dir, "synthetic-homonym-block-", ".xlsb")
        Files.write(dupBlockFile, buildSyntheticXlsbBytes(listOf(SyntheticXlsbSheet("Setembro 2032", cells = dupBlockCells))))
        val dupBlockRes = parser.parse(dupBlockFile, cfg.copy(aliases = listOf("Ana E.")))
        check(dupBlockRes.shifts.isEmpty() && dupBlockRes.warnings.any { it.code == "AMBIGUOUS_PERSON_MATCH" })

        // Per-unit user override (e.g. 09:00-13:00 unit) overrides preset cleanly
        val customMorning = parser.parse(xlsbFile, cfg.copy(confirmedTimesByCode = mapOf("M" to ConfirmedTimes(LocalTime.of(9, 0), LocalTime.of(13, 0)))))
        check(customMorning.shifts.first { it.localDate == LocalDate.of(2032, 9, 2) && it.startLocalDateTime.toLocalTime() == LocalTime.of(9, 0) }.workedMinutes == 240L)
    }

    test("synthetic IPO Lisboa Internamento SISQUAL PDF: multi-month, overnight, 24/7, M1Reab, M1T1, training & PF") {
        // Synthetic 4-week multi-month period: 24 Nov 2032 - 21 Dec 2032 (starts on leading context day Wed 24? Let's use real Monday 22 Nov 2032 - Sunday 19 Dec 2032, with leading Sunday 21 Nov!)
        val page1 = mutableListOf<PdfDrawText>()
        page1 += PdfDrawText(40.0, 45.0, "Instituto Exemplo de Oncologia, EPE")
        page1 += PdfDrawText(40.0, 58.0, "Cirurgia Geral (INT) - ENF - 4 Sem. - 22 de novembro de 2032 - 19 de dezembro de 2032")
        page1 += PdfDrawText(500.0, 45.0, "Pág. 1 / 2")

        // 29 day columns starting Sunday 21 Nov 2032 through Sunday 19 Dec 2032
        val startColDate = LocalDate.of(2032, 11, 21)
        val weekdayLabels = mapOf(1 to "seg", 2 to "ter", 3 to "qua", 4 to "qui", 5 to "sex", 6 to "sáb", 7 to "dom")
        for (i in 0 until 29) {
            val d = startColDate.plusDays(i.toLong())
            val x = 160.0 + i * 14.0
            page1 += PdfDrawText(x, 80.0, weekdayLabels.getValue(d.dayOfWeek.value))
            val lbl = if (d.dayOfMonth == 1 && d.monthValue == 12) "1-dez" else d.dayOfMonth.toString()
            page1 += PdfDrawText(x, 90.0, lbl)
        }
        // Synthetic Nurse 90001 (y = 115):
        // col 0 (Sun 21 Nov, leading context day): M1T1 (double shift with 30m handover overlap!)
        // col 1 (Mon 22 Nov): M1 + Reab
        // col 2 (Tue 23 Nov): N1 (overnight 22:30-08:30, green PF)
        // col 3 (Wed 24 Nov): F (non-working)
        // col 6 (Sat 27 Nov, weekend): M1 + 8h (training badge, hours unchanged)
        // col 10 (Wed 1 Dec, national holiday): T1 (15:30-23:00 = 450 min)
        // col 11 (Thu 2 Dec): M42 (08:00-15:30 = 450 min)
        // col 12 (Fri 3 Dec): Lf (non-working vacation)
        page1 += PdfDrawText(40.0, 115.0, "90001")
        page1 += PdfDrawText(75.0, 115.0, "ANA EXEMPLO MODELO")
        page1 += PdfDrawText(160.0 + 0 * 14.0, 115.0, "M1T1")
        page1 += PdfDrawText(160.0 + 1 * 14.0, 115.0, "M1")
        page1 += PdfDrawText(160.0 + 1 * 14.0 + 5.0, 115.0, "Reab")
        page1 += PdfDrawText(160.0 + 2 * 14.0, 115.0, "N1", rgb = "0 1 0")
        page1 += PdfDrawText(160.0 + 3 * 14.0, 115.0, "F")
        page1 += PdfDrawText(160.0 + 6 * 14.0, 115.0, "M1")
        page1 += PdfDrawText(160.0 + 6 * 14.0 + 5.0, 115.0, "8h")
        page1 += PdfDrawText(160.0 + 10 * 14.0, 115.0, "T1")
        page1 += PdfDrawText(160.0 + 11 * 14.0, 115.0, "M42")
        page1 += PdfDrawText(160.0 + 12 * 14.0, 115.0, "Lf")

        // Homonym rows 90002 & 90003 sharing identical name (to test AMBIGUOUS_PERSON_MATCH without employeeId!)
        page1 += PdfDrawText(40.0, 130.0, "90002")
        page1 += PdfDrawText(75.0, 130.0, "CARLA MODELO")
        page1 += PdfDrawText(160.0 + 1 * 14.0, 130.0, "M1")
        page1 += PdfDrawText(40.0, 145.0, "90003")
        page1 += PdfDrawText(75.0, 145.0, "CARLA MODELO")
        page1 += PdfDrawText(160.0 + 2 * 14.0, 145.0, "T1")

        // Page 2: SISQUAL Legend
        val page2 = listOf(
            PdfDrawText(40.0, 45.0, "Instituto Exemplo de Oncologia, EPE"),
            PdfDrawText(500.0, 45.0, "Pág. 2 / 2"),
            PdfDrawText(40.0, 75.0, "M1(8)"), PdfDrawText(85.0, 75.0, "Manhã (08:00 - 16:00) - 8h"),
            PdfDrawText(250.0, 75.0, "T1(7:3)"), PdfDrawText(295.0, 75.0, "Tarde (15:30 - 23:00) - 7h 30m"),
            PdfDrawText(40.0, 90.0, "N1(10)"), PdfDrawText(85.0, 90.0, "Noite (22:30 - 08:30) - 10h"),
            PdfDrawText(250.0, 90.0, "M42(7:3)"), PdfDrawText(295.0, 90.0, "Manhã (08:00 - 15:30) - 7h30m"),
            PdfDrawText(40.0, 105.0, "F"), PdfDrawText(85.0, 105.0, "Folga"),
            PdfDrawText(250.0, 105.0, "Lf"), PdfDrawText(295.0, 105.0, "Férias"),
            PdfDrawText(40.0, 120.0, "Reab"), PdfDrawText(85.0, 120.0, "Especialidade de Reabilitação"),
        )

        val ipoPreset = PresetRegistry.find(PresetRegistry.IPO_LISBOA_INTERNAMENTO)!!
        for (compress in listOf(false, true)) {
            val pdfBytes = buildSyntheticVectorPdf(listOf(page1, page2), compress = compress)
            val cfgById = ipoPreset.toSourceConfig("ipo-int", "person-90001", "Ana Exemplo Modelo", employeeId = "90001")

            // Default: leading context day (21 Nov) excluded -> 5 shifts (22 Nov M1Reab, 23 Nov N1 PF, 27 Nov M1 8h, 1 Dec T1, 2 Dec M42)
            val res = pdfParser.parseBytes(pdfBytes, cfgById, includeLeadingContextDay = false)
            check(res.inspectedSheets == 2 && res.matchedRows == 1 && res.shifts.size == 5) { "compress=$compress shifts=${res.shifts.size}" }
            check(res.warnings.isEmpty()) { "Unexpected warnings=${res.warnings}" }
            check(res.shifts[0].sourceEvidence.single().modifiers == listOf("Reab"))
            check(res.shifts[1].endLocalDateTime.toLocalDate() == LocalDate.of(2032, 11, 24)) // overnight N1
            check(res.shifts[1].workedMinutes == 600L && res.shifts[1].sourceEvidence.single().modifiers == listOf("PF"))
            check(res.shifts[2].localDate == LocalDate.of(2032, 11, 27) && res.shifts[2].workedMinutes == 480L)
            check(res.shifts[2].sourceEvidence.single().modifiers == listOf("Formação 8h"))
            check(res.shifts[3].localDate == LocalDate.of(2032, 12, 1) && res.shifts[3].workedMinutes == 450L) // multi-month holiday!
            check(res.shifts[4].localDate == LocalDate.of(2032, 12, 2) && res.shifts[4].workedMinutes == 450L)

            // With leading context day included -> M1T1 merges handover overlap into continuous 08:00-23:00 (900 min)!
            val withLead = pdfParser.parseBytes(pdfBytes, cfgById, includeLeadingContextDay = true)
            check(withLead.shifts.size == 6)
            val doubleShift = withLead.shifts.first { it.localDate == LocalDate.of(2032, 11, 21) }
            check(doubleShift.startLocalDateTime.toLocalTime() == LocalTime.of(8, 0))
            check(doubleShift.endLocalDateTime.toLocalTime() == LocalTime.of(23, 0))
            check(doubleShift.workedMinutes == 900L && doubleShift.sourceEvidence.size == 2)

            // Homonym test without employeeId -> MUST emit AMBIGUOUS_PERSON_MATCH and zero shifts
            val ambig = pdfParser.parseBytes(pdfBytes, ipoPreset.toSourceConfig("ipo-int", "person-carla", "Carla Modelo"))
            check(ambig.shifts.isEmpty() && ambig.warnings.any { it.code == "AMBIGUOUS_PERSON_MATCH" })
            // Resolving same homonym with employeeId selects ONLY 90003
            val resolvedHomonym = pdfParser.parseBytes(pdfBytes, ipoPreset.toSourceConfig("ipo-int", "person-carla", "Carla Modelo", employeeId = "90003"))
            check(resolvedHomonym.shifts.size == 1 && resolvedHomonym.shifts.single().workedMinutes == 450L)
        }
    }

    test("synthetic IPO Hospital de Dia multi-year PDF without Page 2 legend uses hierarchical preset & flags unknown codes") {
        // Multi-year boundary: 20 Dec 2032 - 16 Jan 2033 (Monday 20 Dec -> Sunday 16 Jan, leading Sunday 19 Dec)
        val page1 = mutableListOf<PdfDrawText>()
        page1 += PdfDrawText(40.0, 45.0, "Instituto Exemplo de Oncologia, EPE")
        page1 += PdfDrawText(40.0, 58.0, "Consultas Externas / H.Dia - ENF - 4 Sem. - 20 de dezembro de 2032 - 16 de janeiro de 2033")
        val startCol = LocalDate.of(2032, 12, 19)
        val wds = mapOf(1 to "seg", 2 to "ter", 3 to "qua", 4 to "qui", 5 to "sex", 6 to "sáb", 7 to "dom")
        for (i in 0 until 29) {
            val d = startCol.plusDays(i.toLong())
            val x = 160.0 + i * 14.0
            page1 += PdfDrawText(x, 80.0, wds.getValue(d.dayOfWeek.value))
            page1 += PdfDrawText(x, 90.0, if (d.dayOfMonth == 1 && d.monthValue == 1) "1-jan" else d.dayOfMonth.toString())
        }
        page1 += PdfDrawText(40.0, 115.0, "90004")
        page1 += PdfDrawText(75.0, 115.0, "DIANA FICTICIA")
        page1 += PdfDrawText(160.0 + 1 * 14.0, 115.0, "MT1") // 20 Dec 2032: 08:00-16:00 elapsed 480, break 60 -> 420 worked!
        page1 += PdfDrawText(160.0 + 2 * 14.0, 115.0, "M5")  // 21 Dec 2032: 08:00-15:00 -> 420 worked
        page1 += PdfDrawText(160.0 + 6 * 14.0, 115.0, "Fr")  // 25 Dec 2032: non-working holiday comp
        page1 += PdfDrawText(160.0 + 13 * 14.0, 115.0, "Fr") // 1 Jan 2033: year rollover non-working
        page1 += PdfDrawText(160.0 + 15 * 14.0, 115.0, "M42") // 3 Jan 2033: inherited from IPO base (450 worked)!
        page1 += PdfDrawText(160.0 + 16 * 14.0, 115.0, "M27") // 4 Jan 2033: unconfirmed -> UNKNOWN_OR_AMBIGUOUS_CODE!
        page1 += PdfDrawText(160.0 + 17 * 14.0, 115.0, "LFAC") // 5 Jan 2033: unconfirmed -> UNKNOWN_OR_AMBIGUOUS_CODE!

        val hdiaPreset = PresetRegistry.find(PresetRegistry.IPO_LISBOA_HOSPITAL_DIA)!!
        val pdf = buildSyntheticVectorPdf(listOf(page1))
        val res = pdfParser.parseBytes(pdf, hdiaPreset.toSourceConfig("ipo-hdia", "person-diana", "Diana Ficticia", employeeId = "90004"))
        check(res.shifts.size == 3) { "Expected 3 shifts, got ${res.shifts.size}" }
        check(res.shifts[0].localDate == LocalDate.of(2032, 12, 20) && res.shifts[0].elapsedMinutes == 480L && res.shifts[0].unpaidBreakMinutes == 60 && res.shifts[0].workedMinutes == 420L)
        check(res.shifts[1].localDate == LocalDate.of(2032, 12, 21) && res.shifts[1].workedMinutes == 420L)
        check(res.shifts[2].localDate == LocalDate.of(2033, 1, 3) && res.shifts[2].workedMinutes == 450L) // year rollover!
        val unknowns = res.warnings.filter { it.code == "UNKNOWN_OR_AMBIGUOUS_CODE" }.map { it.localDate }
        check(unknowns == listOf(LocalDate.of(2033, 1, 4), LocalDate.of(2033, 1, 5)))

        val pauseConfig = SourceConfig(
            "workplace", "synthetic-person", "Diana Ficticia",
            confirmedTimesByCode = mapOf("MT1" to ConfirmedTimes(LocalTime.of(8, 0), LocalTime.of(16, 0))),
            defaultUnpaidBreakMinutes = 30,
        )
        val path = Files.createTempFile(dir, "synthetic-break-", ".pdf")
        Files.write(path, pdf)
        check(pdfParser.parse(path, pauseConfig).shifts.single().workedMinutes == 450L)
        check(pdfParser.parse(path, pauseConfig.copy(unpaidBreakByCode = mapOf("MT1" to 0))).shifts.single().workedMinutes == 480L)
        check(runCatching { pdfParser.parse(path, pauseConfig.copy(defaultUnpaidBreakMinutes = -1)) }.exceptionOrNull() is IllegalArgumentException)
    }

    test("Colégio Pedro Arrupe preset, unconfirmed M* abstention, workplace alias, accent hint & scanned PDF fail-closed") {
        val colegioPreset = PresetRegistry.find(PresetRegistry.COLEGIO_PEDRO_ARRUPE)!!
        check(colegioPreset.displayName == "Colégio Pedro Arrupe")
        val cells = linkedMapOf<String, String>(
            "A2" to "Outubro 2032",
            "A3" to "Profissionais",
            "A4" to "Sofia C",
            "A5" to "Sofia A",
            "A6" to "Ines Modelo", // missing accent intentionally
            "C4" to "M",
            "D4" to "T*",
            "E4" to "M*", // unconfirmed -> must NOT guess hours!
            "F5" to "M",
        )
        (1..31).forEach { d -> cells["${colName(d + 1)}3"] = "$d" }
        val file = Files.createTempFile(dir, "synthetic-colegio-", ".xlsb")
        Files.write(file, buildSyntheticXlsbBytes(listOf(SyntheticXlsbSheet("Outubro 2032", cells = cells))))

        val res = parser.parse(file, colegioPreset.toSourceConfig("colegio", "person-sofia", "Sofia Costa", aliases = listOf("Sofia C")))
        check(res.shifts.size == 2)
        check(res.shifts[0].startLocalDateTime.toLocalTime() == LocalTime.of(9, 0) && res.shifts[0].workedMinutes == 480L)
        check(res.shifts[1].startLocalDateTime.toLocalTime() == LocalTime.of(14, 0) && res.shifts[1].workedMinutes == 180L)
        check(res.warnings.any { it.code == "UNKNOWN_OR_AMBIGUOUS_CODE" && it.localDate == LocalDate.of(2032, 10, 4) })

        // Accent-only mismatch never auto-accepts silently, emits explicit hint warning
        val accentHint = parser.parse(file, colegioPreset.toSourceConfig("colegio", "person-ines", "Inês Modelo"))
        check(accentHint.shifts.isEmpty())
        check(accentHint.warnings.any { it.code == "POSSIBLE_ACCENT_OR_ALIAS_MATCH" && it.personKey == "person-ines" })

        // Scanned image-only PDF fails closed with PDF_REQUIRES_VISUAL_IMPORT
        val scannedPdf = "%PDF-1.4\n1 0 obj\n<< /Type /XObject /Subtype /Image /Length 4 >>\nstream\n1234\nendstream\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1)
        val scanRes = pdfParser.parseBytes(scannedPdf, colegioPreset.toSourceConfig("pdf-scan", "p1", "Ana Exemplo"))
        check(scanRes.shifts.isEmpty() && scanRes.warnings.single().code == "PDF_REQUIRES_VISUAL_IMPORT")

        // Corrupt XLSB fails closed with UNREADABLE_XLSX
        val corruptXlsb = Files.createTempFile(dir, "corrupt-", ".xlsb")
        val badZip = ByteArrayOutputStream().also { baos ->
            ZipOutputStream(baos).use { z ->
                z.putNextEntry(ZipEntry("[Content_Types].xml")); z.write("<Types/>".toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("xl/workbook.bin")); z.write(byteArrayOf(0x9C.toByte(), 0x01, 0xFF.toByte())); z.closeEntry()
            }
        }.toByteArray()
        Files.write(corruptXlsb, badZip)
        val corruptRes = parser.parse(corruptXlsb, colegioPreset.toSourceConfig("bad", "p1", "Ana Exemplo"))
        check(corruptRes.shifts.isEmpty() && corruptRes.warnings.single().code == "UNREADABLE_XLSX")

        // SISQUAL PDF cross-page homonym detection, trailing day exclusion, and missing-day coverage check
        val ipoPreset = PresetRegistry.find(PresetRegistry.IPO_LISBOA_INTERNAMENTO)!!
        val wds = mapOf(1 to "seg", 2 to "ter", 3 to "qua", 4 to "qui", 5 to "sex", 6 to "sáb", 7 to "dom")
        fun makeHeader(days: Int, start: LocalDate): MutableList<PdfDrawText> = mutableListOf<PdfDrawText>().apply {
            add(PdfDrawText(40.0, 45.0, "Instituto Exemplo de Oncologia, EPE"))
            add(PdfDrawText(40.0, 58.0, "Cirurgia Geral (INT) - ENF - 4 Sem. - 22 de novembro de 2032 - 19 de dezembro de 2032"))
            for (i in 0 until days) {
                val d = start.plusDays(i.toLong())
                val x = 160.0 + i * 14.0
                add(PdfDrawText(x, 80.0, wds.getValue(d.dayOfWeek.value)))
                add(PdfDrawText(x, 90.0, if (d.dayOfMonth == 1 && d.monthValue == 12) "1-dez" else d.dayOfMonth.toString()))
            }
        }
        // Cross-page homonym: ID 90010 on Page 1 and ID 90011 on Page 2 share identical name
        val cp1 = makeHeader(29, LocalDate.of(2032, 11, 21)).apply {
            add(PdfDrawText(40.0, 115.0, "90010")); add(PdfDrawText(75.0, 115.0, "ELENA MODELO")); add(PdfDrawText(160.0 + 14.0, 115.0, "M1"))
        }
        val cp2 = makeHeader(29, LocalDate.of(2032, 11, 21)).apply {
            add(PdfDrawText(40.0, 115.0, "90011")); add(PdfDrawText(75.0, 115.0, "ELENA MODELO")); add(PdfDrawText(160.0 + 28.0, 115.0, "T1"))
        }
        val crossRes = pdfParser.parseBytes(buildSyntheticVectorPdf(listOf(cp1, cp2)), ipoPreset.toSourceConfig("ipo", "p-elena", "Elena Modelo"))
        check(crossRes.shifts.isEmpty() && crossRes.warnings.any { it.code == "AMBIGUOUS_PERSON_MATCH" })

        // Trailing day after periodEnd (20 Dec 2032) must be excluded; truncated 10-day grid must emit MISSING_DAYS
        val trailPage = makeHeader(30, LocalDate.of(2032, 11, 21)).apply {
            add(PdfDrawText(40.0, 115.0, "90012")); add(PdfDrawText(75.0, 115.0, "FILIPA MODELO"))
            add(PdfDrawText(160.0 + 1 * 14.0, 115.0, "M1"))
            add(PdfDrawText(160.0 + 29 * 14.0, 115.0, "M1")) // 20 Dec (day AFTER periodEnd 19 Dec!)
        }
        val trailRes = pdfParser.parseBytes(buildSyntheticVectorPdf(listOf(trailPage)), ipoPreset.toSourceConfig("ipo", "p-filipa", "Filipa Modelo", employeeId = "90012"))
        check(trailRes.shifts.size == 1 && trailRes.shifts.single().localDate == LocalDate.of(2032, 11, 22))

        val truncPage = makeHeader(10, LocalDate.of(2032, 11, 22)).apply {
            add(PdfDrawText(40.0, 115.0, "90012")); add(PdfDrawText(75.0, 115.0, "FILIPA MODELO"))
            add(PdfDrawText(160.0, 115.0, "M1"))
        }
        val truncRes = pdfParser.parseBytes(buildSyntheticVectorPdf(listOf(truncPage)), ipoPreset.toSourceConfig("ipo", "p-filipa", "Filipa Modelo", employeeId = "90012"))
        check(truncRes.warnings.any { it.code == "MISSING_DAYS" && it.personKey == "p-filipa" })
    }

    return passed
}
