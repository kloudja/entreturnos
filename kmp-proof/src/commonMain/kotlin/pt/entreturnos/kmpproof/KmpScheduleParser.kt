@file:OptIn(kotlin.time.ExperimentalTime::class)

package pt.entreturnos.kmpproof

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.atTime
import kotlinx.datetime.offsetAt
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

private val UNICODE_SPACE = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")

fun normalizeName(value: String): String =
    normalizeUnicodeNfc(value).replace(UNICODE_SPACE, " ").trim().lowercase()

data class KmpYearMonth(val year: Int, val month: Int) : Comparable<KmpYearMonth> {
    init {
        require(month in 1..12) { "Invalid month $month" }
    }

    fun lengthOfMonth(): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) 29 else 28
        else -> error("Invalid month $month")
    }

    fun atDay(day: Int): LocalDate = LocalDate(year, month, day)

    override fun compareTo(other: KmpYearMonth): Int =
        if (year != other.year) year.compareTo(other.year) else month.compareTo(other.month)

    override fun toString(): String = "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}"

    companion object {
        fun from(date: LocalDate): KmpYearMonth = KmpYearMonth(date.year, date.monthNumber)
    }
}

data class KmpConfirmedTimes(val start: LocalTime, val end: LocalTime)

enum class KmpTimeBasis { SOURCE_LEGEND, USER_CONFIRMED, PRESET_DICTIONARY }

enum class KmpCodeKind { WORKING, NON_WORKING, MODIFIER }

data class KmpCodeDefinition(
    val code: String,
    val kind: KmpCodeKind,
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    val unpaidBreakMinutes: Int? = null,
    val caseSensitive: Boolean = false,
) {
    val hasConfirmedTimes: Boolean get() = kind == KmpCodeKind.WORKING && start != null && end != null
}

data class KmpCodeDictionary(val entries: List<KmpCodeDefinition> = emptyList()) {
    val isEmpty: Boolean get() = entries.isEmpty()

    private fun exactKey(raw: String): String = normalizeUnicodeNfc(raw).replace('\u00a0', ' ').trim()
    private fun foldedKey(raw: String): String = exactKey(raw).lowercase()

    fun resolve(rawCode: String): KmpCodeDefinition? {
        val exact = exactKey(rawCode)
        if (exact.isEmpty()) return null
        entries.firstOrNull { exactKey(it.code) == exact }?.let { return it }
        val folded = exact.lowercase()
        return entries.firstOrNull { !it.caseSensitive && foldedKey(it.code) == folded }
    }
}

data class KmpEvidence(
    val sheet: Int,
    val cell: String,
    val header: String,
    val legend: String,
    val timeBasis: KmpTimeBasis = KmpTimeBasis.SOURCE_LEGEND,
    val subUnit: String? = null,
    val modifiers: List<String> = emptyList(),
)

data class KmpParseWarning(
    val sourceId: String,
    val sheet: Int?,
    val cell: String?,
    val code: String,
    val personKey: String? = null,
    val month: KmpYearMonth? = null,
    val localDate: LocalDate? = null,
)

data class KmpShift(
    val sourceId: String,
    val personKey: String,
    val localDate: LocalDate,
    val startLocalDateTime: LocalDateTime,
    val endLocalDateTime: LocalDateTime,
    val elapsedMinutes: Long,
    val unpaidBreakMinutes: Int?,
    val workedMinutes: Long?,
    val confidence: String,
    val sourceEvidence: List<KmpEvidence>,
    val stableId: String,
)

data class KmpSourceConfig(
    val sourceId: String,
    val personKey: String,
    val exactName: String,
    val aliases: List<String> = emptyList(),
    val includeHidden: Boolean = false,
    val allowCombinedCodes: Boolean = false,
    val unpaidBreakByCode: Map<String, Int> = emptyMap(),
    val confirmedTimesByCode: Map<String, KmpConfirmedTimes> = emptyMap(),
    val dictionary: KmpCodeDictionary = KmpCodeDictionary(),
    val requireInSheetLegend: Boolean = true,
    val scopeTimeNotesToPersonRow: Boolean = false,
    val trackSubUnitBlocks: Boolean = false,
)

