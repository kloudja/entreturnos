package escala

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.Locale
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/**
 * Bounded, pure-Kotlin deterministic parser for vector SISQUAL Workforce Management PDF rosters
 * (such as IPO Lisboa and SNS hospital 4-week rolling schedules).
 *
 * - Extracts native PDF text streams (`BT`..`ET`, `cm`, `Tm`, `Td`, `TD`, `T*`, `rg`, `Tj`/`TJ`)
 *   with exact `(x, y)` layout coordinates and text color (detecting green `PF` swaps).
 * - Never performs OCR or external network calls; scanned image-only PDFs fail closed with
 *   `PDF_REQUIRES_VISUAL_IMPORT`.
 */
class SisqualPdfParser {
    companion object {
        private const val MAX_PDF_BYTES = 16 * 1024 * 1024
        private const val MAX_STREAM_BYTES = 8 * 1024 * 1024
        private const val MAX_PAGES = 32

        private val PERIOD_REGEX = Regex(
            "(\\d{1,2})\\s+de\\s+(${ptMonths.joinToString("|")})\\s+de\\s+(\\d{4})\\s*[-–]\\s*" +
                "(\\d{1,2})\\s+de\\s+(${ptMonths.joinToString("|")})\\s+de\\s+(\\d{4})",
            RegexOption.IGNORE_CASE,
        )
        private val WEEKDAYS = setOf("dom", "seg", "ter", "qua", "qui", "sex", "sáb", "sab")
        private val DAY_CELL_REGEX = Regex("^(\\d{1,2})(?:-(jan|fev|mar|abr|mai|jun|jul|ago|set|out|nov|dez))?$", RegexOption.IGNORE_CASE)
        private val EMPLOYEE_ID_REGEX = Regex("^\\d{4,8}$")
        private val LEGEND_DESC_TIME_REGEX = Regex(
            "\\((\\d{1,2}):(\\d{2})\\s*[-–]\\s*(\\d{1,2}):(\\d{2})\\)(?:\\s*[-–]\\s*(\\d+)\\s*h(?:\\s*(\\d+)\\s*m)?)?",
            RegexOption.IGNORE_CASE,
        )
        private val TRAINING_HOURS_REGEX = Regex("^\\d{1,2}h$", RegexOption.IGNORE_CASE)
        private val FOOTER_LABELS = setOf("manhã", "manha", "tarde", "noite")
    }

    private data class PositionedText(
        val page: Int,
        val x: Double,
        val y: Double,
        val text: String,
        val rgb: Triple<Double, Double, Double>,
    ) {
        val isGreen: Boolean get() = rgb.second > 0.7 && rgb.first < 0.3 && rgb.third < 0.3
    }

    private data class Matrix(
        val a: Double = 1.0,
        val b: Double = 0.0,
        val c: Double = 0.0,
        val d: Double = 1.0,
        val e: Double = 0.0,
        val f: Double = 0.0,
    ) {
        fun multiply(other: Matrix): Matrix = Matrix(
            a = a * other.a + b * other.c,
            b = a * other.b + b * other.d,
            c = c * other.a + d * other.c,
            d = c * other.b + d * other.d,
            e = e * other.a + f * other.c + other.e,
            f = e * other.b + f * other.d + other.f,
        )

        fun transformPoint(x: Double, y: Double): Pair<Double, Double> =
            (a * x + c * y + e) to (b * x + d * y + f)
    }

    private data class ParsedLegendEntry(
        val code: String,
        val kind: CodeKind,
        val start: LocalTime?,
        val end: LocalTime?,
        val unpaidBreakMinutes: Int?,
        val page: Int,
        val rawLabel: String,
    )

    fun parse(
        path: Path,
        config: SourceConfig,
        includeLeadingContextDay: Boolean = false,
    ): ParseResult {
        require(config.defaultUnpaidBreakMinutes == null || config.defaultUnpaidBreakMinutes >= 0)
        val bytes = try {
            val size = Files.size(path)
            if (size <= 0 || size > MAX_PDF_BYTES) {
                return ParseResult(emptyList(), listOf(ParseWarning(config.sourceId, null, null, "UNREADABLE_PDF", config.personKey)), 0, 0)
            }
            Files.readAllBytes(path)
        } catch (_: Exception) {
            return ParseResult(emptyList(), listOf(ParseWarning(config.sourceId, null, null, "UNREADABLE_PDF", config.personKey)), 0, 0)
        }
        return parseBytes(bytes, config, includeLeadingContextDay)
    }

