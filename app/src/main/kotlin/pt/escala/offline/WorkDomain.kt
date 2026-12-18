package pt.escala.offline

import escala.OperatingCalendarPolicy
import escala.PresetRegistry
import escala.Shift
import escala.normalizeName
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.*
import java.time.temporal.ChronoUnit
import java.util.Locale

val LISBON: ZoneId = ZoneId.of("Europe/Lisbon")
val RATE_BEGIN: LocalDate = LocalDate.of(1900, 1, 1)
data class RatePoint(val date: LocalDate, val cents: Long)
fun rateOn(points: List<RatePoint>, date: LocalDate): Long = points.filter { it.date <= date }.maxByOrNull { it.date }?.cents ?: 1600
fun changeRate(points: List<RatePoint>, cents: Long, from: LocalDate?): List<RatePoint> {
    require(cents in -1..999999 && (from == null || from >= RATE_BEGIN))
    return if (from == null) listOf(RatePoint(RATE_BEGIN, cents))
    else (points.filter { it.date < from } + RatePoint(from, cents)).sortedBy { it.date }
}

/** Extracts the 1-based slot index from IDs like "source-1", "source-3", "demo-2". */
fun sourceSlot(id: String): Int? = id.substringAfterLast('-').toIntOrNull()?.takeIf { it >= 1 }

data class PlacePreference(
    val enabled: Boolean = true,
    val name: String = "",
    val address: String = "",
    val mapsUrl: String = "",
    val palette: Int = 0,
    val rates: List<RatePoint>? = null,
    val googleAccount: String? = null,
    val googleColor: String? = null,
    val googleArgb: Int? = null,
    val exactName: String = "",
    val presetId: String? = null,
    val calendarPolicy: OperatingCalendarPolicy = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
    val unpaidBreakMinutes: Int? = null,
)
enum class Attendance { AUTO, DONE, MISSED }
data class ExtraPeriod(val start: LocalTime, val end: LocalTime) {
    val minutes: Long get() = ChronoUnit.MINUTES.between(start, end).let { if (it <= 0) it + 1440 else it }
    val text get() = "$start–$end (${hours(minutes)})"
}
data class ShiftEdit(val id: String, val group: String, val evidence: String, val stableId: String,
    val originalStart: LocalDateTime, val originalEnd: LocalDateTime, val attendance: Attendance = Attendance.AUTO,
    val extras: List<ExtraPeriod> = emptyList(), val note: String = "") {
    val extraMinutes get() = extras.sumOf { it.minutes }
    val meaningful get() = attendance!=Attendance.AUTO || extras.isNotEmpty() || note.isNotBlank()
}
data class PersonalState(val globalRates: List<RatePoint> = listOf(RatePoint(RATE_BEGIN, 1600)),
    val places: Map<Int, PlacePreference> = mapOf(1 to PlacePreference(palette = 0), 2 to PlacePreference(palette = 1)),
    val edits: List<ShiftEdit> = emptyList()) {
    fun place(id: String): PlacePreference {
        val slot = sourceSlot(id) ?: if (id.endsWith("1")) 1 else 2
        return places[slot] ?: PlacePreference(palette = (slot - 1).coerceAtLeast(0) % paletteNames.size)
    }
    fun rate(id: String, date: LocalDate): Long {
        val own = place(id).rates?.filter { it.date <= date }?.maxByOrNull { it.date }?.cents
        return if (own == null || own == -1L) rateOn(globalRates, date) else own
    }
    companion object {
        fun legacy(a: Long, b: Long) = PersonalState(places = mapOf(
            1 to PlacePreference(palette = 0, rates = if (a == 1600L) null else listOf(RatePoint(RATE_BEGIN, a))),
            2 to PlacePreference(palette = 1, rates = if (b == 1600L) null else listOf(RatePoint(RATE_BEGIN, b)))))
    }
}
fun Settings.configuration() = personal ?: PersonalState.legacy(rate1Cents, rate2Cents)
fun Settings.place(id: String) = configuration().place(id)
fun Settings.placeName(id: String): String {
    val preference = place(id)
    return preference.name.ifBlank { PresetRegistry.find(preference.presetId)?.displayName.orEmpty() }.ifBlank { label(id) }
}
fun Settings.rateAt(id: String, date: LocalDate) = configuration().rate(id, date)
fun Settings.enabled(id: String) = place(id).enabled
fun Settings.calendarPolicy(id: String): OperatingCalendarPolicy = place(id).calendarPolicy
fun Settings.placeSlots(): List<Int> = if (synthetic) listOf(1, 2) else (setOf(1, 2) + configuration().places.keys + namesBySlot.keys).filter { it >= 1 }.sorted()
fun Settings.sourceIds(): List<String> = placeSlots().map { if (synthetic) "demo-$it" else "source-$it" }
fun Settings.nameForSlot(slot: Int): String = when (slot) {
    1 -> name1.ifBlank { configuration().places[1]?.exactName.orEmpty() }
    2 -> name2.ifBlank { configuration().places[2]?.exactName.orEmpty() }
    else -> namesBySlot[slot]?.takeIf { it.isNotBlank() } ?: configuration().places[slot]?.exactName.orEmpty()
}
fun Settings.nameForSource(sourceId: String): String = nameForSlot(sourceSlot(sourceId) ?: if (sourceId.endsWith("1")) 1 else 2)

