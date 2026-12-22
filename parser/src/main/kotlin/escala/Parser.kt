package escala

import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.text.Normalizer
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

fun normalizeName(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)
    .replace(Regex("[\\s\\p{Z}]+"), " ").trim().lowercase(Locale.ROOT)

internal fun foldAccents(value: String): String = Normalizer.normalize(normalizeName(value), Normalizer.Form.NFD)
    .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")

data class SourceConfig(
    val sourceId: String,
    val personKey: String,
    val exactName: String,
    val includeHidden: Boolean = false,
    val allowCombinedCodes: Boolean = false,
    /** Explicit source policy only. Missing value means unknown, never an assumed zero. */
    val unpaidBreakByCode: Map<String, Int> = emptyMap(),
    /** Explicit human correction. Original legend coordinates are retained in evidence. */
    val confirmedTimesByCode: Map<String, ConfirmedTimes> = emptyMap(),
    /** Optional workplace-scoped aliases (exact NFC-normalized match). */
    val aliases: List<String> = emptyList(),
    /** Optional employee/mecanográfico ID for unambiguous matching (e.g. SISQUAL PDFs). */
    val employeeId: String? = null,
    /** Optional multi-character institution/unit dictionary. Empty preserves strict legacy in-sheet legend rules. */
    val dictionary: CodeDictionary = CodeDictionary(),
    /** When true (legacy default), every working code must exist in an in-sheet legend. */
    val requireInSheetLegend: Boolean = true,
    /** When true, clock notes on another colleague's row do not quarantine this person's sheet. */
    val scopeTimeNotesToPersonRow: Boolean = false,
    /** When true, captures sub-unit header labels (e.g. UCSP blocks) in shift evidence and identity. */
    val trackSubUnitBlocks: Boolean = false,
    /** When true, permits date headers spanning multiple months/years. */
    val allowMultiMonthHeader: Boolean = false,
    val defaultUnpaidBreakMinutes: Int? = null,
)
data class ConfirmedTimes(val start: LocalTime, val end: LocalTime)
enum class TimeBasis { SOURCE_LEGEND, USER_CONFIRMED, PRESET_DICTIONARY }
data class Evidence(
    val sheet: Int,
    val cell: String,
    val header: String,
    val legend: String,
    val timeBasis: TimeBasis = TimeBasis.SOURCE_LEGEND,
    val subUnit: String? = null,
    val modifiers: List<String> = emptyList(),
)
data class ParseWarning(val sourceId: String, val sheet: Int?, val cell: String?, val code: String,
    val personKey: String? = null, val month: YearMonth? = null, val localDate: LocalDate? = null)
data class Shift(
    val sourceId: String, val personKey: String, val localDate: LocalDate,
    val startLocalDateTime: LocalDateTime, val endLocalDateTime: LocalDateTime,
    val elapsedMinutes: Long, val unpaidBreakMinutes: Int?, val workedMinutes: Long?,
    val confidence: String, val sourceEvidence: List<Evidence>, val stableId: String
)
data class ParseResult(val shifts: List<Shift>, val warnings: List<ParseWarning>, val matchedRows: Int, val inspectedSheets: Int)
data class Aggregation(val shifts: List<Shift>, val warnings: List<ParseWarning>)

