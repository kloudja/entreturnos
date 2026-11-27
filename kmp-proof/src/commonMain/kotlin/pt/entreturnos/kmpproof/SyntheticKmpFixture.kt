package pt.entreturnos.kmpproof

internal data class SyntheticSheetSpec(
    val title: String,
    val cells: Map<String, String>,
    val hidden: Boolean = false,
    val merges: List<String> = emptyList(),
    val formulas: Set<String> = emptySet(),
    val dateCells: Set<String> = emptySet(),
    val shared: Set<String> = emptySet(),
)

/**
 * 100% synthetic Portuguese schedule fixture for KMP-01.
 * Covers: accents + NFD/NFC normalization, scoped alias vs homonym rejection,
 * combined split shifts, overnight shifts, month boundary (Mar 31 -> Apr 1),
 * Europe/Lisbon DST spring-forward (180 min) & fall-back (300 min),
 * ambiguous Lisbon DST endpoints (gap + fold -> AMBIGUOUS_LOCAL_TIME),
 * known codes (A, B, N) and unknown code (X -> UNKNOWN_OR_AMBIGUOUS_CODE),
 * plus colleague isolation (other person's unknown code Z never leaks).
 */
object SyntheticKmpFixture {
    const val FILE_NAME = "escala-sintetica-kmp01.xlsx"
    const val SOURCE_ID = "kmp-proof-site"
    const val PERSON_KEY = "prof-sintetico-01"
    const val CANONICAL_NAME = "Inês São João"
    const val ALIAS_NAME = "Inês S. João"

    val defaultConfig: KmpSourceConfig = KmpSourceConfig(
        sourceId = SOURCE_ID,
        personKey = PERSON_KEY,
        exactName = CANONICAL_NAME,
        aliases = listOf(ALIAS_NAME),
        allowCombinedCodes = true,
        unpaidBreakByCode = mapOf("A" to 0, "B" to 15, "N" to 0, "G" to 0),
    )

    internal fun buildSheetSpecs(): List<SyntheticSheetSpec> {
        val marchCells = linkedMapOf(
            "A2" to "Março 2032",
            "A3" to "Profissionais",
            "A4" to CANONICAL_NAME,
            "A5" to "Inês São João Silva",
            "A6" to "João Pedro Álvaro",
            "A8" to "A - 08h15 às 12h45",
            "A9" to "B - 13:30–18:00",
            "A10" to "N - 23h00 às 03h00",
            "A11" to "G - 01h30 às 04h00",
        )
        (1..31).forEach { day -> marchCells["${colName(day + 1)}3"] = "$day" }
        marchCells["P4"] = "A/B" // 15 Mar: combined known codes (270m + 270m/15m break)
        marchCells["Q4"] = "X" // 16 Mar: unknown code -> personal warning
        marchCells["AB4"] = "N" // 27 Mar 23:00 -> 28 Mar 03:00: Lisbon DST spring-forward (180 min)
        marchCells["AC4"] = "G" // 28 Mar 01:30 -> 04:00: Lisbon DST gap -> AMBIGUOUS_LOCAL_TIME
        marchCells["AF4"] = "N" // 31 Mar 23:00 -> 01 Apr 03:00: month-boundary overnight (240 min)
        marchCells["P5"] = "A" // Homonym row: must never match
        marchCells["Q6"] = "Z" // Colleague unknown code: must never trigger personal warning

        // Alias stored in NFD decomposed form ("Ine\u0302s S. Joa\u0303o") to prove NFC parity on Android & iOS.
        val octoberCells = linkedMapOf(
            "A2" to "Outubro 2032",
            "A3" to "Profissionais",
            "A4" to "Ine\u0302s S. Joa\u0303o",
            "A5" to "Inês São João Silva",
            "A8" to "A - 08h15 às 12h45",
            "A9" to "B - 13:30–18:00",
            "A10" to "N - 23h00 às 03h00",
            "A11" to "G - 01h30 às 04h00",
        )
        (1..31).forEach { day -> octoberCells["${colName(day + 1)}3"] = "$day" }
        octoberCells["B4"] = "A" // 01 Oct: clean morning shift via alias + NFD (270 min)
        octoberCells["AE4"] = "N" // 30 Oct 23:00 -> 31 Oct 03:00: Lisbon DST fall-back (300 min)
        octoberCells["AF4"] = "G" // 31 Oct 01:30 -> 04:00: Lisbon DST fold -> AMBIGUOUS_LOCAL_TIME
        octoberCells["B5"] = "B" // Homonym row: must never match

        return listOf(
            SyntheticSheetSpec(
                title = "Março 2032",
                cells = marchCells,
                shared = setOf("A4", "A8", "P4", "AB4"),
            ),
            SyntheticSheetSpec(
                title = "Outubro 2032",
                cells = octoberCells,
                shared = setOf("A4", "A10", "AE4"),
            ),
        )
    }