internal fun Settings.hasWorkplace(slot: Int, sourceLinks: List<String>): Boolean {
    val preference = place("source-$slot")
    return !sourceLinks.getOrNull(slot - 1).isNullOrBlank() ||
        nameForSlot(slot).isNotBlank() || preference.name.isNotBlank() || preference.presetId != null ||
        !preference.enabled || preference.address.isNotBlank() || preference.mapsUrl.isNotBlank() ||
        preference.rates != null || preference.googleAccount != null || preference.unpaidBreakMinutes != null
}

internal fun nextWorkplaceSlot(settings: Settings, sourceLinks: List<String>): Int? {
    if (!settings.hasWorkplace(1, sourceLinks)) return 1
    if (!settings.hasWorkplace(2, sourceLinks)) return 2
    val highestUsed = maxOf(
        2, sourceLinks.size,
        settings.configuration().places.keys.maxOrNull() ?: 2,
        settings.namesBySlot.keys.maxOrNull() ?: 2,
    )
    if (highestUsed < MAX_WORKPLACES) return highestUsed + 1
    return (3..MAX_WORKPLACES).firstOrNull { !settings.hasWorkplace(it, sourceLinks) }
}

private val nameDiacritics = Regex("\\p{InCombiningDiacriticalMarks}+")
private val nameSeparators = Regex("[\\s\\p{Z},.;:()]+")

internal fun foldTokens(value: String): List<String> = Normalizer.normalize(value, Normalizer.Form.NFD)
    .replace(nameDiacritics, "").lowercase(Locale.ROOT).split(nameSeparators).filter(String::isNotBlank)

internal fun suggestNames(entered: String, labels: List<String>): List<String> {
    val enteredTokens = foldTokens(entered)
    if (enteredTokens.isEmpty()) return emptyList()
    val normalized = normalizeName(entered)
    return labels.asSequence().filter { label ->
        val tokens = foldTokens(label)
        tokens.isNotEmpty() && normalizeName(label) != normalized &&
            (tokens.containsAll(enteredTokens) || enteredTokens.containsAll(tokens) ||
                (enteredTokens.size >= 2 && tokens.size >= 2 &&
                    enteredTokens.first() == tokens.first() && enteredTokens.last() == tokens.last()))
    }.distinctBy(::foldTokens).take(5).toList()
}
fun Settings.anyContinuousPlace(source: String? = null): Boolean {
    val ids = if (source != null) listOf(source) else sourceIds().filter(::enabled)
    return ids.any { calendarPolicy(it) == OperatingCalendarPolicy.CONTINUOUS_24_7 }
}