    fun parseBytes(
        bytes: ByteArray,
        config: SourceConfig,
        includeLeadingContextDay: Boolean = false,
    ): ParseResult {
        require(config.sourceId.isNotBlank() && config.personKey.isNotBlank() && normalizeName(config.exactName).isNotEmpty())
        require('\u0000' !in config.sourceId && '\u0000' !in config.personKey)
        require(config.defaultUnpaidBreakMinutes == null || config.defaultUnpaidBreakMinutes >= 0)
        if (bytes.size < 8 || bytes.size > MAX_PDF_BYTES || !String(bytes, 0, 5, Charsets.ISO_8859_1).startsWith("%PDF-")) {
            return ParseResult(emptyList(), listOf(ParseWarning(config.sourceId, null, null, "UNREADABLE_PDF", config.personKey)), 0, 0)
        }
        val rawLatin1 = String(bytes, Charsets.ISO_8859_1)
        if (Regex("/Encrypt\\b").containsMatchIn(rawLatin1)) {
            return ParseResult(emptyList(), listOf(ParseWarning(config.sourceId, null, null, "UNREADABLE_PDF", config.personKey)), 0, 0)
        }

        val pageTokens = try {
            extractPageTokens(bytes, rawLatin1)
        } catch (_: Exception) {
            return ParseResult(emptyList(), listOf(ParseWarning(config.sourceId, null, null, "UNREADABLE_PDF", config.personKey)), 0, 0)
        }
        if (pageTokens.isEmpty()) {
            val hasImage = Regex("/Subtype\\s*/Image\\b").containsMatchIn(rawLatin1)
            val code = if (hasImage) "PDF_REQUIRES_VISUAL_IMPORT" else "UNREADABLE_PDF"
            return ParseResult(emptyList(), listOf(ParseWarning(config.sourceId, null, null, code, config.personKey)), 0, 0)
        }

        val allTokens = pageTokens.flatten()
        val warnings = mutableListOf<ParseWarning>()

        // 1. Parse period range from page headers (e.g. "24 de novembro de 2025 - 21 de dezembro de 2025")
        val headerBlob = pageTokens.first().take(20).joinToString(" ") { it.text }
        val periodMatch = PERIOD_REGEX.find(headerBlob)
        if (periodMatch == null) {
            warnings += ParseWarning(config.sourceId, 1, null, "MONTH_MISSING_OR_CONFLICT", config.personKey)
            return ParseResult(emptyList(), warnings, 0, pageTokens.size)
        }
        val periodStart = runCatching {
            LocalDate.of(
                periodMatch.groupValues[3].toInt(),
                ptMonths.indexOf(periodMatch.groupValues[2].lowercase(Locale.ROOT)) + 1,
                periodMatch.groupValues[1].toInt(),
            )
        }.getOrNull()
        val periodEnd = runCatching {
            LocalDate.of(
                periodMatch.groupValues[6].toInt(),
                ptMonths.indexOf(periodMatch.groupValues[5].lowercase(Locale.ROOT)) + 1,
                periodMatch.groupValues[4].toInt(),
            )
        }.getOrNull()
        if (periodStart == null || periodEnd == null || periodEnd < periodStart) {
            warnings += ParseWarning(config.sourceId, 1, null, "MONTH_MISSING_OR_CONFLICT", config.personKey)
            return ParseResult(emptyList(), warnings, 0, pageTokens.size)
        }

        // 2. Parse explicit legend entries across all pages (SISQUAL places them on Page 2 or bottom of Page 1)
        val parsedLegends = parseLegendEntries(pageTokens)

        // 3. Locate day columns on each schedule page
        val acceptedNames = buildSet {
            add(normalizeName(config.exactName))
            config.aliases.map(::normalizeName).filter { it.isNotEmpty() }.forEach(::add)
        }
        val acceptedFolded = acceptedNames.map(::foldAccents).toSet()
        val targetEmpId = config.employeeId?.trim()?.takeIf { it.isNotEmpty() }

        val normalizedBreaks = config.unpaidBreakByCode.entries.associate { CodeDictionary.normalizeCodeFolded(it.key) to it.value }
        val normalizedConfirmed = config.confirmedTimesByCode.entries.associate { CodeDictionary.normalizeCodeFolded(it.key) to it.value }

        val shifts = mutableListOf<Shift>()
        var matchedRows = 0

        data class EmpRow(val empId: String, val name: String, val y: Double, val tokens: List<PositionedText>)
        data class PageMatches(
            val pageNum: Int,
            val dayColumns: List<DayColumn>,
            val gridLeftX: Double,
            val gridRightX: Double,
            val matched: List<EmpRow>,
        )

        val collectedPages = mutableListOf<PageMatches>()
        for ((pageIdx, tokens) in pageTokens.withIndex()) {
            val pageNum = pageIdx + 1
            val dayColumns = detectDayColumns(tokens, periodStart, periodEnd)
            if (dayColumns.isEmpty()) continue

            // Verify full periodStart..periodEnd coverage so truncated grids never look like empty days.
            val coveredDates = dayColumns.map { it.date }.toSet()
            var dCursor: LocalDate = periodStart
            var missingDays = false
            while (!dCursor.isAfter(periodEnd)) {
                if (dCursor !in coveredDates) {
                    missingDays = true
                    break
                }
                dCursor = dCursor.plusDays(1)
            }
            if (missingDays) {
                warnings += ParseWarning(config.sourceId, pageNum, null, "MISSING_DAYS", config.personKey, YearMonth.from(periodStart))
            }

            val firstDayX = dayColumns.first().xCenter
            val lastDayX = dayColumns.last().xCenter
            val colStep = if (dayColumns.size >= 2) (lastDayX - firstDayX) / (dayColumns.size - 1) else 16.0
            val gridLeftX = firstDayX - colStep * 0.55
            val gridRightX = lastDayX + colStep * 0.55
            val headerBottomY = dayColumns.maxOf { it.yBottom }

            val bodyTokens = tokens.filter { it.y > headerBottomY + 1.0 }
            val rows = clusterRowsByY(bodyTokens, tolerance = 4.5)

            val employeeRows = mutableListOf<EmpRow>()
            for (rowTokens in rows) {
                val leftTokens = rowTokens.filter { it.x < gridLeftX }.sortedBy { it.x }
                if (leftTokens.isEmpty()) continue
                if (leftTokens.any { normalizeName(it.text) in FOOTER_LABELS }) continue
                val idToken = leftTokens.firstOrNull { EMPLOYEE_ID_REGEX.matches(it.text.trim()) } ?: continue
                val nameTokens = leftTokens.filter { it !== idToken && it.x > idToken.x }
                val rawName = nameTokens.joinToString(" ") { it.text.trim() }.trim()
                if (rawName.isBlank()) continue
                employeeRows += EmpRow(idToken.text.trim(), rawName, rowTokens.map { it.y }.average(), rowTokens)
            }

            val matched = if (targetEmpId != null) {
                employeeRows.filter { it.empId == targetEmpId }
            } else {
                employeeRows.filter { normalizeName(it.name) in acceptedNames }
            }
            if (matched.isEmpty() && targetEmpId == null && employeeRows.any { foldAccents(it.name) in acceptedFolded }) {
                warnings += ParseWarning(config.sourceId, pageNum, null, "POSSIBLE_ACCENT_OR_ALIAS_MATCH", config.personKey, YearMonth.from(periodStart))
            }
            collectedPages += PageMatches(pageNum, dayColumns, gridLeftX, gridRightX, matched)
        }

        // Document-wide homonym check: if 2+ distinct employee IDs match across ANY pages without employeeId, abort safely.
        val allMatchedEmpIds = collectedPages.flatMap { p -> p.matched.map { it.empId } }.distinct()
        if (allMatchedEmpIds.size > 1) {
            warnings += ParseWarning(config.sourceId, null, null, "AMBIGUOUS_PERSON_MATCH", config.personKey, YearMonth.from(periodStart))
            return ParseResult(emptyList(), warnings.distinct(), 0, pageTokens.size)
        }

        for (pageData in collectedPages) {
            val pageNum = pageData.pageNum
            val dayColumns = pageData.dayColumns
            for (emp in pageData.matched) {
                matchedRows++
                val gridTokens = emp.tokens.filter { it.x in pageData.gridLeftX..pageData.gridRightX }
                val byColIndex = gridTokens.groupBy { tok ->
                    dayColumns.indices.minByOrNull { idx -> abs(tok.x - dayColumns[idx].xCenter) }!!
                }
                for ((colIdx, cellTokens) in byColIndex.toSortedMap()) {
                    val col = dayColumns[colIdx]
                    val date = col.date
                    if (date > periodEnd) continue
                    if (!includeLeadingContextDay && date < periodStart) continue
                    val sortedCellTokens = cellTokens.sortedBy { it.x }
                    val cellRef = "P${pageNum}:${emp.empId}:${date}"
                    val headerRef = "P${pageNum}:${col.label}"
                    val hasGreenSwap = sortedCellTokens.any { it.isGreen }

                    val resolved = interpretSisqualCell(
                        tokens = sortedCellTokens.map { it.text.trim() }.filter { it.isNotEmpty() },
                        hasGreenSwap = hasGreenSwap,
                        legends = parsedLegends,
                        dictionary = config.dictionary,
                        confirmedTimes = normalizedConfirmed,
                        unpaidBreaks = normalizedBreaks,
                        defaultUnpaidBreakMinutes = config.defaultUnpaidBreakMinutes,
                        allowCombined = config.allowCombinedCodes,
                    )
                    if (resolved.nonWorkingOnly) continue
                    if (resolved.unknown || resolved.parts.isEmpty()) {
                        warnings += ParseWarning(config.sourceId, pageNum, cellRef, "UNKNOWN_OR_AMBIGUOUS_CODE", config.personKey, YearMonth.from(date), date)
                        continue
                    }

                    // Build shifts for cell parts; merge handover-overlapping same-unit parts (e.g. M1T1) per stakeholder rule.
                    val built = mutableListOf<Shift>()
                    var invalid = false
                    for (part in resolved.parts) {
                        val start = date.atTime(part.start)
                        val end = (if (part.end < part.start) date.plusDays(1) else date).atTime(part.end)
                        if (end <= start || lisbonZone.rules.getValidOffsets(start).size != 1 || lisbonZone.rules.getValidOffsets(end).size != 1) {
                            warnings += ParseWarning(config.sourceId, pageNum, cellRef, "AMBIGUOUS_LOCAL_TIME", config.personKey, YearMonth.from(date), date)
                            invalid = true
                            continue
                        }
                        val duration = Duration.between(start.atZone(lisbonZone).toInstant(), end.atZone(lisbonZone).toInstant()).toMinutes()
                        val pause = part.unpaidBreakMinutes
                        if (pause != null && pause >= duration) {
                            warnings += ParseWarning(config.sourceId, pageNum, cellRef, "INVALID_BREAK", config.personKey, YearMonth.from(date), date)
                            invalid = true
                            continue
                        }
                        if (pause == null) {
                            warnings += ParseWarning(config.sourceId, pageNum, cellRef, "BREAK_UNCONFIRMED", config.personKey, YearMonth.from(date), date)
                        }
                        if (part.overrideWarning) {
                            warnings += ParseWarning(config.sourceId, pageNum, cellRef, "CONFIRMED_TIME_OVERRIDE", config.personKey, YearMonth.from(date), date)
                        }
                        val id = sha256Hex(listOf(config.sourceId, config.personKey, date.toString(), start.toString(), end.toString()).joinToString("\u0000"))
                        built += Shift(
                            sourceId = config.sourceId,
                            personKey = config.personKey,
                            localDate = date,
                            startLocalDateTime = start,
                            endLocalDateTime = end,
                            elapsedMinutes = duration,
                            unpaidBreakMinutes = pause,
                            workedMinutes = pause?.let { duration - it },
                            confidence = if (pause == null) "BREAK_UNCONFIRMED" else "EXPLICIT_POLICY",
                            sourceEvidence = listOf(Evidence(pageNum, cellRef, headerRef, part.legendRef, part.timeBasis, null, resolved.modifiers)),
                            stableId = id,
                        )
                    }
                    if (invalid) continue

                    val mergedShifts = mergeHandoverOverlaps(
                        built.sortedBy { it.startLocalDateTime },
                        config.dictionary.mergeHandoverOverlapMinutes,
                        config.sourceId,
                        config.personKey,
                    )
                    if (mergedShifts == null) {
                        warnings += ParseWarning(config.sourceId, pageNum, cellRef, "OVERLAPPING_COMBINATION", config.personKey, YearMonth.from(date), date)
                        continue
                    }
                    shifts += mergedShifts
                }
            }
        }

        if (matchedRows == 0) {
            warnings += ParseWarning(config.sourceId, null, null, "PERSON_NOT_FOUND_IN_SOURCE", config.personKey, YearMonth.from(periodStart))
        }
        val combined = aggregate(shifts)
        return ParseResult(combined.shifts, (warnings + combined.warnings).distinct(), matchedRows, pageTokens.size)
    }

