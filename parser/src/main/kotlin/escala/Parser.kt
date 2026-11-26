package escala

import java.nio.file.Path
import java.security.MessageDigest
import java.text.Normalizer
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

fun normalizeName(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)
    .replace(Regex("[\\s\\p{Z}]+"), " ").trim().lowercase(Locale.ROOT)

data class SourceConfig(
    val sourceId: String,
    val personKey: String,
    val exactName: String,
    val includeHidden: Boolean = false,
    val allowCombinedCodes: Boolean = false,
    /** Explicit source policy only. Missing value means unknown, never an assumed zero. */
    val unpaidBreakByCode: Map<String, Int> = emptyMap(),
    /** Explicit human correction. Original legend coordinates are retained in evidence. */
    val confirmedTimesByCode: Map<String, ConfirmedTimes> = emptyMap()
)
data class ConfirmedTimes(val start: LocalTime, val end: LocalTime)
enum class TimeBasis { SOURCE_LEGEND, USER_CONFIRMED }
data class Evidence(val sheet: Int, val cell: String, val header: String, val legend: String,
    val timeBasis: TimeBasis = TimeBasis.SOURCE_LEGEND)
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

private val months = listOf("janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro")
private fun month(value: String): YearMonth? {
    val text = normalizeName(value)
    val pt = Regex("^(${months.joinToString("|")})\\s+(\\d{4})$").matchEntire(text)
    return runCatching {
        if (pt != null) YearMonth.of(pt.groupValues[2].toInt(), months.indexOf(pt.groupValues[1]) + 1)
        else {
            val m = Regex("^(\\d{1,2})[/.-](\\d{4})$").matchEntire(text) ?: return null
            YearMonth.of(m.groupValues[2].toInt(), m.groupValues[1].toInt())
        }
    }.getOrNull()
}
private fun textDate(text: String): LocalDate? = listOf("d/M/uuuu", "d-M-uuuu", "d.M.uuuu", "uuuu-MM-dd").firstNotNullOfOrNull {
    runCatching { LocalDate.parse(text.trim(), DateTimeFormatter.ofPattern(it).withResolverStyle(java.time.format.ResolverStyle.STRICT)) }.getOrNull()
}
private data class Legend(val start: LocalTime, val end: LocalTime, val ref: String)
private val clock = "(\\d{1,2})[:hH](\\d{2})?"
private val legendPattern = Regex("^\\s*([A-Z])\\s*[-:–]\\s*$clock\\s*(?:às|as|[-–])\\s*$clock\\s*$", RegexOption.IGNORE_CASE)
private fun legend(cell: Cell): Pair<String, Legend>? {
    val m = legendPattern.matchEntire(cell.text.replace('\u00a0', ' ')) ?: return null
    return runCatching {
        m.groupValues[1].uppercase(Locale.ROOT) to Legend(
            LocalTime.of(m.groupValues[2].toInt(), m.groupValues[3].ifEmpty { "0" }.toInt()),
            LocalTime.of(m.groupValues[4].toInt(), m.groupValues[5].ifEmpty { "0" }.toInt()), cell.ref)
    }.getOrNull()
}
private fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
private val zone = ZoneId.of("Europe/Lisbon")