data class KmpParseResult(
    val shifts: List<KmpShift>,
    val warnings: List<KmpParseWarning>,
    val matchedRows: Int,
    val inspectedSheets: Int,
    val matchedNames: List<String> = emptyList(),
)

data class KmpAggregation(
    val shifts: List<KmpShift>,
    val warnings: List<KmpParseWarning>,
)

private val PT_MONTHS = listOf(
    "janeiro", "fevereiro", "março", "abril", "maio", "junho",
    "julho", "agosto", "setembro", "outubro", "novembro", "dezembro",
)
private val PT_MONTH_REGEX = Regex("^(${PT_MONTHS.joinToString("|")})\\s+(\\d{4})$")
private val NUM_MONTH_REGEX = Regex("^(\\d{1,2})[/.-](\\d{4})$")
private val DMY_SLASH = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{4})$")
private val DMY_DASH = Regex("^(\\d{1,2})-(\\d{1,2})-(\\d{4})$")
private val DMY_DOT = Regex("^(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4})$")
private val YMD_ISO = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
private val DAY_LIKE_DATE = Regex("\\d{1,4}[/.-]\\d{1,2}[/.-]\\d{1,4}")
private val CODE_CELL_REGEX = Regex("[A-Za-z](?:/[A-Za-z])*")
private val MULTI_CODE_CELL_REGEX = Regex("[A-Za-z][A-Za-z0-9*]*(?:/[A-Za-z][A-Za-z0-9*]*)*")
private val SINGLE_LETTER = Regex("[A-Z]")
private val VALID_CONFIG_CODE = Regex("[^\\s/\\u0000]{1,24}")
private val UNSTRUCTURED_CLOCK = Regex("\\d{1,2}[:hH]")

private data class Legend(val start: LocalTime, val end: LocalTime, val ref: String)

private const val CLOCK = "(\\d{1,2})[:hH](\\d{2})?"
private val LEGEND_PATTERN = Regex("^\\s*([A-Z])\\s*[-:–]\\s*$CLOCK\\s*(?:às|as|[-–])\\s*$CLOCK\\s*$", RegexOption.IGNORE_CASE)
private val MULTI_LEGEND_PATTERN = Regex("^\\s*([A-Za-z][A-Za-z0-9*]{0,15})\\s*[-:–]\\s*$CLOCK\\s*(?:às|as|[-–])\\s*$CLOCK\\s*$", RegexOption.IGNORE_CASE)

private fun parseMonth(value: String): KmpYearMonth? {
    val text = normalizeName(value)
    val pt = PT_MONTH_REGEX.matchEntire(text)
    return runCatching {
        if (pt != null) {
            KmpYearMonth(pt.groupValues[2].toInt(), PT_MONTHS.indexOf(pt.groupValues[1]) + 1)
        } else {
            val m = NUM_MONTH_REGEX.matchEntire(text) ?: return null
            KmpYearMonth(m.groupValues[2].toInt(), m.groupValues[1].toInt())
        }
    }.getOrNull()
}