    internal fun buildXlsxParts(
        sheets: List<SyntheticSheetSpec> = buildSheetSpecs(),
        date1904: Boolean = false,
    ): List<Pair<String, ByteArray>> {
        val ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val sharedStrings = sheets.flatMap { s -> s.shared.map { s.cells.getValue(it) } }
        val parts = mutableListOf<Pair<String, ByteArray>>()
        fun add(name: String, xml: String) {
            parts += name to xml.encodeToByteArray()
        }

        add(
            "[Content_Types].xml",
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>${
                sheets.indices.joinToString("") {
                    "<Override PartName=\"/xl/worksheets/sheet${it + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                }
            }</Types>""",
        )
        add(
            "_rels/.rels",
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$rel/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
        )
        add(
            "xl/workbook.xml",
            """<workbook xmlns="$ns" xmlns:r="$rel"><workbookPr date1904="${if (date1904) 1 else 0}"/><sheets>${
                sheets.mapIndexed { i, s ->
                    "<sheet name=\"${escapeXml(s.title)}\" sheetId=\"${i + 1}\" r:id=\"r${i + 1}\" state=\"${if (s.hidden) "hidden" else "visible"}\"/>"
                }.joinToString("")
            }</sheets></workbook>""",
        )
        add(
            "xl/_rels/workbook.xml.rels",
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">${
                sheets.indices.joinToString("") {
                    "<Relationship Id=\"r${it + 1}\" Type=\"$rel/worksheet\" Target=\"worksheets/sheet${it + 1}.xml\"/>"
                }
            }</Relationships>""",
        )
        add(
            "xl/sharedStrings.xml",
            """<sst xmlns="$ns">${sharedStrings.joinToString("") { "<si><r><t>${escapeXml(it)}</t></r></si>" }}</sst>""",
        )
        add(
            "xl/styles.xml",
            """<styleSheet xmlns="$ns"><numFmts count="1"><numFmt numFmtId="164" formatCode="dd/mm/yyyy"/></numFmts><cellXfs count="2"><xf numFmtId="0"/><xf numFmtId="164"/></cellXfs></styleSheet>""",
        )

        var sharedCursor = 0
        sheets.forEachIndexed { i, s ->
            val sharedIndexForRef = s.shared.associateWith { sharedCursor++ }
            val rows = s.cells.entries
                .groupBy { row(it.key) }
                .entries.sortedBy { it.key }
                .joinToString("") { (r, entries) ->
                    "<row r=\"$r\">" + entries.sortedBy { column(it.key) }.joinToString("") { (ref, value) ->
                        val style = if (ref in s.dateCells) " s=\"1\"" else ""
                        val f = if (ref in s.formulas) "<f>1+1</f>" else ""
                        val sharedIdx = sharedIndexForRef[ref]
                        when {
                            sharedIdx != null -> "<c r=\"$ref\" t=\"s\">$f<v>$sharedIdx</v></c>"
                            value.toDoubleOrNull() != null -> "<c r=\"$ref\"$style>$f<v>$value</v></c>"
                            else -> "<c r=\"$ref\" t=\"inlineStr\">$f<is><t>${escapeXml(value)}</t></is></c>"
                        }
                    } + "</row>"
                }
            add(
                "xl/worksheets/sheet${i + 1}.xml",
                """<worksheet xmlns="$ns"><sheetData>$rows</sheetData><mergeCells>${
                    s.merges.joinToString("") { "<mergeCell ref=\"$it\"/>" }
                }</mergeCells></worksheet>""",
            )
        }
        return parts
    }

    fun buildWorkbookBytes(): ByteArray = buildWorkbookBytes(buildSheetSpecs(), date1904 = false)

    internal fun buildWorkbookBytes(
        sheets: List<SyntheticSheetSpec>,
        date1904: Boolean = false,
    ): ByteArray = writeStoredZip(buildXlsxParts(sheets, date1904))
}

internal fun colName(n: Int): String =
    if (n <= 26) ('A'.code + n - 1).toChar().toString()
    else colName((n - 1) / 26) + colName((n - 1) % 26 + 1)

private fun escapeXml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