internal val ptMonths = listOf("janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro")
internal val ptMonthAbbrevs = mapOf(
    "jan" to 1, "fev" to 2, "mar" to 3, "abr" to 4, "mai" to 5, "jun" to 6,
    "jul" to 7, "ago" to 8, "set" to 9, "out" to 10, "nov" to 11, "dez" to 12,
)
private fun month(value: String): YearMonth? {
    val text = normalizeName(value)
    val pt = Regex("^(${ptMonths.joinToString("|")})\\s+(\\d{4})$").matchEntire(text)
    return runCatching {
        if (pt != null) YearMonth.of(pt.groupValues[2].toInt(), ptMonths.indexOf(pt.groupValues[1]) + 1)
        else {
            val m = Regex("^(\\d{1,2})[/.-](\\d{4})$").matchEntire(text) ?: return null
            YearMonth.of(m.groupValues[2].toInt(), m.groupValues[1].toInt())
        }
    }.getOrNull()
}
private fun textDate(text: String): LocalDate? = listOf("d/M/uuuu", "d-M-uuuu", "d.M.uuuu", "uuuu-MM-dd").firstNotNullOfOrNull {
    runCatching { LocalDate.parse(text.trim(), DateTimeFormatter.ofPattern(it).withResolverStyle(java.time.format.ResolverStyle.STRICT)) }.getOrNull()
}

private val ptWeekdayInitials = listOf("s", "t", "q", "q", "s", "s", "d") // Monday first.

/** A copied year label is safe to disregard only where every aligned weekday supports the tab year. */
private fun Sheet.hasMatchingWeekdayGrid(month: YearMonth, weekdayRow: Int, cellsByRow: Map<Int, List<Cell>>): Boolean {
    val weekdays = cellsByRow[weekdayRow]?.associateBy { column(it.ref) } ?: return false
    val days = cellsByRow[weekdayRow + 1]?.associateBy { column(it.ref) } ?: return false
    return (1..month.lengthOfMonth()).all { day ->
        val weekday = weekdays[day + 1] ?: return@all false
        val dayCell = days[day + 1] ?: return@all false
        val expected = ptWeekdayInitials[month.atDay(day).dayOfWeek.value - 1]
        !weekday.formula && !dayCell.formula && !dayCell.dateStyle &&
            normalizeName(weekday.text) == expected && dayCell.text.toIntOrNull() == day &&
            !merged(weekday.ref) && !merged(dayCell.ref)
    }
}

private data class Legend(val start: LocalTime, val end: LocalTime, val ref: String)
private val clock = "(\\d{1,2})[:hH](\\d{2})?"
private val singleLetterLegendPattern = Regex("^\\s*([A-Z])\\s*[-:–]\\s*$clock\\s*(?:às|as|[-–])\\s*$clock\\s*$", RegexOption.IGNORE_CASE)
private val multiCodeLegendPattern = Regex("^\\s*([A-Za-z][A-Za-z0-9*]{0,15})\\s*[-:–]\\s*$clock\\s*(?:às|as|[-–])\\s*$clock\\s*$", RegexOption.IGNORE_CASE)
private fun legend(cell: Cell, allowMultiChar: Boolean): Pair<String, Legend>? {
    val cleaned = cell.text.replace('\u00a0', ' ')
    val pattern = if (allowMultiChar) multiCodeLegendPattern else singleLetterLegendPattern
    val m = pattern.matchEntire(cleaned) ?: return null
    return runCatching {
        CodeDictionary.normalizeCodeExact(m.groupValues[1]).uppercase(Locale.ROOT) to Legend(
            LocalTime.of(m.groupValues[2].toInt(), m.groupValues[3].ifEmpty { "0" }.toInt()),
            LocalTime.of(m.groupValues[4].toInt(), m.groupValues[5].ifEmpty { "0" }.toInt()), cell.ref)
    }.getOrNull()
}
internal fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
internal val lisbonZone: ZoneId = ZoneId.of("Europe/Lisbon")
private val validConfigCodeRegex = Regex("[^\\s/\\u0000]{1,24}")
private val clockNoteRegex = Regex("\\d{1,2}[:hH]")

private fun isCategoryHeaderLabel(text: String): Boolean {
    val low = normalizeName(text)
    return low.startsWith("enferm") || low.startsWith("auxiliar") || low.startsWith("médic") ||
        low.startsWith("medic") || low.startsWith("assist") || low.startsWith("técnic") ||
        low.startsWith("tecnic") || low == "profissionais" || low == "total" || low == "totais"
}