private fun parseTextDate(raw: String): LocalDate? {
    val text = raw.trim()
    YMD_ISO.matchEntire(text)?.let { m ->
        return runCatching { LocalDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
    }
    for (pattern in listOf(DMY_SLASH, DMY_DASH, DMY_DOT)) {
        pattern.matchEntire(text)?.let { m ->
            return runCatching { LocalDate(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt()) }.getOrNull()
        }
    }
    return null
}

private fun parseLegend(cell: KmpCell, allowMultiChar: Boolean): Pair<String, Legend>? {
    val pattern = if (allowMultiChar) MULTI_LEGEND_PATTERN else LEGEND_PATTERN
    val m = pattern.matchEntire(cell.text.replace('\u00a0', ' ')) ?: return null
    return runCatching {
        normalizeUnicodeNfc(m.groupValues[1]).trim().uppercase() to Legend(
            LocalTime(m.groupValues[2].toInt(), m.groupValues[3].ifEmpty { "0" }.toInt()),
            LocalTime(m.groupValues[4].toInt(), m.groupValues[5].ifEmpty { "0" }.toInt()),
            cell.ref,
        )
    }.getOrNull()
}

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

internal val LISBON_ZONE: TimeZone = TimeZone.of("Europe/Lisbon")

/**
 * Resolves [localDateTime] in [zone] strictly, matching JVM `ZoneRules.getValidOffsets(ldt).size == 1`.
 * Returns null for both spring-forward gaps (0 valid offsets) and fall-back overlaps (2 valid offsets).
 */
internal fun resolveStrictInstant(localDateTime: LocalDateTime, zone: TimeZone = LISBON_ZONE): Instant? {
    val utcNominal = localDateTime.toInstant(UtcOffset.ZERO)
    val observedOffsets = linkedSetOf(
        zone.offsetAt(utcNominal - 24.hours),
        zone.offsetAt(utcNominal - 3.hours),
        zone.offsetAt(utcNominal),
        zone.offsetAt(utcNominal + 3.hours),
        zone.offsetAt(utcNominal + 24.hours),
    )
    val validInstants = mutableListOf<Instant>()
    for (offset in observedOffsets) {
        val candidate = utcNominal - offset.totalSeconds.seconds
        if (candidate.toLocalDateTime(zone) == localDateTime) {
            validInstants += candidate
        }
    }
    return validInstants.singleOrNull()
}

internal fun formatIsoDateTime(ldt: LocalDateTime): String {
    val d = ldt.date
    val t = ldt.time
    val base = "${d.year.toString().padStart(4, '0')}-${d.monthNumber.toString().padStart(2, '0')}-${d.dayOfMonth.toString().padStart(2, '0')}" +
        "T${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"
    return if (t.second == 0) base else "$base:${t.second.toString().padStart(2, '0')}"
}

class KmpScheduleParser {
    fun parseBytes(bytes: ByteArray, config: KmpSourceConfig): KmpParseResult {
        require(config.sourceId.isNotBlank() && config.personKey.isNotBlank() && normalizeName(config.exactName).isNotEmpty())
        require('\u0000' !in config.sourceId && '\u0000' !in config.personKey)
        val allowMultiChar = !config.dictionary.isEmpty || !config.requireInSheetLegend
        require(config.unpaidBreakByCode.all {
            (if (allowMultiChar) VALID_CONFIG_CODE.matches(it.key) else SINGLE_LETTER.matches(it.key)) && it.value >= 0
        })
        require(config.confirmedTimesByCode.all {
            (if (allowMultiChar) VALID_CONFIG_CODE.matches(it.key) else SINGLE_LETTER.matches(it.key)) && it.value.start != it.value.end
        })

        val acceptedNames = buildSet {
            add(normalizeName(config.exactName))
            config.aliases.map(::normalizeName).filter { it.isNotEmpty() }.forEach(::add)
        }
        val warnings = mutableListOf<KmpParseWarning>()
        val book = try {
            KmpXlsx.read(bytes)
        } catch (_: Exception) {
            return KmpParseResult(
                shifts = emptyList(),
                warnings = listOf(KmpParseWarning(config.sourceId, null, null, "UNREADABLE_XLSX", config.personKey)),
                matchedRows = 0,
                inspectedSheets = 0,
            )
        }

        val shifts = mutableListOf<KmpShift>()
        val matchedNames = linkedSetOf<String>()
        var matches = 0
        var inspected = 0

        for (sheet in book.sheets) {
            var sheetMonth: KmpYearMonth? = null
            fun w(cell: String?, code: String, personal: Boolean = false, date: LocalDate? = null) {
                warnings += KmpParseWarning(
                    sourceId = config.sourceId,
                    sheet = sheet.ordinal,
                    cell = cell,
                    code = code,
                    personKey = if (personal) config.personKey else null,
                    month = sheetMonth,
                    localDate = date,
                )
            }

            if (sheet.hidden && !config.includeHidden) {
                w(null, "HIDDEN_SHEET_SKIPPED")
                continue
            }
            inspected++
            if (sheet.hidden) w(null, "HIDDEN_SHEET_INCLUDED")

            val people = sheet.cells.filter {
                column(it.ref) == 1 && !it.formula && normalizeName(it.text) in acceptedNames
            }
            matches += people.size
            people.forEach { matchedNames += normalizeUnicodeNfc(it.text).replace(UNICODE_SPACE, " ").trim() }

            val metadata = sheet.cells.filter { column(it.ref) == 1 && row(it.ref) <= 2 }
            val candidates = listOfNotNull(parseMonth(sheet.name)) +
                metadata.mapNotNull { if (it.formula) null else parseMonth(it.text) }
            if (candidates.distinct().size != 1) {
                w(null, "MONTH_MISSING_OR_CONFLICT", people.isNotEmpty())
                continue
            }
            val ym = candidates.first()
            sheetMonth = ym
            if (people.isEmpty()) w(null, "PERSON_NOT_FOUND_IN_SHEET", true)

            val legendCells = sheet.cells.mapNotNull { c -> parseLegend(c, allowMultiChar)?.let { Triple(c, it.first, it.second) } }
            val legends = legendCells.groupBy { it.second }
            val blocked = mutableSetOf<String>()
            legends.forEach { (code, entries) ->
                if (entries.map { it.third.start to it.third.end }.distinct().size != 1 || entries.any { it.first.formula }) {
                    blocked += code
                    w(entries.first().first.ref, "AMBIGUOUS_LEGEND")
                }
            }

            val matchedPersonRows = people.map { row(it.ref) }.toSet()
            val quarantinedPersonRows = mutableSetOf<Int>()
            val quarantinedCommentCells = mutableSetOf<String>()
            val unparsedTimes = sheet.cells.filter { c ->
                !c.formula && UNSTRUCTURED_CLOCK.containsMatchIn(c.text) && legendCells.none { it.first.ref == c.ref }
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
                for ((ref, texts) in sheet.comments) {
                    if (texts.any { UNSTRUCTURED_CLOCK.containsMatchIn(it) }) {
                        val isOwn = row(ref) in matchedPersonRows
                        w(ref, "UNSTRUCTURED_TIME_NOTE", isOwn)
                        if (isOwn) quarantinedCommentCells += ref
                    }
                }
                if (sheetLevelUnparsed) continue
            }

            fun headerDate(c: KmpCell): LocalDate? {
                if (c.formula) return null
                if (c.numeric && c.dateStyle) return excelDate(c.text, book.date1904)
                parseTextDate(c.text)?.let { return it }
                val day = c.text.toIntOrNull() ?: return null
                return if (day in 1..ym.lengthOfMonth()) ym.atDay(day) else null
            }

            fun dayLike(c: KmpCell): Boolean = !c.formula && (
                c.text.toIntOrNull() != null || c.dateStyle || DAY_LIKE_DATE.matches(c.text.trim())
                )

            val headers = sheet.cells.groupBy { row(it.ref) }
                .filterValues { cells ->
                    val days = cells.filter { column(it.ref) > 1 && dayLike(it) }
                        .mapNotNull { headerDate(it)?.dayOfMonth }
                    days.distinct().size >= 3 && listOf(1, 2, 3).all { it in days }
                }
                .entries.sortedBy { it.key }
                .associate { it.key to it.value }

            if (headers.isEmpty()) {
                w(null, "DAY_HEADER_MISSING", people.isNotEmpty())
                continue
            }

            val subUnitByHeaderRow: Map<Int, String?> = if (!config.trackSubUnitBlocks) emptyMap() else {
                val colAByRow = sheet.cells.filter { column(it.ref) == 1 && !it.formula && it.text.isNotBlank() }
                    .associate { row(it.ref) to it.text.trim() }
                var activeSubUnit: String? = null
                val mapped = mutableMapOf<Int, String?>()
                for (r in (colAByRow.keys + headers.keys).sorted()) {
                    colAByRow[r]?.let { txt -> if (isSubUnitHeaderLabel(txt)) activeSubUnit = txt }
                    if (r in headers) mapped[r] = activeSubUnit
                }
                mapped
            }

            val datesByRow = headers.mapValues { (_, cells) ->
                cells.firstOrNull { column(it.ref) == 1 && it.numeric && it.text.isNotBlank() }
                    ?.let { w(it.ref, "NUMERIC_PERSON_COLUMN_HEADER") }
                val valid = LinkedHashMap<Int, Pair<LocalDate, String>>()
                cells.filter { column(it.ref) > 1 && dayLike(it) }.forEach { c ->
                    val date = headerDate(c)
                    if (date == null || KmpYearMonth.from(date) != ym) w(c.ref, "INVALID_DAY")
                    else if (sheet.merged(c.ref)) w(c.ref, "MERGED_DAY_HEADER")
                    else valid[column(c.ref)] = date to c.ref
                }
                val duplicates = valid.values.groupBy { it.first }.filterValues { it.size > 1 }.keys
                valid.filterValues { it.first in duplicates }.values.forEach { w(it.second, "DUPLICATE_DAY") }
                val duplicateColumns = valid.filterValues { it.first in duplicates }.keys.toList()
                duplicateColumns.forEach { valid.remove(it) }
                val absent = (1..ym.lengthOfMonth()).any { day -> valid.values.none { it.first.dayOfMonth == day } }
                if (absent) w(cells.first().ref, "MISSING_DAYS")
                val dayColumns = cells.filter { column(it.ref) > 1 && dayLike(it) }.map { column(it.ref) }
                if (dayColumns.isNotEmpty() && (dayColumns.min()..dayColumns.max()).any { it !in dayColumns }) {
                    w(cells.first().ref, "HEADER_COLUMN_GAP")
                }
                valid
            }

            if (people.isEmpty()) continue
            val normalizedBreaks = config.unpaidBreakByCode.entries.associate { normalizeUnicodeNfc(it.key).trim().lowercase() to it.value }
            val normalizedConfirmed = config.confirmedTimesByCode.entries.associate { normalizeUnicodeNfc(it.key).trim().lowercase() to it.value }

            val peopleByHeader = people.groupBy { headers.keys.lastOrNull { h -> h < row(it.ref) } }
            val ambiguousHeaders = peopleByHeader.filter { (h, rowsInBlock) -> h != null && rowsInBlock.size > 1 }.keys

            for (person in people) {
                fun pw(cell: String?, code: String, date: LocalDate? = null) = w(cell, code, true, date)
                if (sheet.merged(person.ref)) {
                    pw(person.ref, "MERGED_PERSON")
                    continue
                }
                val headerRow = headers.keys.lastOrNull { it < row(person.ref) }
                if (headerRow == null) {
                    pw(person.ref, "PERSON_WITHOUT_HEADER")
                    continue
                }
                if (headerRow in ambiguousHeaders) {
                    pw(person.ref, "AMBIGUOUS_PERSON_MATCH")
                    continue
                }
                if (row(person.ref) in quarantinedPersonRows) continue
                val dates = datesByRow.getValue(headerRow)
                val subUnit = subUnitByHeaderRow[headerRow]
                for (cell in sheet.cells.filter { row(it.ref) == row(person.ref) && column(it.ref) > 1 && it.text.isNotBlank() }) {
                    if (cell.ref in quarantinedCommentCells) continue
                    val dateHeader = dates[column(cell.ref)]
                    if (dateHeader == null) {
                        val pattern = if (allowMultiChar) MULTI_CODE_CELL_REGEX else CODE_CELL_REGEX
                        if (!cell.formula && pattern.matches(cell.text.trim())) {
                            pw(cell.ref, "CODE_WITHOUT_VALID_DAY")
                        }
                        continue
                    }
                    if (cell.formula || sheet.merged(cell.ref)) {
                        pw(cell.ref, "FORMULA_OR_MERGED_SHIFT", dateHeader.first)
                        continue
                    }
                    val rawTrimmed = normalizeUnicodeNfc(cell.text).replace('\u00a0', ' ').trim()
                    if (config.dictionary.resolve(rawTrimmed)?.kind == KmpCodeKind.NON_WORKING) continue

                    val codes = rawTrimmed.split('/').map { it.trim() }
                    if (codes.size > 1 && !config.allowCombinedCodes) {
                        pw(cell.ref, "COMBINED_CODE_UNCONFIRMED", dateHeader.first)
                        continue
                    }
                    val foldedCodes = codes.map { it.lowercase() }
                    if (foldedCodes.distinct().size != foldedCodes.size || codes.any { it.isEmpty() }) {
                        pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first)
                        continue
                    }
                    val pending = mutableListOf<KmpShift>()
                    var invalid = false
                    for (rawCode in codes) {
                        val upperCode = rawCode.uppercase()
                        val foldedCode = rawCode.lowercase()
                        val dictDef = config.dictionary.resolve(rawCode)
                        if (dictDef?.kind == KmpCodeKind.NON_WORKING) {
                            pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); invalid = true; continue
                        }
                        if (!allowMultiChar && !SINGLE_LETTER.matches(upperCode)) {
                            pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); invalid = true; continue
                        }
                        if (upperCode in blocked) {
                            pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); invalid = true; continue
                        }
                        val sheetLegend = legends[upperCode]?.first()?.third
                        val confirmed = normalizedConfirmed[foldedCode]
                        val times: KmpConfirmedTimes
                        val legendRef: String
                        val basis: KmpTimeBasis
                        when {
                            sheetLegend != null -> {
                                times = confirmed ?: KmpConfirmedTimes(sheetLegend.start, sheetLegend.end)
                                if (confirmed != null && (sheetLegend.start != confirmed.start || sheetLegend.end != confirmed.end)) {
                                    pw(cell.ref, "CONFIRMED_TIME_OVERRIDE", dateHeader.first)
                                }
                                legendRef = sheetLegend.ref
                                basis = if (confirmed == null) KmpTimeBasis.SOURCE_LEGEND else KmpTimeBasis.USER_CONFIRMED
                            }
                            !config.requireInSheetLegend && confirmed != null -> {
                                times = confirmed
                                legendRef = "USER_CONFIRMED:$upperCode"
                                basis = KmpTimeBasis.USER_CONFIRMED
                            }
                            !config.requireInSheetLegend && dictDef != null && dictDef.hasConfirmedTimes -> {
                                times = KmpConfirmedTimes(dictDef.start!!, dictDef.end!!)
                                legendRef = "PRESET:${dictDef.code}"
                                basis = KmpTimeBasis.PRESET_DICTIONARY
                            }
                            else -> {
                                pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); invalid = true; continue
                            }
                        }
                        val date = dateHeader.first
                        val start = date.atTime(times.start)
                        val endDate = if (times.end < times.start) date.plus(1, DateTimeUnit.DAY) else date
                        val end = endDate.atTime(times.end)
                        val startInstant = resolveStrictInstant(start, LISBON_ZONE)
                        val endInstant = resolveStrictInstant(end, LISBON_ZONE)
                        if (end <= start || startInstant == null || endInstant == null) {
                            pw(cell.ref, "AMBIGUOUS_LOCAL_TIME", dateHeader.first)
                            invalid = true
                            continue
                        }
                        val duration = (endInstant - startInstant).inWholeMinutes
                        val pause = normalizedBreaks[foldedCode] ?: dictDef?.unpaidBreakMinutes
                        if (pause != null && pause >= duration) {
                            pw(cell.ref, "INVALID_BREAK", dateHeader.first)
                            invalid = true
                            continue
                        }
                        if (pause == null) pw(cell.ref, "BREAK_UNCONFIRMED", dateHeader.first)
                        val idParts = buildList {
                            add(config.sourceId)
                            add(config.personKey)
                            add(date.toString())
                            add(formatIsoDateTime(start))
                            add(formatIsoDateTime(end))
                            if (subUnit != null) add(subUnit)
                        }
                        val id = sha256Hex(idParts.joinToString("\u0000"))
                        pending += KmpShift(
                            sourceId = config.sourceId,
                            personKey = config.personKey,
                            localDate = date,
                            startLocalDateTime = start,
                            endLocalDateTime = end,
                            elapsedMinutes = duration,
                            unpaidBreakMinutes = pause,
                            workedMinutes = pause?.let { duration - it },
                            confidence = if (pause == null) "BREAK_UNCONFIRMED" else "EXPLICIT_POLICY",
                            sourceEvidence = listOf(
                                KmpEvidence(
                                    sheet = sheet.ordinal,
                                    cell = cell.ref,
                                    header = dateHeader.second,
                                    legend = legendRef,
                                    timeBasis = basis,
                                    subUnit = subUnit,
                                ),
                            ),
                            stableId = id,
                        )
                    }
                    if (!invalid && pending.sortedBy { it.startLocalDateTime }.zipWithNext().any { (a, b) -> a.endLocalDateTime > b.startLocalDateTime }) {
                        pw(cell.ref, "OVERLAPPING_COMBINATION", dateHeader.first)
                        invalid = true
                    }
                    if (!invalid) shifts += pending
                }
            }
        }

        if (matches == 0) {
            warnings += KmpParseWarning(config.sourceId, null, null, "PERSON_NOT_FOUND_IN_SOURCE", config.personKey)
        }
        val combined = aggregateKmp(shifts)
        return KmpParseResult(
            shifts = combined.shifts,
            warnings = (warnings + combined.warnings).distinct(),
            matchedRows = matches,
            inspectedSheets = inspected,
            matchedNames = matchedNames.toList(),
        )
    }
}