    private data class ResolvedPart(
        val code: String,
        val start: LocalTime,
        val end: LocalTime,
        val unpaidBreakMinutes: Int?,
        val legendRef: String,
        val timeBasis: TimeBasis,
        val overrideWarning: Boolean,
    )

    private data class CellInterpretation(
        val parts: List<ResolvedPart> = emptyList(),
        val modifiers: List<String> = emptyList(),
        val nonWorkingOnly: Boolean = false,
        val unknown: Boolean = false,
    )

    private fun interpretSisqualCell(
        tokens: List<String>,
        hasGreenSwap: Boolean,
        legends: Map<String, ParsedLegendEntry>,
        dictionary: CodeDictionary,
        confirmedTimes: Map<String, ConfirmedTimes>,
        unpaidBreaks: Map<String, Int>,
        defaultUnpaidBreakMinutes: Int?,
        allowCombined: Boolean,
    ): CellInterpretation {
        if (tokens.isEmpty()) return CellInterpretation(nonWorkingOnly = true)
        val modifiers = mutableListOf<String>()
        if (hasGreenSwap) modifiers += "PF"

        val workingCandidates = mutableListOf<String>()
        var sawNonWorking = false

        for (rawTok in tokens) {
            val cleaned = CodeDictionary.normalizeCodeExact(rawTok)
            val folded = CodeDictionary.normalizeCodeFolded(cleaned)
            if (dictionary.ignoreNumericHourTrainingBadge && TRAINING_HOURS_REGEX.matches(cleaned)) {
                modifiers += "Formação $cleaned"
                continue
            }
            val leg = legends[folded]
            val dict = dictionary.resolve(cleaned)
            when {
                leg?.kind == CodeKind.MODIFIER || dict?.kind == CodeKind.MODIFIER -> modifiers += cleaned
                leg?.kind == CodeKind.NON_WORKING || dict?.kind == CodeKind.NON_WORKING -> sawNonWorking = true
                leg?.kind == CodeKind.WORKING || dict?.kind == CodeKind.WORKING || folded in confirmedTimes -> workingCandidates += cleaned
                else -> {
                    // Attempt compound split for SISQUAL concatenated cells like "M1Reab", "M1T1", "M18h"
                    val pieces = splitCompoundSisqualToken(cleaned, legends, dictionary, confirmedTimes)
                    if (pieces == null) return CellInterpretation(unknown = true)
                    for (piece in pieces) {
                        val pFold = CodeDictionary.normalizeCodeFolded(piece)
                        if (dictionary.ignoreNumericHourTrainingBadge && TRAINING_HOURS_REGEX.matches(piece)) {
                            modifiers += "Formação $piece"
                        } else if (legends[pFold]?.kind == CodeKind.MODIFIER || dictionary.resolve(piece)?.kind == CodeKind.MODIFIER) {
                            modifiers += piece
                        } else {
                            workingCandidates += piece
                        }
                    }
                }
            }
        }

        if (workingCandidates.isEmpty()) {
            return if (sawNonWorking) CellInterpretation(nonWorkingOnly = true) else CellInterpretation(unknown = true)
        }
        if (workingCandidates.size > 1 && !allowCombined) {
            return CellInterpretation(unknown = true)
        }

        val parts = mutableListOf<ResolvedPart>()
        for (code in workingCandidates) {
            val folded = CodeDictionary.normalizeCodeFolded(code)
            val leg = legends[folded]
            val dict = dictionary.resolve(code)
            val override = confirmedTimes[folded]
            val start: LocalTime
            val end: LocalTime
            val legendRef: String
            val basis: TimeBasis
            var overrideWarn = false
            when {
                leg != null && leg.start != null && leg.end != null -> {
                    start = override?.start ?: leg.start
                    end = override?.end ?: leg.end
                    overrideWarn = override != null && (override.start != leg.start || override.end != leg.end)
                    legendRef = "P${leg.page}:LEGEND:${leg.code}"
                    basis = if (override == null) TimeBasis.SOURCE_LEGEND else TimeBasis.USER_CONFIRMED
                }
                override != null -> {
                    start = override.start
                    end = override.end
                    legendRef = "USER_CONFIRMED:$code"
                    basis = TimeBasis.USER_CONFIRMED
                }
                dict != null && dict.hasConfirmedTimes -> {
                    start = dict.start!!
                    end = dict.end!!
                    legendRef = "PRESET:${dict.code}"
                    basis = TimeBasis.PRESET_DICTIONARY
                }
                else -> return CellInterpretation(unknown = true)
            }
            val pause = unpaidBreaks[folded] ?: leg?.unpaidBreakMinutes ?: dict?.unpaidBreakMinutes ?: defaultUnpaidBreakMinutes
            parts += ResolvedPart(code, start, end, pause, legendRef, basis, overrideWarn)
        }
        return CellInterpretation(parts = parts, modifiers = modifiers.distinct())
    }