private fun isSubUnitHeaderLabel(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || isCategoryHeaderLabel(trimmed)) return false
    val low = normalizeName(trimmed)
    return low.startsWith("ucsp") || low.startsWith("usf") || low.startsWith("ucc") ||
        low.startsWith("usp") || low.startsWith("cac") || low.startsWith("equipa") ||
        low.startsWith("serviço") || low.startsWith("servico") || low.startsWith("unidade") ||
        low.startsWith("pólo") || low.startsWith("polo") || low.startsWith("ala ")
}

private val labelWhitespace = Regex("[\\s\\p{Z}]+")
private val labelNotePrefixes = listOf("observac", "legenda", "horario", "escala ")

fun listPersonLabels(path: Path): List<String> = try {
    val header = ByteArray(5)
    DataInputStream(Files.newInputStream(path)).use { it.readFully(header) }
    val isPdf = header.decodeToString() == "%PDF-"
    if (isPdf) emptyList() else Xlsx.read(path).sheets.asSequence()
        .filterNot { it.hidden }
        .flatMap { it.cells.asSequence() }
        .filter { column(it.ref) == 1 && !it.formula && !it.numeric }
        .map { it.text.replace('\u00a0', ' ').replace(labelWhitespace, " ").trim() }
        .filter { it.length <= 200 && ' ' in it && it.any(Char::isLetter) }
        .filter { text ->
            val folded = foldAccents(text)
            !isCategoryHeaderLabel(text) && !isSubUnitHeaderLabel(text) &&
                month(text) == null && textDate(text) == null &&
                labelNotePrefixes.none(folded::startsWith) && !clockNoteRegex.containsMatchIn(text)
        }
        .distinctBy(::normalizeName)
        .take(500)
        .toList()
} catch (_: Exception) {
    emptyList()
}