fun validMapsUrl(text: String): Boolean = text.isBlank() || runCatching {
    val uri = java.net.URI(text.trim())
    uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
        when (uri.host?.lowercase()) {
            "maps.app.goo.gl" -> uri.path.length > 1
            "goo.gl" -> uri.path.startsWith("/maps/")
            "google.com", "www.google.com", "google.pt", "www.google.pt" -> uri.path.startsWith("/maps")
            "maps.google.com", "maps.google.pt" -> true
            else -> false
        }
}.getOrDefault(false)

/** Gregorian Easter, national mandatory holidays only; no payroll premiums or inferred municipal closures. */
fun easter(year: Int): LocalDate {
    val a = year % 19; val b = year / 100; val c = year % 100; val d = b / 4; val e = b % 4
    val f = (b + 8) / 25; val g = (b - f + 1) / 3; val h = (19 * a + b - d - g + 15) % 30
    val i = c / 4; val k = c % 4; val l = (32 + 2 * e + 2 * i - h - k) % 7
    val m = (a + 11 * h + 22 * l) / 451; val n = h + l - 7 * m + 114
    return LocalDate.of(year, n / 31, n % 31 + 1)
}
private val holidaysCache=java.util.concurrent.ConcurrentHashMap<Int,Map<LocalDate,String>>()
fun nationalHolidays(year: Int): Map<LocalDate, String> = holidaysCache.computeIfAbsent(year) {
    val sunday = easter(year)
    mapOf(LocalDate.of(year,1,1) to "Ano Novo", sunday.minusDays(2) to "Sexta-feira Santa", sunday to "Páscoa",
        LocalDate.of(year,4,25) to "Dia da Liberdade", LocalDate.of(year,5,1) to "Dia do Trabalhador",
        sunday.plusDays(60) to "Corpo de Deus", LocalDate.of(year,6,10) to "Dia de Portugal",
        LocalDate.of(year,8,15) to "Assunção de Nossa Senhora", LocalDate.of(year,10,5) to "Implantação da República",
        LocalDate.of(year,11,1) to "Todos os Santos", LocalDate.of(year,12,1) to "Restauração da Independência",
        LocalDate.of(year,12,8) to "Imaculada Conceição", LocalDate.of(year,12,25) to "Natal")
}
fun holiday(date: LocalDate) = nationalHolidays(date.year)[date]
fun openDay(date: LocalDate) = date.dayOfWeek.value <= 5 && holiday(date) == null
fun openDay(date: LocalDate, policy: OperatingCalendarPolicy): Boolean = when (policy) {
    OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS -> openDay(date)
    OperatingCalendarPolicy.CONTINUOUS_24_7 -> true
}
fun businessDays(month: YearMonth) = (1..month.lengthOfMonth()).count { openDay(month.atDay(it)) }
fun sourceShifts(state: ScreenState): List<Shift> = state.snapshot?.shifts.orEmpty().filter {
    state.settings.enabled(it.sourceId) && openDay(it.localDate, state.settings.calendarPolicy(it.sourceId))
}
fun shiftGroup(shift: Shift, settings: Settings): String {
    val name = settings.nameForSource(shift.sourceId)
    return calendarHash(listOf(shift.sourceId, shift.personKey, normalizeName(name), shift.localDate).joinToString("\u0000"))
}
fun editSource(edit: ShiftEdit, settings: Settings): String? = settings.placeSlots().map {
    if (settings.synthetic) "demo-$it" else "source-$it"
}.firstOrNull { id ->
    val name = settings.nameForSource(id)
    edit.group == calendarHash(listOf(id, APP_PERSON_KEY, normalizeName(name), edit.originalStart.toLocalDate()).joinToString("\u0000"))
}
fun shiftEvidence(shift: Shift): String = shift.sourceEvidence.map { "${it.sheet}:${it.cell}:${it.header}:${it.legend}:${it.timeBasis}" }
    .distinct().sorted().let { if (it.isEmpty()) "" else calendarHash(it.joinToString("|")) }