    private fun splitCompoundSisqualToken(
        token: String,
        legends: Map<String, ParsedLegendEntry>,
        dictionary: CodeDictionary,
        confirmedTimes: Map<String, ConfirmedTimes>,
    ): List<String>? {
        val knownParts = buildSet {
            legends.values.filter { it.kind == CodeKind.WORKING || it.kind == CodeKind.MODIFIER }.forEach { add(it.code) }
            dictionary.entries.filter { it.kind == CodeKind.WORKING || it.kind == CodeKind.MODIFIER }.forEach { add(it.code) }
            confirmedTimes.keys.forEach { add(it) }
        }.sortedByDescending { it.length }

        // Greedy memoized decomposition so "M1T1" -> ["M1", "T1"], "M1Reab" -> ["M1", "Reab"], "M18h" -> ["M1", "8h"]
        val memo = mutableMapOf<Int, List<String>?>()
        fun dfs(pos: Int): List<String>? {
            if (pos == token.length) return emptyList()
            if (pos in memo) return memo[pos]
            val rest = token.substring(pos)
            if (dictionary.ignoreNumericHourTrainingBadge && TRAINING_HOURS_REGEX.matches(rest)) {
                memo[pos] = listOf(rest)
                return memo[pos]
            }
            for (cand in knownParts) {
                if (rest.length >= cand.length && rest.substring(0, cand.length).equals(cand, ignoreCase = true)) {
                    val tail = dfs(pos + cand.length)
                    if (tail != null) {
                        val result = listOf(rest.substring(0, cand.length)) + tail
                        memo[pos] = result
                        return result
                    }
                }
            }
            memo[pos] = null
            return null
        }
        val result = dfs(0)
        return result?.takeIf { it.size >= 2 }
    }