class ScheduleParser {
    fun parse(path: Path, config: SourceConfig): ParseResult {
        require(config.sourceId.isNotBlank() && config.personKey.isNotBlank() && normalizeName(config.exactName).isNotEmpty())
        require('\u0000' !in config.sourceId && '\u0000' !in config.personKey)
        require(config.defaultUnpaidBreakMinutes == null || config.defaultUnpaidBreakMinutes >= 0)
        val allowMultiChar = !config.dictionary.isEmpty || !config.requireInSheetLegend
        require(config.unpaidBreakByCode.all {
            (if (allowMultiChar) validConfigCodeRegex.matches(it.key) else Regex("[A-Z]").matches(it.key)) && it.value >= 0
        })
        require(config.confirmedTimesByCode.all {
            (if (allowMultiChar) validConfigCodeRegex.matches(it.key) else Regex("[A-Z]").matches(it.key)) && it.value.start != it.value.end
        })
        val acceptedNames = buildSet {
            add(normalizeName(config.exactName))
            config.aliases.map(::normalizeName).filter { it.isNotEmpty() }.forEach(::add)
        }
        val acceptedFolded = acceptedNames.map(::foldAccents).toSet()

        val warnings = mutableListOf<ParseWarning>()
        val book = try { Xlsx.read(path) } catch (_: Exception) {
            return ParseResult(emptyList(), listOf(ParseWarning(config.sourceId, null, null, "UNREADABLE_XLSX", config.personKey)), 0, 0)
        }
        val shifts = mutableListOf<Shift>()
        var matches = 0
        var inspected = 0
        for (sheet in book.sheets) {
            var sheetMonth: YearMonth? = null
            fun w(cell: String?, code: String, personal: Boolean = false, date: LocalDate? = null) {
                warnings += ParseWarning(config.sourceId, sheet.ordinal, cell, code,
                    if (personal) config.personKey else null, sheetMonth, date)
            }
            if (sheet.hidden && !config.includeHidden) { w(null, "HIDDEN_SHEET_SKIPPED"); continue }
            inspected++
            if (sheet.hidden) w(null, "HIDDEN_SHEET_INCLUDED")
            val people = sheet.cells.filter { column(it.ref) == 1 && !it.formula && normalizeName(it.text) in acceptedNames }
            matches += people.size
            val cellsByRow by lazy { sheet.cells.groupBy { row(it.ref) } }
            val tabMonth = month(sheet.name)
            val monthLabels = sheet.cells.filter { column(it.ref) == 1 && row(it.ref) <= 2 && !it.formula }
                .mapNotNull { cell -> month(cell.text)?.let { cell to it } }
            val candidates = (listOfNotNull(tabMonth) + monthLabels.map { it.second }).distinct()
            var ym = candidates.singleOrNull()
            var corroboratedHeaderRow: Int? = null
            if (!config.allowMultiMonthHeader && ym == null) {
                val printedLabel = monthLabels.singleOrNull()
                if (tabMonth == null || printedLabel == null ||
                    tabMonth.month != printedLabel.second.month ||
                    tabMonth.atDay(1).dayOfWeek == printedLabel.second.atDay(1).dayOfWeek ||
                    !sheet.hasMatchingWeekdayGrid(tabMonth, row(printedLabel.first.ref), cellsByRow)) {
                    w(null, "MONTH_MISSING_OR_CONFLICT", people.isNotEmpty()); continue
                }
                ym = tabMonth
                corroboratedHeaderRow = row(printedLabel.first.ref) + 1
            }
            sheetMonth = ym
            if (people.isEmpty()) {
                w(null, "PERSON_NOT_FOUND_IN_SHEET", true)
                if (config.aliases.isNotEmpty() || !config.dictionary.isEmpty || config.scopeTimeNotesToPersonRow) {
                    val accentCandidate = sheet.cells.any {
                        column(it.ref) == 1 && !it.formula && it.text.isNotBlank() &&
                            !isCategoryHeaderLabel(it.text) && !isSubUnitHeaderLabel(it.text) &&
                            foldAccents(it.text) in acceptedFolded
                    }
                    if (accentCandidate) w(null, "POSSIBLE_ACCENT_OR_ALIAS_MATCH", true)
                }
            }
            val legendCells = sheet.cells.mapNotNull { c -> legend(c, allowMultiChar)?.let { Triple(c, it.first, it.second) } }
            val legends = legendCells.groupBy { it.second }
            val blocked = mutableSetOf<String>()
            legends.forEach { (code, entries) ->
                if (entries.map { it.third.start to it.third.end }.distinct().size != 1 || entries.any { it.first.formula }) {
                    blocked += code; w(entries.first().first.ref, "AMBIGUOUS_LEGEND")
                }
            }
            val matchedPersonRows = people.map { row(it.ref) }.toSet()
            val quarantinedPersonRows = mutableSetOf<Int>()
            val quarantinedCommentCells = mutableSetOf<String>()
            // Collect non-legend clock notes. Legacy mode quarantines the whole sheet; scoped mode suspends only affected rows/cells.
            val unparsedTimes = sheet.cells.filter { c ->
                !c.formula && clockNoteRegex.containsMatchIn(c.text) && legendCells.none { it.first.ref == c.ref }
            }
            if (!config.scopeTimeNotesToPersonRow) {
                if (unparsedTimes.isNotEmpty()) {
                    unparsedTimes.forEach { w(it.ref, "UNSTRUCTURED_TIME_NOTE", people.isNotEmpty()) }
                    continue
                }
            } else {
                val colARows = sheet.cells.filter { column(it.ref) == 1 && !it.formula && it.text.isNotBlank() }
                    .associate { row(it.ref) to it.text.trim() }
                var sheetLevelUnparsed = false
                for (noteCell in unparsedTimes) {
                    val r = row(noteCell.ref)
                    if (r in matchedPersonRows) {
                        w(noteCell.ref, "UNSTRUCTURED_TIME_NOTE", true)
                        // A free-text clock note on the person's own row may override any day in that row: suspend the row.
                        quarantinedPersonRows += r
                    } else {
                        val rowLabel = colARows[r]
                        val belongsToOtherPerson = rowLabel != null && !isCategoryHeaderLabel(rowLabel) && !isSubUnitHeaderLabel(rowLabel)
                        if (belongsToOtherPerson) {
                            w(noteCell.ref, "UNSTRUCTURED_TIME_NOTE", false)
                        } else {
                            w(noteCell.ref, "UNSTRUCTURED_TIME_NOTE", people.isNotEmpty())
                            sheetLevelUnparsed = true
                        }
                    }
                }
                // Check threaded comments on matched person rows for clock-time adjustments and suspend those cells.
                for ((ref, texts) in sheet.comments) {
                    if (texts.any { clockNoteRegex.containsMatchIn(it) }) {
                        val isOwn = row(ref) in matchedPersonRows
                        w(ref, "UNSTRUCTURED_TIME_NOTE", isOwn)
                        if (isOwn) quarantinedCommentCells += ref
                    }
                }
                if (sheetLevelUnparsed) continue
            }

            fun headerDate(c: Cell): LocalDate? {
                if (c.formula) return null
                if (c.numeric && c.dateStyle) return excelDate(c.text, book.date1904)
                textDate(c.text)?.let { return it }
                if (ym == null) return null
                val day = c.text.toIntOrNull() ?: return null
                return if (day in 1..ym.lengthOfMonth()) ym.atDay(day) else null
            }
            fun dayLike(c: Cell): Boolean = !c.formula && (c.text.toIntOrNull() != null || c.dateStyle ||
                Regex("\\d{1,4}[/.-]\\d{1,2}[/.-]\\d{1,4}").matches(c.text.trim()))
            // Detect repeated day rows per block; column A is the observed person-label column, never a day.
            // While resolving a conflict, look for partial competing grids inside the calendar columns too.
            val lastHeaderColumn = if (corroboratedHeaderRow != null && ym != null) ym.lengthOfMonth() + 1 else Int.MAX_VALUE
            val headers = cellsByRow.filterValues { cells ->
                val resolvedDates = cells.filter { column(it.ref) > 1 && dayLike(it) }
                    .mapNotNull { cell -> headerDate(cell)?.let { column(cell.ref) to it } }
                if (config.allowMultiMonthHeader && ym == null) {
                    resolvedDates.map { it.second }.distinct().size >= 3
                } else {
                    val days = resolvedDates.map { it.second.dayOfMonth }.toSet()
                    listOf(1, 2, 3).all { it in days } || (corroboratedHeaderRow != null &&
                        resolvedDates.filter { it.first <= lastHeaderColumn }.map { it.second.dayOfMonth }.distinct().size >= 3)
                }
            }.toSortedMap()
            if (headers.isEmpty()) { w(null, "DAY_HEADER_MISSING", people.isNotEmpty()); continue }
            val uncorroboratedHeaders = if (corroboratedHeaderRow == null || ym == null) emptySet() else {
                headers.keys.filter { it != corroboratedHeaderRow && !sheet.hasMatchingWeekdayGrid(ym, it - 1, cellsByRow) }.toSet()
            }

            // Map each header row to its active sub-unit header (e.g. UCSP Mealhada / Caneças / Urmeira) if enabled.
            val subUnitByHeaderRow: Map<Int, String?> = if (!config.trackSubUnitBlocks) emptyMap() else {
                val colAByRow = sheet.cells.filter { column(it.ref) == 1 && !it.formula && it.text.isNotBlank() }
                    .associate { row(it.ref) to it.text.trim() }
                var activeSubUnit: String? = null
                val mapped = mutableMapOf<Int, String?>()
                val sortedAllRows = (colAByRow.keys + headers.keys).toSortedSet()
                for (r in sortedAllRows) {
                    colAByRow[r]?.let { txt ->
                        if (isSubUnitHeaderLabel(txt)) activeSubUnit = txt
                    }
                    if (r in headers) mapped[r] = activeSubUnit
                }
                mapped
            }

            val datesByRow = headers.filterKeys { it !in uncorroboratedHeaders }.mapValues { (_, cells) ->
                cells.firstOrNull { column(it.ref) == 1 && it.numeric && it.text.isNotBlank() }?.let { w(it.ref, "NUMERIC_PERSON_COLUMN_HEADER") }
                val valid = mutableMapOf<Int, Pair<LocalDate, String>>()
                cells.filter { column(it.ref) > 1 && dayLike(it) }.forEach { c ->
                    val date = headerDate(c)
                    if (date == null || (ym != null && !config.allowMultiMonthHeader && YearMonth.from(date) != ym)) w(c.ref, "INVALID_DAY")
                    else if (sheet.merged(c.ref)) w(c.ref, "MERGED_DAY_HEADER")
                    else valid[column(c.ref)] = date to c.ref
                }
                val duplicates = valid.values.groupBy { it.first }.filterValues { it.size > 1 }.keys
                valid.filterValues { it.first in duplicates }.values.forEach { w(it.second, "DUPLICATE_DAY") }
                valid.entries.removeIf { it.value.first in duplicates }
                if (ym != null) {
                    val absent = (1..ym.lengthOfMonth()).any { day -> valid.values.none { it.first.dayOfMonth == day } }
                    if (absent) w(cells.first().ref, "MISSING_DAYS")
                }
                val dayColumns = cells.filter { column(it.ref) > 1 && dayLike(it) }.map { column(it.ref) }
                if (dayColumns.isNotEmpty() && (dayColumns.min()..dayColumns.max()).any { it !in dayColumns }) w(cells.first().ref, "HEADER_COLUMN_GAP")
                valid
            }
            if (people.isEmpty()) continue
            val normalizedBreaks = config.unpaidBreakByCode.entries.associate { CodeDictionary.normalizeCodeFolded(it.key) to it.value }
            val normalizedConfirmed = config.confirmedTimesByCode.entries.associate { CodeDictionary.normalizeCodeFolded(it.key) to it.value }

            val peopleByHeader = people.groupBy { headers.keys.lastOrNull { h -> h < row(it.ref) } }
            val ambiguousHeaders = peopleByHeader.filter { (h, rowsInBlock) -> h != null && rowsInBlock.size > 1 }.keys

            for (person in people) {
                fun pw(cell: String?, code: String, date: LocalDate? = null) = w(cell, code, true, date)
                if (sheet.merged(person.ref)) { pw(person.ref, "MERGED_PERSON"); continue }
                val headerRow = headers.keys.lastOrNull { it < row(person.ref) }
                if (headerRow == null) { pw(person.ref, "PERSON_WITHOUT_HEADER"); continue }
                if (headerRow in uncorroboratedHeaders) { pw(person.ref, "MONTH_MISSING_OR_CONFLICT"); continue }
                if (headerRow in ambiguousHeaders) { pw(person.ref, "AMBIGUOUS_PERSON_MATCH"); continue }
                if (row(person.ref) in quarantinedPersonRows) continue
                val dates = datesByRow.getValue(headerRow)
                val subUnit = subUnitByHeaderRow[headerRow]
                for (cell in sheet.cells.filter { row(it.ref) == row(person.ref) && column(it.ref) > 1 && it.text.isNotBlank() }) {
                    if (cell.ref in quarantinedCommentCells) continue
                    val dateHeader = dates[column(cell.ref)]
                    if (dateHeader == null) {
                        val codePattern = if (allowMultiChar) Regex("[A-Za-z][A-Za-z0-9*]*(?:/[A-Za-z][A-Za-z0-9*]*)*") else Regex("[A-Za-z](?:/[A-Za-z])*")
                        if (!cell.formula && codePattern.matches(cell.text.trim())) pw(cell.ref, "CODE_WITHOUT_VALID_DAY")
                        continue
                    }
                    if (cell.formula || sheet.merged(cell.ref)) { pw(cell.ref, "FORMULA_OR_MERGED_SHIFT", dateHeader.first); continue }
                    val rawTrimmed = CodeDictionary.normalizeCodeExact(cell.text)
                    // Explicitly non-working / absence codes (e.g. FE, LM, Dç, LC, FA, D, F, Lf) produce no shift and no error.
                    val wholeDictDef = config.dictionary.resolve(rawTrimmed)
                    if (wholeDictDef?.kind == CodeKind.NON_WORKING) continue

                    val codes = rawTrimmed.split('/').map { it.trim() }
                    if (codes.size > 1 && !config.allowCombinedCodes) { pw(cell.ref, "COMBINED_CODE_UNCONFIRMED", dateHeader.first); continue }
                    val foldedCodes = codes.map { CodeDictionary.normalizeCodeFolded(it) }
                    if (foldedCodes.distinct().size != foldedCodes.size || codes.any { it.isEmpty() }) {
                        pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); continue
                    }
                    val pending = mutableListOf<Shift>()
                    var invalid = false
                    for (rawCode in codes) {
                        val upperCode = rawCode.uppercase(Locale.ROOT)
                        val foldedCode = CodeDictionary.normalizeCodeFolded(rawCode)
                        val dictDef = config.dictionary.resolve(rawCode)
                        if (dictDef?.kind == CodeKind.NON_WORKING) {
                            pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); invalid = true; continue
                        }
                        if (!allowMultiChar && !Regex("[A-Z]").matches(upperCode)) {
                            pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); invalid = true; continue
                        }
                        if (upperCode in blocked) {
                            pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); invalid = true; continue
                        }
                        val sheetLegend = legends[upperCode]?.first()?.third
                        val confirmed = normalizedConfirmed[foldedCode]
                        val resolvedTimes: ConfirmedTimes?
                        val legendRef: String
                        val basis: TimeBasis
                        when {
                            sheetLegend != null -> {
                                resolvedTimes = confirmed ?: ConfirmedTimes(sheetLegend.start, sheetLegend.end)
                                val matchesLegend = confirmed != null && sheetLegend.start == confirmed.start && sheetLegend.end == confirmed.end
                                if (confirmed != null && !matchesLegend) {
                                    pw(cell.ref, "CONFIRMED_TIME_OVERRIDE", dateHeader.first)
                                }
                                legendRef = sheetLegend.ref
                                basis = if (confirmed == null || matchesLegend) TimeBasis.SOURCE_LEGEND else TimeBasis.USER_CONFIRMED
                            }
                            !config.requireInSheetLegend && confirmed != null -> {
                                resolvedTimes = confirmed
                                legendRef = "USER_CONFIRMED:$upperCode"
                                basis = TimeBasis.USER_CONFIRMED
                            }
                            !config.requireInSheetLegend && dictDef != null && dictDef.hasConfirmedTimes -> {
                                resolvedTimes = ConfirmedTimes(dictDef.start!!, dictDef.end!!)
                                legendRef = "PRESET:${dictDef.code}"
                                basis = TimeBasis.PRESET_DICTIONARY
                            }
                            else -> {
                                pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); invalid = true; continue
                            }
                        }
                        val date = dateHeader.first
                        val start = date.atTime(resolvedTimes.start)
                        val end = (if (resolvedTimes.end < resolvedTimes.start) date.plusDays(1) else date).atTime(resolvedTimes.end)
                        if (end <= start || lisbonZone.rules.getValidOffsets(start).size != 1 || lisbonZone.rules.getValidOffsets(end).size != 1) {
                            pw(cell.ref, "AMBIGUOUS_LOCAL_TIME", dateHeader.first); invalid = true; continue
                        }
                        val duration = Duration.between(start.atZone(lisbonZone).toInstant(), end.atZone(lisbonZone).toInstant()).toMinutes()
                        val pause = normalizedBreaks[foldedCode] ?: dictDef?.unpaidBreakMinutes ?: config.defaultUnpaidBreakMinutes
                        if (pause != null && pause >= duration) { pw(cell.ref, "INVALID_BREAK", dateHeader.first); invalid = true; continue }
                        if (pause == null) pw(cell.ref, "BREAK_UNCONFIRMED", dateHeader.first)
                        val idParts = buildList {
                            add(config.sourceId); add(config.personKey); add(date.toString()); add(start.toString()); add(end.toString())
                            if (subUnit != null) add(subUnit)
                        }
                        val id = sha256Hex(idParts.joinToString("\u0000"))
                        pending += Shift(config.sourceId, config.personKey, date, start, end, duration, pause, pause?.let { duration - it },
                            if (pause == null) "BREAK_UNCONFIRMED" else "EXPLICIT_POLICY",
                            listOf(Evidence(sheet.ordinal, cell.ref, dateHeader.second, legendRef, basis, subUnit)), id)
                    }
                    if (!invalid && pending.sortedBy { it.startLocalDateTime }.zipWithNext().any { (a, b) -> a.endLocalDateTime > b.startLocalDateTime }) {
                        pw(cell.ref, "OVERLAPPING_COMBINATION", dateHeader.first); invalid = true
                    }
                    if (!invalid) shifts += pending
                }
            }
        }
        if (matches == 0) warnings += ParseWarning(config.sourceId, null, null, "PERSON_NOT_FOUND_IN_SOURCE", config.personKey)
        val combined = aggregate(shifts)
        return ParseResult(combined.shifts, (warnings + combined.warnings).distinct(), matches, inspected)
    }
}