data class EditResolution(val edit: ShiftEdit? = null, val review: Boolean = false, val candidates: List<ShiftEdit> = emptyList())
fun resolveEdit(shift: Shift, settings: Settings, shifts: List<Shift>): EditResolution {
    val saved = settings.configuration().edits
    if (saved.isEmpty()) return EditResolution()
    val group = shiftGroup(shift, settings)
    val edits = saved.filter { it.group == group && it.meaningful }
    val exact = edits.filter { it.stableId == shift.stableId }
    if (exact.size == 1) return EditResolution(exact.single())
    if (exact.size > 1) return EditResolution(review = true, candidates = exact)
    val evidence = shiftEvidence(shift)
    val peers = shifts.filter { it.sourceId == shift.sourceId && it.personKey == shift.personKey && it.localDate == shift.localDate }
    val matches = edits.filter { evidence.isNotEmpty() && it.evidence == evidence &&
        peers.count { p -> shiftEvidence(p) == evidence } == 1 && peers.none { p -> p.stableId == it.stableId } }
    if (matches.size == 1) return EditResolution(matches.single())
    val orphan = edits.filter { edit -> peers.none { p -> p.stableId == edit.stableId ||
        (edit.evidence.isNotEmpty() && shiftEvidence(p) == edit.evidence && peers.count { shiftEvidence(it) == edit.evidence } == 1) } }
    val movedDate=saved.filter { it.meaningful && it.group!=group && it.evidence.isNotBlank() && it.evidence==evidence &&
        editSource(it,settings)==shift.sourceId && shifts.none { s -> s.stableId==it.stableId } }
    return EditResolution(review = matches.isNotEmpty() || orphan.isNotEmpty() || movedDate.isNotEmpty(), candidates = (matches + orphan+movedDate).distinctBy { it.id })
}
fun shiftEnded(shift: Shift, now: Instant) = shift.endLocalDateTime.atZone(LISBON).toInstant() <= now
fun performed(shift: Shift, edit: ShiftEdit?, now: Instant) = when (edit?.attendance ?: Attendance.AUTO) {
    Attendance.DONE -> true; Attendance.MISSED -> false; Attendance.AUTO -> shiftEnded(shift, now)
}
fun shiftMinutes(shift: Shift, resolution: EditResolution): Long? = when {
    resolution.review -> null
    resolution.edit?.attendance == Attendance.MISSED -> 0
    else -> shift.workedMinutes?.plus(resolution.edit?.extraMinutes ?: 0)
}
data class WorkTotals(val forecast: BigDecimal?, val done: BigDecimal?, val minutes: Long?, val doneMinutes: Long?, val days: Int, val availableDays: Int)
private fun weightedAmount(shifts: List<Shift>, settings: Settings, all: List<Shift>): BigDecimal? {
    if (shifts.any { shiftMinutes(it, resolveEdit(it, settings, all)) == null }) return null
    return shifts.groupBy { it.sourceId }.values.fold(BigDecimal.ZERO.setScale(2)) { total, entries ->
        val centsMinutes = entries.fold(BigDecimal.ZERO) { amount, s -> amount + BigDecimal.valueOf(shiftMinutes(s, resolveEdit(s, settings, all))!!)
            .multiply(BigDecimal.valueOf(settings.rateAt(s.sourceId, s.localDate))) }
        total + centsMinutes.divide(BigDecimal.valueOf(6000), 2, RoundingMode.HALF_UP)
    }
}
fun workAmount(shifts: List<Shift>, settings: Settings, all: List<Shift> = shifts) = weightedAmount(shifts, settings, all)
fun workMinutes(shifts: List<Shift>, settings: Settings, all: List<Shift> = shifts): Long? {
    val values = shifts.map { shiftMinutes(it, resolveEdit(it, settings, all)) }
    return if (values.any { it == null }) null else values.sumOf { it!! }
}
fun workTotals(state: ScreenState, month: YearMonth, now: Instant, source: String? = null): WorkTotals {
    val all = sourceShifts(state)
    val entries = all.filter { YearMonth.from(it.localDate) == month && (source == null || it.sourceId == source) }
    val done = entries.filter { val r = resolveEdit(it, state.settings, all); if(r.review) shiftEnded(it,now) else performed(it, r.edit, now) }
    val days = entries.filter { resolveEdit(it, state.settings, all).edit?.attendance != Attendance.MISSED }.map { it.localDate }.distinct().size
    val available = if (state.settings.anyContinuousPlace(source)) month.lengthOfMonth() else businessDays(month)
    return WorkTotals(workAmount(entries, state.settings, all), workAmount(done, state.settings, all),
        workMinutes(entries, state.settings, all), workMinutes(done, state.settings, all), days, available)
}
fun workDaily(shifts: List<Shift>, settings: Settings, all: List<Shift> = shifts): Map<LocalDate, BigDecimal?> {
    val contributions = mutableMapOf<LocalDate, MutableList<BigDecimal?>>()
    shifts.groupBy { it.sourceId }.forEach { (id, entries) ->
        val known = entries.all { shiftMinutes(it, resolveEdit(it, settings, all)) != null }
        var accumulated = BigDecimal.ZERO; var previous = BigDecimal.ZERO.setScale(2)
        entries.groupBy { it.localDate }.toSortedMap().forEach { (date, day) ->
            val amount = if (!known) workAmount(day, settings, all) else {
                day.forEach { s -> accumulated += BigDecimal.valueOf(shiftMinutes(s, resolveEdit(s, settings, all))!!).multiply(BigDecimal.valueOf(settings.rateAt(id, date))) }
                val current = accumulated.divide(BigDecimal.valueOf(6000), 2, RoundingMode.HALF_UP)
                (current - previous).also { previous = current }
            }
            contributions.getOrPut(date) { mutableListOf() }.add(amount)
        }
    }
    return contributions.mapValues { (_, v) -> if (v.any { it == null }) null else v.fold(BigDecimal.ZERO.setScale(2)) { a,b -> a+b!! } }
}
fun nextShift(state: ScreenState, now: Instant): Shift? =
    upcomingShifts(sourceShifts(state), state.settings, now).firstOrNull()