    private fun mergeHandoverOverlaps(
        sorted: List<Shift>,
        maxHandoverMinutes: Int,
        sourceId: String,
        personKey: String,
    ): List<Shift>? {
        if (sorted.size <= 1) return sorted
        val merged = mutableListOf(sorted.first())
        for (i in 1 until sorted.size) {
            val prev = merged.last()
            val cur = sorted[i]
            if (cur.startLocalDateTime >= prev.endLocalDateTime) {
                merged += cur
                continue
            }
            val overlap = Duration.between(
                cur.startLocalDateTime.atZone(lisbonZone).toInstant(),
                prev.endLocalDateTime.atZone(lisbonZone).toInstant(),
            ).toMinutes()
            if (maxHandoverMinutes <= 0 || overlap > maxHandoverMinutes) return null
            // Merge contiguous same-unit double shift (e.g. M1 + T1 -> 08:00-23:00 continuous).
            val combinedEnd = maxOf(prev.endLocalDateTime, cur.endLocalDateTime)
            val totalElapsed = Duration.between(
                prev.startLocalDateTime.atZone(lisbonZone).toInstant(),
                combinedEnd.atZone(lisbonZone).toInstant(),
            ).toMinutes()
            val combinedBreak = if (prev.unpaidBreakMinutes != null && cur.unpaidBreakMinutes != null) {
                prev.unpaidBreakMinutes + cur.unpaidBreakMinutes
            } else null
            val id = sha256Hex(listOf(sourceId, personKey, prev.localDate.toString(), prev.startLocalDateTime.toString(), combinedEnd.toString()).joinToString("\u0000"))
            merged[merged.lastIndex] = prev.copy(
                endLocalDateTime = combinedEnd,
                elapsedMinutes = totalElapsed,
                unpaidBreakMinutes = combinedBreak,
                workedMinutes = combinedBreak?.let { totalElapsed - it },
                confidence = if (combinedBreak == null) "BREAK_UNCONFIRMED" else "EXPLICIT_POLICY",
                sourceEvidence = (prev.sourceEvidence + cur.sourceEvidence).distinct(),
                stableId = id,
            )
        }
        return merged
    }

    private data class DayColumn(val xCenter: Double, val yBottom: Double, val date: LocalDate, val label: String)

    private fun detectDayColumns(tokens: List<PositionedText>, periodStart: LocalDate, periodEnd: LocalDate): List<DayColumn> {
        val weekdayTokens = tokens.filter { normalizeName(it.text) in WEEKDAYS }
        if (weekdayTokens.size < 7) return emptyList()
        // Pick the Y band with the highest concentration of weekday labels (the table header row).
        val headerBandY = weekdayTokens.groupBy { (it.y / 5.0).toInt() }.maxByOrNull { it.value.size }?.value?.map { it.y }?.average()
            ?: return emptyList()
        val headerWeekdays = weekdayTokens.filter { abs(it.y - headerBandY) <= 5.0 }.sortedBy { it.x }
        if (headerWeekdays.size < 7) return emptyList()

        // Find day-number tokens immediately below the weekday row (within 18 pt below headerBandY).
        val numberTokens = tokens.filter {
            it.y > headerBandY + 1.0 && it.y <= headerBandY + 20.0 && DAY_CELL_REGEX.matches(it.text.trim())
        }
        if (numberTokens.size < 7) return emptyList()

        val matchedCols = headerWeekdays.mapNotNull { wd ->
            val num = numberTokens.minByOrNull { abs(it.x - wd.x) }?.takeIf { abs(it.x - wd.x) <= 10.0 }
                ?: return@mapNotNull null
            Triple((wd.x + num.x) / 2.0, num.y, num.text.trim())
        }
        if (matchedCols.size < 7) return emptyList()

        // Resolve exact dates sequentially: SISQUAL tables start either on periodStart or periodStart.minusDays(1) (leading Sunday).
        val firstDayNum = DAY_CELL_REGEX.matchEntire(matchedCols.first().third)?.groupValues?.get(1)?.toIntOrNull() ?: return emptyList()
        val startDate = when {
            periodStart.minusDays(1).dayOfMonth == firstDayNum -> periodStart.minusDays(1)
            periodStart.dayOfMonth == firstDayNum -> periodStart
            else -> return emptyList()
        }
        val columns = mutableListOf<DayColumn>()
        var current = startDate
        for ((x, y, rawLabel) in matchedCols) {
            val m = DAY_CELL_REGEX.matchEntire(rawLabel) ?: return emptyList()
            val expectedDay = m.groupValues[1].toInt()
            val expectedMonthAbbrev = m.groupValues[2].lowercase(Locale.ROOT)
            if (current.dayOfMonth != expectedDay) return emptyList()
            if (expectedMonthAbbrev.isNotEmpty() && ptMonthAbbrevs[expectedMonthAbbrev] != current.monthValue) return emptyList()
            if (current > periodEnd.plusDays(1)) break
            columns += DayColumn(x, y, current, rawLabel)
            current = current.plusDays(1)
        }
        return columns
    }

