package escala

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun escaped(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
private fun col(n: Int): String = if (n <= 26) ('A'.code + n - 1).toChar().toString() else col((n - 1) / 26) + col((n - 1) % 26 + 1)
private data class FakeSheet(val title: String = "Maio 2032", val cells: Map<String, String>, val hidden: Boolean = false,
    val merges: List<String> = emptyList(), val formulas: Set<String> = emptySet(), val dateCells: Set<String> = emptySet(), val shared: Set<String> = emptySet())

/** Entire workbook is synthetic, generated locally. Never derives names/values from private inputs. */
private fun fixture(dir: Path, sheets: List<FakeSheet>, date1904: Boolean = false): Path {
    val file = Files.createTempFile(dir, "synthetic-", ".xlsx")
    ZipOutputStream(Files.newOutputStream(file)).use { zip ->
        fun part(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
        val ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val sharedStrings = sheets.flatMap { s -> s.shared.map { s.cells.getValue(it) } }
        part("[Content_Types].xml", """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>${sheets.indices.joinToString("") { "<Override PartName=\"/xl/worksheets/sheet${it+1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" }}</Types>""")
        part("_rels/.rels", """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$rel/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
        part("xl/workbook.xml", """<workbook xmlns="$ns" xmlns:r="$rel"><workbookPr date1904="${if(date1904) 1 else 0}"/><sheets>${sheets.mapIndexed { i,s -> "<sheet name=\"${escaped(s.title)}\" sheetId=\"${i+1}\" r:id=\"r${i+1}\" state=\"${if(s.hidden) "hidden" else "visible"}\"/>" }.joinToString("")}</sheets></workbook>""")
        part("xl/_rels/workbook.xml.rels", """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">${sheets.indices.joinToString("") { "<Relationship Id=\"r${it+1}\" Type=\"$rel/worksheet\" Target=\"worksheets/sheet${it+1}.xml\"/>" }}</Relationships>""")
        part("xl/sharedStrings.xml", """<sst xmlns="$ns">${sharedStrings.joinToString("") { "<si><r><t>${escaped(it)}</t></r></si>" }}</sst>""")
        part("xl/styles.xml", """<styleSheet xmlns="$ns"><numFmts count="1"><numFmt numFmtId="164" formatCode="dd/mm/yyyy"/></numFmts><cellXfs count="2"><xf numFmtId="0"/><xf numFmtId="164"/></cellXfs></styleSheet>""")
        sheets.forEachIndexed { i, s ->
            val rows = s.cells.entries.groupBy { row(it.key) }.toSortedMap().map { (r, entries) ->
                "<row r=\"$r\">" + entries.joinToString("") { (ref, value) ->
                    val style = if(ref in s.dateCells) " s=\"1\"" else ""
                    val f = if(ref in s.formulas) "<f>1+1</f>" else ""
                    when {
                        ref in s.shared -> "<c r=\"$ref\" t=\"s\">$f<v>${sharedStrings.indexOf(value)}</v></c>"
                        value.toBigDecimalOrNull() != null -> "<c r=\"$ref\"$style>$f<v>$value</v></c>"
                        else -> "<c r=\"$ref\" t=\"inlineStr\">$f<is><t>${escaped(value)}</t></is></c>"
                    }
                } + "</row>"
            }.joinToString("")
            part("xl/worksheets/sheet${i+1}.xml", """<worksheet xmlns="$ns"><sheetData>$rows</sheetData><mergeCells>${s.merges.joinToString("") { "<mergeCell ref=\"$it\"/>" }}</mergeCells></worksheet>""")
        }
    }
    return file
}
private fun base(title: String = "Maio 2032", shifts: Map<String,String> = mapOf("H4" to "A")): FakeSheet {
    val cells = linkedMapOf("A2" to title, "A3" to "Profissionais", "A4" to "Pessoa Exemplo", "A5" to "Pessoa Exemplo Silva",
        "A8" to "A - 08h15 às 12h45", "A9" to "B - 13:30–18:00")
    (1..31).forEach { cells["${col(it+1)}3"] = "$it" }
    cells.putAll(shifts)
    return FakeSheet(title, cells)
}
private fun checkWarning(r: ParseResult, code: String) = check(r.warnings.any { it.code == code }) { "Missing warning $code" }

fun main(args: Array<String>) {
    val dir = Path.of("parser/build/fixtures"); Files.createDirectories(dir)
    if (args.firstOrNull() == "--export-demo") {
        val assets = Path.of("app/src/main/assets"); Files.createDirectories(assets)
        val one = fixture(dir, listOf(base(shifts=mapOf("H4" to "A/B", "I4" to "A", "H5" to "B")), base("Abril 2032", mapOf("AF4" to "A"))))
        val two = fixture(dir, listOf(base(shifts=mapOf("J4" to "B", "K4" to "A"))))
        Files.copy(one, assets.resolve("demo-1.xlsx"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        Files.copy(two, assets.resolve("demo-2.xlsx"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        println("Exported two synthetic fixtures from existing generator")
        return
    }
    val parser = ScheduleParser()
    val explicit = SourceConfig("site-one", "person-opaque", "  PESSOA\u00a0Exemplo ", allowCombinedCodes = true, unpaidBreakByCode = mapOf("A" to 0, "B" to 0))
    var count = 0
    fun test(name: String, block: () -> Unit) { block(); count++; println("PASS $name") }
    fun parse(s: FakeSheet, c: SourceConfig = explicit) = parser.parse(fixture(dir, listOf(s)), c)
    test("legacy workplace presets supply defaults, preserve strict legends and accept explicit overrides") {
        val sheet = base(shifts = mapOf(
            "H4" to "M/T", "I4" to "A", "A8" to "M - 08h00 às 13h00", "A9" to "T - 14h00 às 18h00",
        ))
        for (presetId in listOf(PresetRegistry.PRECISE_ALHANDRA, PresetRegistry.PRECISE_FORTE_DA_CASA)) {
            val preset = requireNotNull(PresetRegistry.find(presetId))
            val config = preset.toSourceConfig("workplace", "synthetic-person", "Pessoa Exemplo")
            check(config.dictionary.isEmpty && config.requireInSheetLegend && config.allowCombinedCodes)
            val defaults = parse(sheet, config.copy(defaultUnpaidBreakMinutes = 60))
            check(defaults.shifts.map { it.workedMinutes } == listOf(240L, 180L))
            checkWarning(defaults, "UNKNOWN_OR_AMBIGUOUS_CODE")
            val overridden = preset.toSourceConfig(
                "workplace", "synthetic-person", "Pessoa Exemplo",
                unpaidBreakByCode = mapOf("M" to 15),
                confirmedTimesByCode = mapOf("M" to ConfirmedTimes(LocalTime.of(8, 30), LocalTime.of(13, 30))),
            )
            val shifts = parse(sheet, overridden).shifts
            check(shifts.map { it.workedMinutes } == listOf(285L, 180L))
            check(shifts.first().startLocalDateTime.toLocalTime() == LocalTime.of(8, 30))
        }
    }
    test("XLSX uses the workplace pause only when a code has no explicit pause") {
        val config = explicit.copy(unpaidBreakByCode = emptyMap(), defaultUnpaidBreakMinutes = 30)
        check(parse(base(), config).shifts.single().workedMinutes == 240L)
        check(parse(base(), config.copy(unpaidBreakByCode = mapOf("A" to 0))).shifts.single().workedMinutes == 270L)
        check(runCatching { parse(base(), config.copy(defaultUnpaidBreakMinutes = -1)) }.exceptionOrNull() is IllegalArgumentException)
    }
    test("person label discovery filters workbook metadata and deduplicates visible rows in file order") {
        val file = fixture(dir, listOf(
            FakeSheet(cells = linkedMapOf(
                "A1" to "Enfermeiros", "A2" to "UCSP Norte", "A3" to "Maio 2032",
                "A4" to "Pessoa Fórmula", "A5" to "54321", "A6" to "  Éxemplo\u00a0  Sintético  ",
                "A7" to "Observação sem horário", "A8" to "Horário alternativo", "A9" to "A partir das 12h",
                "A10" to "Legenda da folha", "A11" to "Turno", "B11" to "Pessoa Outra Coluna",
            ), formulas = setOf("A4")),
            FakeSheet("Oculta", mapOf("A1" to "Pessoa Oculta"), hidden = true),
            FakeSheet("Junho 2032", linkedMapOf(
                "A1" to "EXEMPLO SINTETICO", "A2" to "Pessoa Modelo", "A3" to "ÉXEMPLO  SINTÉTICO",
            )),
        ))
        check(listPersonLabels(file) == listOf("Éxemplo Sintético", "EXEMPLO SINTETICO", "Pessoa Modelo"))
        val unsupported = Files.createTempFile(dir, "synthetic-labels-", ".bin")
        Files.writeString(unsupported, "not a workbook")
        check(listPersonLabels(unsupported).isEmpty())
        Files.writeString(unsupported, "%PDF-1.4")
        check(listPersonLabels(unsupported).isEmpty())
        check(listPersonLabels(unsupported.resolveSibling("missing-labels.xlsx")).isEmpty())
    }
    test("exact name, spaces, case, blank cells and similar person") {
        val r = parse(base(shifts=mapOf("H4" to "A", "I5" to "B")))
        check(r.shifts.size == 1 && r.matchedRows == 1)
        check(r.shifts.single().workedMinutes == 270L)
        check(r.shifts.single().sourceEvidence.single() == Evidence(1, "H4", "H3", "A8"))
        check(normalizeName("Jose") != normalizeName("José"))
        check(normalizeName("Jose\u0301") == normalizeName("José"))
    }
    test("split intervals and actual minutes, explicit unpaid break") {
        val r = parse(base(shifts=mapOf("H4" to "A/B")))
        check(r.shifts.size == 2 && r.shifts.sumOf { it.workedMinutes!! } == 540L)
        check(parse(base(), explicit.copy(unpaidBreakByCode=mapOf("A" to 17))).shifts.single().workedMinutes == 253L)
    }
    test("unconfirmed combined codes and pauses never fabricate worked hours") {
        checkWarning(parse(base(shifts=mapOf("H4" to "A/B")), explicit.copy(allowCombinedCodes=false)), "COMBINED_CODE_UNCONFIRMED")
        val r = parse(base(), explicit.copy(unpaidBreakByCode=emptyMap()))
        check(r.shifts.single().workedMinutes == null && r.shifts.single().elapsedMinutes == 270L)
        checkWarning(r, "BREAK_UNCONFIRMED")
        val bad = parse(base(), explicit.copy(unpaidBreakByCode=mapOf("A" to 270)))
        check(bad.shifts.isEmpty()); checkWarning(bad,"INVALID_BREAK")
    }
    test("human-confirmed source times override legends with explicit provenance") {
        val s=base(shifts=mapOf("H4" to "A/B"))
        val corrected=explicit.copy(confirmedTimesByCode=mapOf(
            "A" to ConfirmedTimes(java.time.LocalTime.of(7,45),java.time.LocalTime.of(13,15)),
            "B" to ConfirmedTimes(java.time.LocalTime.of(13,15),java.time.LocalTime.of(18,45))))
        val r=parse(s,corrected)
        check(r.shifts.size == 2 && r.shifts.sumOf { it.workedMinutes!! } == 660L)
        check(r.shifts.all { it.unpaidBreakMinutes == 0 && it.sourceEvidence.single().timeBasis == TimeBasis.USER_CONFIRMED })
        check(r.shifts.first().sourceEvidence.single().legend == "A8")
        checkWarning(r,"CONFIRMED_TIME_OVERRIDE")
        check(r.warnings.none { it.code == "BREAK_UNCONFIRMED" || it.code == "OVERLAPPING_COMBINATION" })
        val original=parse(s,explicit.copy(sourceId="independent-source"))
        check(original.shifts.sumOf { it.workedMinutes!! } == 540L)
        check(original.shifts.all { it.sourceEvidence.single().timeBasis == TimeBasis.SOURCE_LEGEND })
        check(parse(base(shifts=mapOf("H4" to "X")),corrected.copy(confirmedTimesByCode=mapOf("X" to corrected.confirmedTimesByCode.getValue("A")))).shifts.isEmpty())
    }
    test("confirmed times equal to the sheet legend retain the original evidence") {
        val sheet = base()
        val matching = explicit.copy(confirmedTimesByCode = mapOf(
            "A" to ConfirmedTimes(LocalTime.of(8, 15), LocalTime.of(12, 45)),
        ))
        val result = parse(sheet, matching)
        check(result.shifts.single().sourceEvidence.single().timeBasis == TimeBasis.SOURCE_LEGEND)
        check(result.shifts.single().sourceEvidence == parse(sheet).shifts.single().sourceEvidence)
        check(result.warnings.none { it.code == "CONFIRMED_TIME_OVERRIDE" })
    }
    test("unknown codes, partial combinations, repeated codes and overlaps") {
        for (v in listOf("X", "A/X", "A/A")) {
            val r = parse(base(shifts=mapOf("H4" to v))); check(r.shifts.isEmpty()); checkWarning(r,"UNKNOWN_OR_AMBIGUOUS_CODE")
        }
        val s = base(shifts=mapOf("H4" to "A/B"))
        val r = parse(s.copy(cells=s.cells + ("A9" to "B - 12h00 às 15h00")))
        check(r.shifts.isEmpty()); checkWarning(r,"OVERLAPPING_COMBINATION")
    }
    test("calendar lengths 28, 29, 30, 31 and invalid day suppression") {
        for ((title,day,expected) in listOf(Triple("Fevereiro 2031",29,0),Triple("Fevereiro 2032",29,1),Triple("Abril 2032",31,0),Triple("Maio 2032",31,1))) {
            val r = parse(base(title,mapOf("${col(day+1)}4" to "A"))); check(r.shifts.size == expected)
            if(expected == 0) checkWarning(r,"INVALID_DAY")
        }
    }
    test("duplicate headers rejected on both columns, missing days and gaps") {
        val s = base(shifts=mapOf("AF4" to "A", "AG4" to "A"))
        val r = parse(s.copy(cells=s.cells + ("AG3" to "31")))
        check(r.shifts.isEmpty()); checkWarning(r,"DUPLICATE_DAY"); checkWarning(r,"MISSING_DAYS")
        val gap = parse(s.copy(cells=s.cells - "P3"))
        checkWarning(gap,"HEADER_COLUMN_GAP")
        for(value in listOf("32", "0", "31/02/2032", "1.5")) {
            val malformed = parse(base().copy(cells=base().cells+("H3" to value)))
            check(malformed.shifts.isEmpty()); checkWarning(malformed,"CODE_WITHOUT_VALID_DAY")
            if(value != "1.5") checkWarning(malformed,"INVALID_DAY")
        }
    }
    test("independent headers per repeated block, numeric person-label header") {
        val s = base(shifts=mapOf("C6" to "B"))
        val repeat = (1..31).associate { "${col(it+1)}5" to "$it" }
        val r = parse(s.copy(cells=s.cells + repeat + mapOf("A3" to "0", "A6" to "Pessoa Exemplo")))
        check(r.shifts.size == 1 && r.shifts.single().localDate.dayOfMonth == 2)
        check(r.shifts.single().sourceEvidence.single().header == "C5")
        checkWarning(r,"NUMERIC_PERSON_COLUMN_HEADER")
    }
    test("month conflict, missing month, Portuguese numeric month") {
        val s = base()
        val r = parse(s.copy(title="Junho 2032")); check(r.shifts.isEmpty()); checkWarning(r,"MONTH_MISSING_OR_CONFLICT")
        checkWarning(parse(s.copy(title="Sem mês",cells=s.cells - "A2")),"MONTH_MISSING_OR_CONFLICT")
        check(parse(base("05/2032")).shifts.single().localDate.monthValue == 5)
    }
    test("a complete weekday grid corroborates a renamed sheet with a copied year label") {
        val weekdays = (1..31).associate { day ->
            "${col(day + 1)}2" to "SSDSTQQ"[(day - 1) % 7].toString()
        }
        val sheet = base("Janeiro 2027", mapOf("I4" to "A/B")).let {
            it.copy(cells = it.cells + weekdays + ("A2" to "Janeiro 2026"))
        }
        val recovered = parse(sheet)
        check(recovered.shifts.map { it.localDate }.distinct() == listOf(LocalDate.of(2027, 1, 8)))
        check(recovered.shifts.map { it.workedMinutes } == listOf(270L, 270L))
        check(recovered.warnings.none { it.code == "MONTH_MISSING_OR_CONFLICT" })
        val empty = parse(sheet.copy(cells = sheet.cells - "I4"))
        check(empty.matchedRows == 1 && empty.shifts.isEmpty())
        check(empty.warnings.none { it.code == "MONTH_MISSING_OR_CONFLICT" })

        val uncertain = listOf(
            sheet.copy(cells = sheet.cells - "AF2"),
            sheet.copy(cells = sheet.cells + ("D2" to "S")),
            sheet.copy(cells = sheet.cells + ("D3" to "4")),
            sheet.copy(formulas = setOf("B2")),
            sheet.copy(merges = listOf("B2:C2")),
            sheet.copy(title = "Janeiro 2028"),
            sheet.copy(cells = sheet.cells + ("A2" to "Fevereiro 2027")),
            sheet.copy(cells = sheet.cells + ("A2" to "Janeiro 2021")), // Both candidates match the grid.
        )
        for ((index, candidate) in uncertain.withIndex()) {
            val result = parse(candidate)
            check(result.shifts.isEmpty()) { "Unexpected shift in uncorroborated case $index" }
            checkWarning(result, "MONTH_MISSING_OR_CONFLICT")
        }
        val otherPerson = explicit.copy(exactName = "Pessoa Outro Bloco")
        for (startDay in listOf(1, 4)) {
            val otherHeader = (startDay..31).associate { "${col(it + 1)}11" to "$it" }
            val twoBlocks = sheet.copy(cells = sheet.cells + otherHeader + mapOf("A12" to otherPerson.exactName, "I12" to "B"))
            check(parse(twoBlocks).shifts == recovered.shifts)
            val uncertainBlock = parse(twoBlocks, otherPerson)
            check(uncertainBlock.shifts.isEmpty())
            checkWarning(uncertainBlock, "MONTH_MISSING_OR_CONFLICT")
            if (startDay == 1) {
                val otherWeekdays = weekdays.mapKeys { (ref, _) -> ref.dropLast(1) + "10" }
                val verifiedBlock = parse(twoBlocks.copy(cells = twoBlocks.cells + otherWeekdays), otherPerson)
                check(verifiedBlock.shifts.single().localDate == LocalDate.of(2027, 1, 8))
            }
        }
        val offsetHeader = mapOf("AF11" to "1", "AG11" to "2", "AH11" to "3", "A12" to otherPerson.exactName, "AF12" to "B")
        val offsetBlock = parse(sheet.copy(cells = sheet.cells + offsetHeader), otherPerson)
        check(offsetBlock.shifts.isEmpty())
        checkWarning(offsetBlock, "MONTH_MISSING_OR_CONFLICT")
    }
    test("a copied year label can also be resolved across a leap-year boundary") {
        val weekdays = (1..29).associate { day ->
            "${col(day + 1)}2" to "TQQSSDS"[(day - 1) % 7].toString()
        }
        val sheet = base("Fevereiro 2028", mapOf("AD4" to "A"))
        val result = parse(sheet.copy(cells = sheet.cells + weekdays + ("A2" to "Fevereiro 2027") - setOf("AE3", "AF3")))
        check(result.shifts.single().localDate == LocalDate.of(2028, 2, 29))
    }
    test("serial dates, 1900 leap bug, 1904 epoch, PT date formats and styles") {
        check(excelDate("60",false) == null && excelDate("61",false) == LocalDate.of(1900,3,1))
        check(excelDate("0",true) == LocalDate.of(1904,1,1) && excelDate("1.5",false) == null)
        for (epoch in listOf(false,true)) {
            val s = base(shifts=mapOf("B4" to "A"))
            val origin = if(epoch) LocalDate.of(1904,1,1) else LocalDate.of(1899,12,30)
            val dates = (1..31).associate { "${col(it+1)}3" to "${java.time.temporal.ChronoUnit.DAYS.between(origin,LocalDate.of(2032,5,it))}" }
            val r = parser.parse(fixture(dir,listOf(s.copy(cells=s.cells + dates,dateCells=dates.keys)),epoch),explicit)
            check(r.shifts.single().localDate == LocalDate.of(2032,5,1))
        }
        val s=base(); val dates=(1..31).associate { "${col(it+1)}3" to "$it/05/2032" }
        check(parse(s.copy(cells=s.cells+dates)).shifts.single().localDate == LocalDate.of(2032,5,7))
    }
    test("hidden sheets excluded unless explicitly selected, source name mismatch") {
        val s = base().copy(hidden=true)
        val r = parse(s); check(r.shifts.isEmpty()); checkWarning(r,"HIDDEN_SHEET_SKIPPED")
        check(parse(s,explicit.copy(includeHidden=true)).shifts.size == 1)
        val missing=parse(base(),explicit.copy(exactName="Outra Pessoa")); check(missing.shifts.isEmpty()); checkWarning(missing,"PERSON_NOT_FOUND_IN_SOURCE")
    }
    test("independent source names and differing row/legend positions") {
        val first=parse(base())
        val s=base(shifts=emptyMap())
        val different=s.copy(cells=s.cells - setOf("A4","A8","A9") + mapOf("A11" to "Nome Fictício", "H11" to "B", "A28" to "B - 13h30 às 18h00"))
        check(parse(different).shifts.isEmpty())
        val second=parse(different,explicit.copy(sourceId="site-two",exactName="Nome Fictício"))
        check(second.shifts.single().personKey == first.shifts.single().personKey)
        check(second.shifts.single().sourceEvidence.single().legend == "A28")
        check(aggregate(first.shifts+second.shifts).shifts.size == 2)
    }
    test("merges, formulas, shared and inline strings, totals never used") {
        val s=base()
        check(parse(s.copy(shared=setOf("A4","A8","H4"))).shifts.single().workedMinutes == 270L)
        check(parse(s.copy(merges=listOf("A8:F8"))).shifts.single().workedMinutes == 270L)
        check(parse(s.copy(merges=listOf("H4:I4"))).shifts.isEmpty())
        check(parse(s.copy(merges=listOf("H3:I3"))).shifts.isEmpty())
        check(parse(s.copy(merges=listOf("A4:A5"))).shifts.isEmpty())
        check(parse(s.copy(formulas=setOf("H4"))).shifts.isEmpty())
        check(parse(s.copy(cells=s.cells+mapOf("AO4" to "999"),formulas=setOf("AO4"))).shifts.single().workedMinutes == 270L)
    }
    test("ambiguous legends and unstructured time exception quarantine") {
        val s=base()
        val r=parse(s.copy(cells=s.cells+("A10" to "A - 10h00 às 11h00")))
        check(r.shifts.isEmpty()); checkWarning(r,"AMBIGUOUS_LEGEND")
        val note=parse(s.copy(cells=s.cells+("AN10" to "Exceção no dia 7: 17h às 20h")))
        check(note.shifts.isEmpty()); checkWarning(note,"UNSTRUCTURED_TIME_NOTE")
    }
    test("overnight and elapsed duration across Lisbon DST, invalid local endpoints") {
        fun night(title: String, day: Int, times: String): ParseResult {
            val s=base(title,mapOf("${col(day+1)}4" to "A"))
            return parse(s.copy(cells=s.cells+("A8" to "A - $times")))
        }
        val spring=night("Março 2032",27,"23h00 às 03h00")
        check(spring.shifts.single().elapsedMinutes == 180L)
        check(spring.shifts.single().endLocalDateTime.toLocalDate() == LocalDate.of(2032,3,28))
        check(night("Outubro 2032",30,"23h00 às 03h00").shifts.single().elapsedMinutes == 300L)
        for ((m,d) in listOf("Março 2032" to 28,"Outubro 2032" to 31)) {
            val r=night(m,d,"01h30 às 04h00"); check(r.shifts.isEmpty()); checkWarning(r,"AMBIGUOUS_LOCAL_TIME")
        }
    }
    test("partial overnight minutes and pause belong to start month") {
        val s = base("Maio 2032", mapOf("AF4" to "A"))
        val night = s.copy(cells = s.cells + ("A8" to "A - 23h40 às 00h11"))
        val paid = parse(night, explicit.copy(unpaidBreakByCode = mapOf("A" to 7))).shifts.single()
        check(paid.localDate == LocalDate.of(2032, 5, 31))
        check(paid.endLocalDateTime.toLocalDate() == LocalDate.of(2032, 6, 1))
        check(paid.elapsedMinutes == 31L && paid.workedMinutes == 24L && paid.unpaidBreakMinutes == 7)
        check(YearMonth.from(paid.localDate) == YearMonth.of(2032, 5))
        val unknown = parse(night, explicit.copy(unpaidBreakByCode = emptyMap()))
        check(unknown.shifts.single().elapsedMinutes == 31L && unknown.shifts.single().workedMinutes == null)
        checkWarning(unknown, "BREAK_UNCONFIRMED")
    }
    test("stable identity on reorder and changes; duplicate provenance and source conflicts") {
        val s=base(); val one=parse(s).shifts.single()
        check(parse(s.copy(cells=s.cells.entries.reversed().associate { it.toPair() })).shifts.single().stableId == one.stableId)
        val dup=parser.parse(fixture(dir,listOf(s,s)),explicit)
        check(dup.shifts.size == 1 && dup.shifts.single().sourceEvidence.size == 2); checkWarning(dup,"EXACT_DUPLICATE")
        val two=parse(s,explicit.copy(sourceId="site-two")).shifts.single()
        check(one.stableId != two.stableId && one.stableId.length == 64)
        val a=aggregate(listOf(one,two)); check(a.shifts.size == 2 && a.warnings.any { it.code == "CROSS_SOURCE_OVERLAP" })
        val changed=parse(s.copy(cells=s.cells+("A8" to "A - 08h30 às 12h45"))).shifts.single()
        check(changed.stableId != one.stableId)
        check(YearMonth.from(one.localDate) == YearMonth.of(2032,5))
    }
    test("unreadable or absent file has structured failure and no sensitive exception") {
        val bad=Files.createTempFile(dir,"bad-",".xlsx"); Files.writeString(bad,"not zip")
        checkWarning(parser.parse(bad,explicit),"UNREADABLE_XLSX")
        checkWarning(parser.parse(dir.resolve("missing.xlsx"),explicit),"UNREADABLE_XLSX")
    }
    test("DOCTYPE rejected without entity expansion") {
        val bad=Files.createTempFile(dir,"entity-",".xlsx")
        ZipOutputStream(Files.newOutputStream(bad)).use { z ->
            z.putNextEntry(ZipEntry("xl/workbook.xml"))
            z.write("""<!DOCTYPE workbook [<!ENTITY secret SYSTEM "file:///nonexistent">]><workbook>&secret;</workbook>""".toByteArray()); z.closeEntry()
        }
        checkWarning(parser.parse(bad,explicit),"UNREADABLE_XLSX")
    }
    test("XML part size bound enforced before parsing") {
        val bad=Files.createTempFile(dir,"oversized-",".xlsx")
        ZipOutputStream(Files.newOutputStream(bad)).use { z ->
            z.putNextEntry(ZipEntry("xl/workbook.xml"))
            z.write(ByteArray(8*1024*1024+1) { 32 }); z.closeEntry()
        }
        checkWarning(parser.parse(bad,explicit),"UNREADABLE_XLSX")
    }
    test("non UTF-8 and disguised XML encodings fail closed") {
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><workbook/>"
        for (bytes in listOf(xml.toByteArray(Charsets.UTF_16), xml.toByteArray(Charsets.UTF_8), byteArrayOf(0xC0.toByte(), 0xAF.toByte()))) {
            val bad = Files.createTempFile(dir, "encoding-", ".xlsx")
            ZipOutputStream(Files.newOutputStream(bad)).use { z ->
                z.putNextEntry(ZipEntry("xl/workbook.xml")); z.write(bytes); z.closeEntry()
            }
            checkWarning(parser.parse(bad, explicit), "UNREADABLE_XLSX")
        }
    }
    test("personal warning scope excludes structural errors and other people's cells") {
        val own = parse(base(shifts = mapOf("H4" to "X", "I5" to "X")))
        val warning = own.warnings.single { it.code == "UNKNOWN_OR_AMBIGUOUS_CODE" }
        check(warning.personKey == explicit.personKey && warning.month == YearMonth.of(2032, 5) && warning.localDate == LocalDate.of(2032, 5, 7))
        val other = parse(base("Abril 2032", shifts = mapOf("H4" to "A", "AF5" to "A")))
        check(other.warnings.any { it.code == "INVALID_DAY" && it.personKey == null })
        check(other.warnings.none { it.personKey != null })
        val rejected = parse(base("Abril 2032", shifts = mapOf("AF4" to "A")))
        check(rejected.warnings.any { it.code == "CODE_WITHOUT_VALID_DAY" && it.personKey == explicit.personKey && it.month == YearMonth.of(2032, 4) })
    }
    count += runMultiInstitutionTests(dir)
    println("RESULT $count JVM tests passed")
    if (args.isNotEmpty()) privateSmoke(Path.of(args[0]))
}

/** Private smoke output is aggregates only. Inputs and detailed evidence stay in private/. */
private fun privateSmoke(dir: Path) {
    val reports=mutableListOf<String>()
    for (n in 1..2) {
        val nameFile=dir.resolve("parser-person-$n.txt")
        val name=Files.readString(nameFile).trim().removePrefix("\uFEFF")
        val policy=java.util.Properties()
        val policyFile=dir.resolve("parser-policy-$n.properties")
        if(Files.exists(policyFile)) Files.newBufferedReader(policyFile).use { policy.load(it) }
        val breaks=policy.stringPropertyNames().filter { it.startsWith("break.") }.associate { it.removePrefix("break.") to policy.getProperty(it).toInt() }
        val times=policy.stringPropertyNames().filter { it.startsWith("start.") }.associate {
            val code=it.removePrefix("start.")
            code to ConfirmedTimes(java.time.LocalTime.parse(policy.getProperty(it)),java.time.LocalTime.parse(policy.getProperty("end.$code")))
        }
        for(hidden in listOf(false,true)) {
            val r=ScheduleParser().parse(dir.resolve("source-$n.xlsx"),SourceConfig("source-$n","configured-person",name,includeHidden=hidden,
                allowCombinedCodes=policy.getProperty("allowCombinedCodes","false").toBooleanStrict(), unpaidBreakByCode=breaks,confirmedTimesByCode=times))
            check(r.inspectedSheets > 0 && r.warnings.none { it.code == "UNREADABLE_XLSX" })
            if(breaks.isNotEmpty()) check(r.shifts.all { it.workedMinutes != null })
            if(policy.getProperty("allowCombinedCodes") == "true") check(r.warnings.none { it.code == "COMBINED_CODE_UNCONFIRMED" })
            val summary="source=$n includeHidden=$hidden sheets=${r.inspectedSheets} matchedRows=${r.matchedRows} intervals=${r.shifts.size} warnings="+r.warnings.groupingBy { it.code }.eachCount().toSortedMap()
            println(summary); reports+=summary
        }
    }
    Files.write(dir.resolve("phase01-parser-summary.local.txt"),reports)
}