/** Same-source exact duplicates retain all evidence; cross-source overlaps remain separate. No fetching/cache behavior. */
fun aggregate(input: List<Shift>): Aggregation {
    val warnings = mutableListOf<ParseWarning>()
    val shifts = input.groupBy { it.stableId }.values.map { group ->
        val first = group.first()
        if (group.size > 1) warnings += ParseWarning(first.sourceId, null, null, "EXACT_DUPLICATE")
        val policies = group.map { it.unpaidBreakMinutes }.distinct()
        if (policies.size > 1) warnings += ParseWarning(first.sourceId, null, null, "BREAK_POLICY_CONFLICT", first.personKey, YearMonth.from(first.localDate), first.localDate)
        first.copy(sourceEvidence = group.flatMap { it.sourceEvidence }.distinct().sortedWith(compareBy({ it.sheet }, { it.cell })),
            unpaidBreakMinutes = if (policies.size == 1) first.unpaidBreakMinutes else null,
            workedMinutes = if (policies.size == 1) first.workedMinutes else null,
            confidence = if (policies.size == 1) first.confidence else "BREAK_UNCONFIRMED")
    }.sortedWith(compareBy({ it.localDate }, { it.startLocalDateTime }, { it.sourceId }, { it.stableId }))
    for (i in shifts.indices) for (j in i + 1 until shifts.size) {
        val a = shifts[i]; val b = shifts[j]
        if (a.personKey == b.personKey && a.startLocalDateTime < b.endLocalDateTime && b.startLocalDateTime < a.endLocalDateTime) {
            val code = if (a.sourceId != b.sourceId) "CROSS_SOURCE_OVERLAP" else "SHIFT_OVERLAP"
            warnings += ParseWarning(a.sourceId, null, null, code, a.personKey, YearMonth.from(a.localDate), a.localDate)
            if (a.sourceId != b.sourceId || a.localDate != b.localDate)
                warnings += ParseWarning(b.sourceId, null, null, code, b.personKey, YearMonth.from(b.localDate), b.localDate)
        }
    }
    return Aggregation(shifts, warnings.distinct())
}