internal fun upcomingShifts(shifts: List<Shift>, settings: Settings, now: Instant): List<Shift> =
    shifts.filter { !shiftEnded(it, now) && isScheduled(it, settings, shifts) }.sortedBy(Shift::startLocalDateTime)

private fun isScheduled(shift: Shift, settings: Settings, all: List<Shift>): Boolean {
    val resolution = resolveEdit(shift, settings, all)
    return !resolution.review && resolution.edit?.attendance != Attendance.MISSED &&
        resolution.edit?.attendance != Attendance.DONE
}

internal fun workPeriods(shifts: List<Shift>, settings: Settings): List<List<Shift>> {
    val days = shifts.filter { isScheduled(it, settings, shifts) }
        .sortedBy(Shift::startLocalDateTime)
        .groupBy(Shift::localDate)
    val periods = mutableListOf<MutableList<Shift>>()
    val maximumOvernightGap = Duration.ofHours(2)
    var previousDay = emptyList<Shift>()
    for ((date, day) in days) {
        val continuesPreviousDay = if (previousDay.firstOrNull()?.localDate?.plusDays(1) == date) {
            val previousEnd = previousDay.maxOf { it.endLocalDateTime.atZone(LISBON).toInstant() }
            val start = day.first().startLocalDateTime.atZone(LISBON).toInstant()
            Duration.between(previousEnd, start) in Duration.ZERO..maximumOvernightGap
        } else false
        if (continuesPreviousDay) periods.last().addAll(day) else periods.add(day.toMutableList())
        previousDay = day
    }
    return periods
}

fun untilShift(shift: Shift, now: Instant): String {
    val start = shift.startLocalDateTime.atZone(LISBON).toInstant()
    if (start <= now) return "Em curso"
    val minutes = ((Duration.between(now, start).seconds + 59) / 60).coerceAtLeast(1)
    return when { minutes < 60 -> "Daqui a $minutes min"; minutes < 1440 -> "Daqui a ${minutes / 60} h ${minutes % 60} min"
        else -> "Daqui a ${minutes / 1440} ${if (minutes / 1440 == 1L) "dia" else "dias"} e ${(minutes % 1440) / 60} h" }
}