    private fun parseLegendEntries(pageTokens: List<List<PositionedText>>): Map<String, ParsedLegendEntry> {
        val entries = LinkedHashMap<String, ParsedLegendEntry>()
        for ((idx, tokens) in pageTokens.withIndex()) {
            val pageNum = idx + 1
            val rows = clusterRowsByY(tokens, tolerance = 4.0)
            for (row in rows) {
                val sorted = row.sortedBy { it.x }
                var i = 0
                while (i + 1 < sorted.size) {
                    val codeTok = sorted[i]
                    val descTok = sorted[i + 1]
                    val codeText = codeTok.text.trim()
                    val descText = descTok.text.trim()
                    val timeMatch = LEGEND_DESC_TIME_REGEX.find(descText)
                    if (timeMatch != null && codeText.length in 1..20 && !codeText.contains(' ')) {
                        val start = runCatching { LocalTime.of(timeMatch.groupValues[1].toInt(), timeMatch.groupValues[2].toInt()) }.getOrNull()
                        val end = runCatching { LocalTime.of(timeMatch.groupValues[3].toInt(), timeMatch.groupValues[4].toInt()) }.getOrNull()
                        if (start != null && end != null && start != end) {
                            val elapsed = Duration.between(
                                LocalDate.of(2032, 1, 1).atTime(start),
                                (if (end < start) LocalDate.of(2032, 1, 2) else LocalDate.of(2032, 1, 1)).atTime(end),
                            ).toMinutes()
                            val statedHours = timeMatch.groupValues[5].toIntOrNull()
                            val statedMins = timeMatch.groupValues[6].toIntOrNull() ?: 0
                            val breakMins = if (statedHours != null) {
                                val stated = statedHours * 60 + statedMins
                                if (stated in 1..elapsed) (elapsed - stated).toInt() else null
                            } else null
                            val baseCode = codeText.substringBefore('(').trim()
                            for (keyCode in listOf(codeText, baseCode).distinct().filter { it.isNotEmpty() }) {
                                val folded = CodeDictionary.normalizeCodeFolded(keyCode)
                                entries.putIfAbsent(folded, ParsedLegendEntry(keyCode, CodeKind.WORKING, start, end, breakMins, pageNum, descText))
                            }
                        }
                        i += 2
                        continue
                    }
                    // Also recognize explicit SISQUAL non-working / modifier legend descriptions on legend pages
                    if (codeText.length in 1..12 && !codeText.contains(' ') && descText.length >= 4 && descTok.x - codeTok.x < 120.0) {
                        val descLow = normalizeName(descText)
                        val kind = when {
                            descLow.contains("descanso") || descLow.contains("folga") || descLow.contains("férias") ||
                                descLow.contains("ferias") || descLow.contains("maternidade") || descLow.contains("gravidez") ||
                                descLow.contains("sindical") || descLow.contains("doença") || descLow.contains("doenca") ||
                                descLow.contains("compensação") || descLow.contains("compensacao") || descLow.contains("tolerância") ||
                                descLow.contains("tolerancia") || descLow.contains("não definida") || descLow.contains("nao definida") -> CodeKind.NON_WORKING
                            descLow.contains("reabilitação") || descLow.contains("reabilitacao") || descLow.contains("troca a pedido") -> CodeKind.MODIFIER
                            else -> null
                        }
                        if (kind != null) {
                            val folded = CodeDictionary.normalizeCodeFolded(codeText)
                            entries.putIfAbsent(folded, ParsedLegendEntry(codeText, kind, null, null, null, pageNum, descText))
                            i += 2
                            continue
                        }
                    }
                    i++
                }
            }
        }
        return entries
    }

    private fun clusterRowsByY(tokens: List<PositionedText>, tolerance: Double): List<List<PositionedText>> {
        val sorted = tokens.sortedWith(compareBy<PositionedText> { it.y }.thenBy { it.x })
        val rows = mutableListOf<MutableList<PositionedText>>()
        for (tok in sorted) {
            val last = rows.lastOrNull()
            if (last != null && abs(tok.y - last.first().y) <= tolerance) {
                last += tok
            } else {
                rows += mutableListOf(tok)
            }
        }
        return rows
    }