class ScheduleParser {
    fun parse(path: Path, config: SourceConfig): ParseResult {
        require(config.sourceId.isNotBlank() && config.personKey.isNotBlank() && normalizeName(config.exactName).isNotEmpty())
        require('\u0000' !in config.sourceId && '\u0000' !in config.personKey)
        require(config.unpaidBreakByCode.all { Regex("[A-Z]").matches(it.key) && it.value >= 0 })
        require(config.confirmedTimesByCode.all { Regex("[A-Z]").matches(it.key) && it.value.start != it.value.end })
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
            val people = sheet.cells.filter { column(it.ref) == 1 && !it.formula && normalizeName(it.text) == normalizeName(config.exactName) }
            matches += people.size
            val metadata = sheet.cells.filter { column(it.ref) == 1 && row(it.ref) <= 2 }
            val candidates = listOfNotNull(month(sheet.name)) + metadata.mapNotNull { if (it.formula) null else month(it.text) }
            if (candidates.distinct().size != 1) { w(null, "MONTH_MISSING_OR_CONFLICT", people.isNotEmpty()); continue }
            val ym = candidates.first()
            sheetMonth = ym
            if (people.isEmpty()) w(null, "PERSON_NOT_FOUND_IN_SHEET", true)
            val legendCells = sheet.cells.mapNotNull { c -> legend(c)?.let { Triple(c, it.first, it.second) } }
            val legends = legendCells.groupBy { it.second }
            val blocked = mutableSetOf<String>()
            legends.forEach { (code, entries) ->
                if (entries.map { it.third.start to it.third.end }.distinct().size != 1 || entries.any { it.first.formula }) {
                    blocked += code; w(entries.first().first.ref, "AMBIGUOUS_LEGEND")
                }
            }
            // Unstructured clock notes may override an interval for one day/person. Never silently ignore them.
            val unparsedTimes = sheet.cells.filter { c -> !c.formula && Regex("\\d{1,2}[:hH]").containsMatchIn(c.text) && legendCells.none { it.first.ref == c.ref } }
            if (unparsedTimes.isNotEmpty()) {
                unparsedTimes.forEach { w(it.ref, "UNSTRUCTURED_TIME_NOTE", people.isNotEmpty()) }
                continue
            }
            fun headerDate(c: Cell): LocalDate? {
                if (c.formula) return null
                if (c.numeric && c.dateStyle) return excelDate(c.text, book.date1904)
                textDate(c.text)?.let { return it }
                val day = c.text.toIntOrNull() ?: return null
                return if (day in 1..ym.lengthOfMonth()) ym.atDay(day) else null
            }
            fun dayLike(c: Cell): Boolean = !c.formula && (c.text.toIntOrNull() != null || c.dateStyle ||
                Regex("\\d{1,4}[/.-]\\d{1,2}[/.-]\\d{1,4}").matches(c.text.trim()))
            // Detect repeated day rows per block; column A is the observed person-label column, never a day.
            val headers = sheet.cells.groupBy { row(it.ref) }.filterValues { cells ->
                val days = cells.filter { column(it.ref) > 1 && dayLike(it) }.mapNotNull { headerDate(it)?.dayOfMonth }
                days.distinct().size >= 3 && listOf(1, 2, 3).all { it in days }
            }.toSortedMap()
            if (headers.isEmpty()) { w(null, "DAY_HEADER_MISSING", people.isNotEmpty()); continue }
            val datesByRow = headers.mapValues { (_, cells) ->
                cells.firstOrNull { column(it.ref) == 1 && it.numeric && it.text.isNotBlank() }?.let { w(it.ref, "NUMERIC_PERSON_COLUMN_HEADER") }
                val valid = mutableMapOf<Int, Pair<LocalDate, String>>()
                cells.filter { column(it.ref) > 1 && dayLike(it) }.forEach { c ->
                    val date = headerDate(c)
                    if (date == null || YearMonth.from(date) != ym) w(c.ref, "INVALID_DAY")
                    else if (sheet.merged(c.ref)) w(c.ref, "MERGED_DAY_HEADER")
                    else valid[column(c.ref)] = date to c.ref
                }
                val duplicates = valid.values.groupBy { it.first }.filterValues { it.size > 1 }.keys
                valid.filterValues { it.first in duplicates }.values.forEach { w(it.second, "DUPLICATE_DAY") }
                valid.entries.removeIf { it.value.first in duplicates }
                val absent = (1..ym.lengthOfMonth()).any { day -> valid.values.none { it.first.dayOfMonth == day } }
                if (absent) w(cells.first().ref, "MISSING_DAYS")
                val dayColumns = cells.filter { column(it.ref) > 1 && dayLike(it) }.map { column(it.ref) }
                if (dayColumns.isNotEmpty() && (dayColumns.min()..dayColumns.max()).any { it !in dayColumns }) w(cells.first().ref, "HEADER_COLUMN_GAP")
                valid
            }
            if (people.isEmpty()) continue
            for (person in people) {
                fun pw(cell: String?, code: String, date: LocalDate? = null) = w(cell, code, true, date)
                if (sheet.merged(person.ref)) { pw(person.ref, "MERGED_PERSON"); continue }
                val headerRow = headers.keys.lastOrNull { it < row(person.ref) }
                if (headerRow == null) { pw(person.ref, "PERSON_WITHOUT_HEADER"); continue }
                val dates = datesByRow.getValue(headerRow)
                for (cell in sheet.cells.filter { row(it.ref) == row(person.ref) && column(it.ref) > 1 && it.text.isNotBlank() }) {
                    val dateHeader = dates[column(cell.ref)]
                    if (dateHeader == null) {
                        if (!cell.formula && Regex("[A-Za-z](?:/[A-Za-z])*").matches(cell.text.trim())) pw(cell.ref, "CODE_WITHOUT_VALID_DAY")
                        continue
                    }
                    if (cell.formula || sheet.merged(cell.ref)) { pw(cell.ref, "FORMULA_OR_MERGED_SHIFT", dateHeader.first); continue }
                    val codes = cell.text.trim().uppercase(Locale.ROOT).split('/')
                    if (codes.size > 1 && !config.allowCombinedCodes) { pw(cell.ref, "COMBINED_CODE_UNCONFIRMED", dateHeader.first); continue }
                    if (codes.distinct().size != codes.size || codes.any { !Regex("[A-Z]").matches(it) || it !in legends || it in blocked }) {
                        pw(cell.ref, "UNKNOWN_OR_AMBIGUOUS_CODE", dateHeader.first); continue
                    }
                    val pending = mutableListOf<Shift>()
                    var invalid = false
                    for (code in codes) {
                        val l = legends.getValue(code).first().third
                        val confirmed = config.confirmedTimesByCode[code]
                        val times = confirmed ?: ConfirmedTimes(l.start, l.end)
                        if (confirmed != null && (l.start != confirmed.start || l.end != confirmed.end)) pw(cell.ref, "CONFIRMED_TIME_OVERRIDE", dateHeader.first)
                        val date = dateHeader.first
                        val start = date.atTime(times.start)
                        val end = (if (times.end < times.start) date.plusDays(1) else date).atTime(times.end)
                        if (end <= start || zone.rules.getValidOffsets(start).size != 1 || zone.rules.getValidOffsets(end).size != 1) {
                            pw(cell.ref, "AMBIGUOUS_LOCAL_TIME", dateHeader.first); invalid = true; continue
                        }
                        val duration = Duration.between(start.atZone(zone).toInstant(), end.atZone(zone).toInstant()).toMinutes()
                        val pause = config.unpaidBreakByCode[code]
                        if (pause != null && pause >= duration) { pw(cell.ref, "INVALID_BREAK", dateHeader.first); invalid = true; continue }
                        if (pause == null) pw(cell.ref, "BREAK_UNCONFIRMED", dateHeader.first)
                        val id = hash(listOf(config.sourceId, config.personKey, date.toString(), start.toString(), end.toString()).joinToString("\u0000"))
                        pending += Shift(config.sourceId, config.personKey, date, start, end, duration, pause, pause?.let { duration - it },
                            if (pause == null) "BREAK_UNCONFIRMED" else "EXPLICIT_POLICY",
                            listOf(Evidence(sheet.ordinal, cell.ref, dateHeader.second, l.ref,
                                if (confirmed == null) TimeBasis.SOURCE_LEGEND else TimeBasis.USER_CONFIRMED)), id)
                    }
                    if (pending.sortedBy { it.startLocalDateTime }.zipWithNext().any { (a, b) -> a.endLocalDateTime > b.startLocalDateTime }) {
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