fun aggregateKmp(input: List<KmpShift>): KmpAggregation {
    val warnings = mutableListOf<KmpParseWarning>()
    val shifts = input.groupBy { it.stableId }.values.map { group ->
        val first = group.first()
        if (group.size > 1) warnings += KmpParseWarning(first.sourceId, null, null, "EXACT_DUPLICATE")
        val policies = group.map { it.unpaidBreakMinutes }.distinct()
        if (policies.size > 1) {
            warnings += KmpParseWarning(
                sourceId = first.sourceId,
                sheet = null,
                cell = null,
                code = "BREAK_POLICY_CONFLICT",
                personKey = first.personKey,
                month = KmpYearMonth.from(first.localDate),
                localDate = first.localDate,
            )
        }
        first.copy(
            sourceEvidence = group.flatMap { it.sourceEvidence }.distinct().sortedWith(compareBy({ it.sheet }, { it.cell })),
            unpaidBreakMinutes = if (policies.size == 1) first.unpaidBreakMinutes else null,
            workedMinutes = if (policies.size == 1) first.workedMinutes else null,
            confidence = if (policies.size == 1) first.confidence else "BREAK_UNCONFIRMED",
        )
    }.sortedWith(compareBy({ it.localDate }, { it.startLocalDateTime }, { it.sourceId }, { it.stableId }))

    for (i in shifts.indices) {
        for (j in i + 1 until shifts.size) {
            val a = shifts[i]
            val b = shifts[j]
            if (a.personKey == b.personKey && a.startLocalDateTime < b.endLocalDateTime && b.startLocalDateTime < a.endLocalDateTime) {
                val code = if (a.sourceId != b.sourceId) "CROSS_SOURCE_OVERLAP" else "SHIFT_OVERLAP"
                warnings += KmpParseWarning(a.sourceId, null, null, code, a.personKey, KmpYearMonth.from(a.localDate), a.localDate)
                if (a.sourceId != b.sourceId || a.localDate != b.localDate) {
                    warnings += KmpParseWarning(b.sourceId, null, null, code, b.personKey, KmpYearMonth.from(b.localDate), b.localDate)
                }
            }
        }
    }
    return KmpAggregation(shifts, warnings.distinct())
}

fun canonicalDigest(result: KmpParseResult): String {
    val lines = buildList {
        add("sheets=${result.inspectedSheets}|rows=${result.matchedRows}")
        result.shifts.forEach { s ->
            val ev = s.sourceEvidence.joinToString(",") { "${it.sheet}:${it.cell}:${it.header}:${it.legend}:${it.timeBasis}" }
            add("S|${s.stableId}|${s.localDate}|${formatIsoDateTime(s.startLocalDateTime)}|${formatIsoDateTime(s.endLocalDateTime)}|${s.elapsedMinutes}|${s.unpaidBreakMinutes}|${s.workedMinutes}|$ev")
        }
        result.warnings.forEach { w ->
            add("W|${w.sourceId}|${w.sheet}|${w.cell}|${w.code}|${w.personKey}|${w.month}|${w.localDate}")
        }
    }
    return sha256Hex(lines.joinToString("\n")).take(12)
}