    private fun extractPageTokens(bytes: ByteArray, rawLatin1: String): List<List<PositionedText>> {
        // Parse indirect stream objects in order, handling both uncompressed and FlateDecode streams.
        val objHeaderRegex = Regex("(\\d+)\\s+\\d+\\s+obj\\b")
        val matches = objHeaderRegex.findAll(rawLatin1).toList()
        val streams = mutableListOf<ByteArray>()

        for (match in matches) {
            val startIdx = match.range.last + 1
            val endObjIdx = rawLatin1.indexOf("endobj", startIdx)
            if (endObjIdx < 0) continue
            val objBody = rawLatin1.substring(startIdx, endObjIdx)
            val streamKw = Regex("\\bstream\\r?\\n").find(objBody) ?: continue
            val endStreamIdx = objBody.indexOf("endstream", streamKw.range.last + 1)
            if (endStreamIdx < 0) continue
            val dictHeader = objBody.substring(0, streamKw.range.first)
            if (dictHeader.contains("/Subtype") && dictHeader.contains("/Image")) continue

            val absStreamStart = startIdx + streamKw.range.last + 1
            var absStreamEnd = startIdx + endStreamIdx
            if (absStreamEnd > absStreamStart && bytes[absStreamEnd - 1] == '\n'.code.toByte()) absStreamEnd--
            if (absStreamEnd > absStreamStart && bytes[absStreamEnd - 1] == '\r'.code.toByte()) absStreamEnd--
            if (absStreamEnd <= absStreamStart) continue

            val rawStream = bytes.copyOfRange(absStreamStart, absStreamEnd)
            val decoded = if (dictHeader.contains("/FlateDecode")) {
                inflateBounded(rawStream)
            } else {
                require(rawStream.size <= MAX_STREAM_BYTES) { "PDF_STREAM_LIMIT" }
                rawStream
            }
            val textCheck = String(decoded, Charsets.ISO_8859_1)
            if (Regex("\\bBT\\b").containsMatchIn(textCheck) && Regex("\\b(?:Tj|TJ)\\b").containsMatchIn(textCheck)) {
                streams += decoded
                require(streams.size <= MAX_PAGES) { "PDF_PAGE_LIMIT" }
            }
        }

        return streams.mapIndexed { idx, streamBytes ->
            interpretContentStream(idx + 1, String(streamBytes, Charsets.ISO_8859_1))
        }.filter { it.isNotEmpty() }
    }

    private fun inflateBounded(compressed: ByteArray): ByteArray {
        InflaterInputStream(ByteArrayInputStream(compressed)).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(out.size() + n <= MAX_STREAM_BYTES) { "PDF_STREAM_LIMIT" }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun interpretContentStream(page: Int, content: String): List<PositionedText> {
        val result = mutableListOf<PositionedText>()
        val ctmStack = ArrayDeque<Matrix>()
        var ctm = Matrix()
        var tm = Matrix()
        var tlm = Matrix()
        var leading = 0.0
        var inText = false
        var rgb = Triple(0.0, 0.0, 0.0)
        val operands = mutableListOf<Any>()

        var i = 0
        val n = content.length
        while (i < n) {
            val ch = content[i]
            when {
                ch.isWhitespace() -> i++
                ch == '%' -> {
                    while (i < n && content[i] != '\n' && content[i] != '\r') i++
                }
                ch == '(' -> {
                    val (str, nextIdx) = readPdfLiteralString(content, i)
                    operands += str
                    i = nextIdx
                }
                ch == '<' -> {
                    if (i + 1 < n && content[i + 1] == '<') {
                        // Skip inline dict
                        var depth = 1; i += 2
                        while (i + 1 < n && depth > 0) {
                            if (content[i] == '<' && content[i + 1] == '<') { depth++; i += 2 }
                            else if (content[i] == '>' && content[i + 1] == '>') { depth--; i += 2 }
                            else i++
                        }
                    } else {
                        val close = content.indexOf('>', i + 1)
                        if (close < 0) break
                        operands += decodePdfHexString(content.substring(i + 1, close))
                        i = close + 1
                    }
                }
                ch == '[' -> {
                    val arr = mutableListOf<Any>()
                    i++
                    while (i < n && content[i] != ']') {
                        val c = content[i]
                        when {
                            c.isWhitespace() -> i++
                            c == '(' -> {
                                val (str, nextIdx) = readPdfLiteralString(content, i)
                                arr += str
                                i = nextIdx
                            }
                            c == '<' -> {
                                val close = content.indexOf('>', i + 1)
                                if (close < 0) { i = n; break }
                                arr += decodePdfHexString(content.substring(i + 1, close))
                                i = close + 1
                            }
                            else -> {
                                val start = i
                                while (i < n && !content[i].isWhitespace() && content[i] != ']' && content[i] != '(' && content[i] != '<') i++
                                content.substring(start, i).toDoubleOrNull()?.let { arr += it }
                            }
                        }
                    }
                    if (i < n && content[i] == ']') i++
                    operands.add(arr)
                }
                ch == '/' -> {
                    val start = i; i++
                    while (i < n && !content[i].isWhitespace() && content[i] !in "()<>[]{}/%") i++
                    operands += content.substring(start, i)
                }
                else -> {
                    val start = i
                    while (i < n && !content[i].isWhitespace() && content[i] !in "()<>[]{}/%") i++
                    val tok = content.substring(start, i)
                    val num = tok.toDoubleOrNull()
                    if (num != null) {
                        operands += num
                    } else {
                        when (tok) {
                            "q" -> ctmStack.addLast(ctm)
                            "Q" -> if (ctmStack.isNotEmpty()) ctm = ctmStack.removeLast()
                            "cm" -> if (operands.size >= 6) {
                                val vals = operands.takeLast(6).mapNotNull { it as? Double }
                                if (vals.size == 6) {
                                    ctm = Matrix(vals[0], vals[1], vals[2], vals[3], vals[4], vals[5]).multiply(ctm)
                                }
                            }
                            "rg" -> if (operands.size >= 3) {
                                val vals = operands.takeLast(3).mapNotNull { it as? Double }
                                if (vals.size == 3) rgb = Triple(vals[0], vals[1], vals[2])
                            }
                            "g" -> if (operands.isNotEmpty()) {
                                (operands.last() as? Double)?.let { v -> rgb = Triple(v, v, v) }
                            }
                            "BT" -> { inText = true; tm = Matrix(); tlm = Matrix() }
                            "ET" -> { inText = false }
                            "TL" -> (operands.lastOrNull() as? Double)?.let { leading = it }
                            "Tm" -> if (inText && operands.size >= 6) {
                                val vals = operands.takeLast(6).mapNotNull { it as? Double }
                                if (vals.size == 6) {
                                    tm = Matrix(vals[0], vals[1], vals[2], vals[3], vals[4], vals[5])
                                    tlm = tm
                                }
                            }
                            "Td" -> if (inText && operands.size >= 2) {
                                val vals = operands.takeLast(2).mapNotNull { it as? Double }
                                if (vals.size == 2) {
                                    tlm = Matrix(1.0, 0.0, 0.0, 1.0, vals[0], vals[1]).multiply(tlm)
                                    tm = tlm
                                }
                            }
                            "TD" -> if (inText && operands.size >= 2) {
                                val vals = operands.takeLast(2).mapNotNull { it as? Double }
                                if (vals.size == 2) {
                                    leading = -vals[1]
                                    tlm = Matrix(1.0, 0.0, 0.0, 1.0, vals[0], vals[1]).multiply(tlm)
                                    tm = tlm
                                }
                            }
                            "T*" -> if (inText) {
                                tlm = Matrix(1.0, 0.0, 0.0, 1.0, 0.0, -leading).multiply(tlm)
                                tm = tlm
                            }
                            "Tj" -> if (inText) {
                                val s = operands.lastOrNull() as? String
                                if (!s.isNullOrBlank()) {
                                    val combined = tm.multiply(ctm)
                                    val (px, py) = combined.transformPoint(0.0, 0.0)
                                    // Convert standard PDF Y-up to visual top-down coordinates
                                    result += PositionedText(page, px, 842.0 - py, s, rgb)
                                }
                            }
                            "TJ" -> if (inText) {
                                val arr = operands.lastOrNull() as? List<*>
                                val joined = arr?.filterIsInstance<String>()?.joinToString("").orEmpty()
                                if (joined.isNotBlank()) {
                                    val combined = tm.multiply(ctm)
                                    val (px, py) = combined.transformPoint(0.0, 0.0)
                                    result += PositionedText(page, px, 842.0 - py, joined, rgb)
                                }
                            }
                        }
                        operands.clear()
                    }
                }
            }
        }
        return result
    }

    private fun readPdfLiteralString(src: String, start: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = start + 1
        var depth = 1
        val n = src.length
        while (i < n && depth > 0) {
            val c = src[i++]
            when (c) {
                '\\' -> if (i < n) {
                    val esc = src[i++]
                    when (esc) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        '(', ')', '\\' -> sb.append(esc)
                        '\r' -> if (i < n && src[i] == '\n') i++
                        '\n' -> Unit
                        in '0'..'7' -> {
                            var oct = (esc - '0')
                            repeat(2) {
                                if (i < n && src[i] in '0'..'7') {
                                    oct = oct * 8 + (src[i++] - '0')
                                }
                            }
                            sb.append(winAnsiChar(oct and 0xFF))
                        }
                        else -> sb.append(esc)
                    }
                }
                '(' -> { depth++; sb.append(c) }
                ')' -> { depth--; if (depth > 0) sb.append(c) }
                else -> sb.append(winAnsiChar(c.code and 0xFF))
            }
        }
        return sb.toString() to i
    }

    private fun decodePdfHexString(hex: String): String {
        val cleaned = hex.filter { !it.isWhitespace() }
        val padded = if (cleaned.length % 2 == 1) "${cleaned}0" else cleaned
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < padded.length) {
            val b = padded.substring(i, i + 2).toIntOrNull(16) ?: 0
            sb.append(winAnsiChar(b))
            i += 2
        }
        return sb.toString()
    }

    private fun winAnsiChar(byteVal: Int): Char = when (byteVal) {
        0x80 -> '\u20AC'; 0x82 -> '\u201A'; 0x83 -> '\u0192'; 0x84 -> '\u201E'; 0x85 -> '\u2026'
        0x86 -> '\u2020'; 0x87 -> '\u2021'; 0x88 -> '\u02C6'; 0x89 -> '\u2030'; 0x8A -> '\u0160'
        0x8B -> '\u2039'; 0x8C -> '\u0152'; 0x8E -> '\u017D'; 0x91 -> '\u2018'; 0x92 -> '\u2019'
        0x93 -> '\u201C'; 0x94 -> '\u201D'; 0x95 -> '\u2022'; 0x96 -> '\u2013'; 0x97 -> '\u2014'
        0x98 -> '\u02DC'; 0x99 -> '\u2122'; 0x9A -> '\u0161'; 0x9B -> '\u203A'; 0x9C -> '\u0153'
        0x9E -> '\u017E'; 0x9F -> '\u0178'
        else -> byteVal.toChar()
    }
}
