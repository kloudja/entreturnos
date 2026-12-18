package pt.escala.offline

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import escala.Shift
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val portuguese = Locale.forLanguageTag("pt-PT")
private val shiftDate = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", portuguese)
private val shiftDateWithYear = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM 'de' uuuu", portuguese)
private val shiftCalendarDate = DateTimeFormatter.ofPattern("d 'de' MMMM", portuguese)

@Composable
internal fun HomeScreen(
    state: ScreenState,
    now: Instant,
    onMonth: (YearMonth) -> Unit,
    choose: () -> Unit,
    place: (String) -> Unit,
    settings: () -> Unit,
    reset: () -> Unit,
    openDate: (LocalDate) -> Unit = {},
    header: (@Composable () -> Unit)? = null,
    openWorkplaceEditor: () -> Unit = {},
) {
    val preferences = state.settings
    val month = preferences.month
    val all = remember(state.snapshot, preferences) { sourceShifts(state) }
    val entries = remember(all, month) { all.filter { YearMonth.from(it.localDate) == month } }
    val upcomingBoundary = lastShiftEnd(all, now)
    val monthlyBoundary = lastShiftEnd(entries, now)
    val periods = remember(all, preferences) { workPeriods(all, preferences) }
    val upcoming = remember(periods, upcomingBoundary) {
        periods.dropWhile { period -> period.all { shiftEnded(it, upcomingBoundary) } }
    }
    val next = upcoming.firstOrNull().orEmpty()
    val following = remember(upcoming, upcomingBoundary) {
        upcoming.asSequence().drop(1).flatten().filterNot { shiftEnded(it, upcomingBoundary) }.take(3).toList()
    }
    val nextAmount = remember(next, all, preferences) { workAmount(next, preferences, all) }
    val nextMinutes = remember(next, all, preferences) { workMinutes(next, preferences, all) }
    val places = remember(preferences) {
        preferences.sourceIds().filter(preferences::enabled)
    }
    val totals = remember(entries, all, preferences, monthlyBoundary) {
        if (entries.isEmpty()) null else workTotals(state, month, monthlyBoundary)
    }
    val placeSummaries = remember(entries, all, preferences, places) {
        if (entries.isEmpty()) emptyMap() else {
            val byPlace = entries.groupBy { it.sourceId }
            places.associateWith { id ->
                val shifts = byPlace[id].orEmpty()
                val duration = workMinutes(shifts, preferences, all)?.let(::hours) ?: "Horas por confirmar"
                val amount = workAmount(shifts, preferences, all)?.let(::euros) ?: "Bruto por confirmar"
                "$duration · $amount"
            }
        }
    }
    val warnings = remember(state.snapshot, preferences) { notices(state, month, all = all) }

    LazyColumn(
        modifier = Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().testTag("schedule-list"),
        contentPadding = PaddingValues(
            start = ScreenSpacing.gutter,
            top = if (header == null) ScreenSpacing.section else 0.dp,
            end = ScreenSpacing.gutter,
            bottom = ScreenSpacing.section,
        ),
        verticalArrangement = Arrangement.spacedBy(ScreenSpacing.section),
    ) {
        if (header != null) item(key = "header") { header() }
        if (preferences.synthetic) item(key = "test-notice") { TestNotice(state) }
        if (state.needsSources) item(key = "sources-needed") {
            Panel {
                PageTitle("Configure a sua escala", "Adicione o link do SharePoint e o seu nome na escala de cada local onde trabalha.")
                Button(onClick = openWorkplaceEditor, modifier = Modifier.testTag("home-configure-sources")) { Text("Configurar fontes") }
            }
        }
        if (!state.needsSources && (state.error == null || next.isNotEmpty())) item(key = "next-shift") {
            NextShiftCard(
                shifts = next,
                settings = preferences,
                estimatedAmount = nextAmount?.let(::euros),
                estimatedDuration = nextMinutes?.let(::hours),
                loading = state.loading,
                now = now,
                openDate = openDate,
            )
        }
        if (state.error != null) item(key = "read-error") {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shape = MaterialTheme.shapes.medium,
            ) {
                Column(Modifier.fillMaxWidth().padding(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
                    val simulated = preferences.scenario == DemoScenario.READ_ERROR
                    Text(
                        if (simulated) "Teste: não foi possível ler os dados" else "Não conseguimos abrir a sua escala",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(state.error, style = MaterialTheme.typography.bodyMedium)
                    if (preferences.scenario == DemoScenario.STANDARD) {
                        OutlinedButton(onClick = settings) { Text("Ver definições") }
                    } else {
                        Button(onClick = reset) { Text("Voltar à minha escala") }
                    }
                }
            }
        }
        if (!state.needsSources) item(key = "month") { MonthControls(month, !state.loading, onMonth, choose) }
        if (!state.loading && state.snapshot != null && (state.error == null || entries.isNotEmpty())) {
            if (totals != null) {
                item(key = "summary") { MonthSummary(totals) }
            } else item(key = "empty-month") {
                Panel {
                    Text(
                        if (places.isEmpty()) "Todos os locais estão desativados" else "Sem turnos para mostrar",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text("Pode escolher outro mês ou rever os locais e o nome nas definições.", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = settings, modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget)) { Text("Ver definições") }
                }
            }
            warnings.forEachIndexed { index, warning ->
                item(key = "notice-$index", contentType = "notice") {
                    Panel(warningColors()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
                            AppIcon(R.drawable.ic_info)
                            Text(warning, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        if (following.isNotEmpty()) {
            item(key = "upcoming-label") {
                Text("A seguir", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            }
            items(following, key = { "upcoming-${it.stableId}" }, contentType = { "upcoming" }) { shift ->
                val placeLabel = preferences.placeName(shift.sourceId).let { base ->
                    shift.sourceEvidence.firstOrNull()?.subUnit?.let { "$base · $it" } ?: base
                }
                UpcomingShiftRow(shift, placeLabel, now) { openDate(shift.localDate) }
            }
        }
        if (!state.loading && totals != null) {
            item(key = "places-label") {
                Text("Por local", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            }
            places.forEach { id ->
                item(key = "place-$id", contentType = "place") {
                    WorkPlaceCard(id, preferences.placeName(id), placeSummaries.getValue(id)) { place(id) }
                }
            }
        }
    }
}

/** Attendance totals and the set of remaining intervals change only at shift ends. */
@Composable
private fun lastShiftEnd(shifts: List<Shift>, now: Instant): Instant {
    val ends = remember(shifts) { shifts.map { it.endLocalDateTime.atZone(LISBON).toInstant() }.distinct().sorted() }
    val index = ends.binarySearch(now).let { if (it >= 0) it else -it - 2 }
    return ends.getOrNull(index) ?: Instant.MIN
}

@Composable
private fun NextShiftCard(
    shifts: List<Shift>,
    settings: Settings,
    estimatedAmount: String?,
    estimatedDuration: String?,
    loading: Boolean,
    now: Instant,
    openDate: (LocalDate) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val pending = shifts.firstOrNull { !shiftEnded(it, now) }
    val inProgress = pending != null && pending.startLocalDateTime.atZone(LISBON).toInstant() <= now
    val title = when {
        inProgress -> "EM TURNO"
        pending != null && pending != shifts.first() -> "ENTRE TURNOS"
        shifts.size > 1 -> "PRÓXIMOS TURNOS"
        else -> "PRÓXIMO TURNO"
    }
    val byDate = remember(shifts) { shifts.groupBy(Shift::localDate) }
    val commonPlace = remember(shifts, settings) { shifts.map { settings.placeName(it.sourceId) }.distinct().singleOrNull() }
    Surface(
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(ScreenSpacing.gutter).testTag("next-shift"),
            verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
                AppIcon(R.drawable.ic_calendar)
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.semantics { heading() },
                )
            }
            when {
                loading && pending == null -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.content),
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = colors.onPrimaryContainer, strokeWidth = 2.dp)
                    Text("A preparar os seus turnos…", style = MaterialTheme.typography.bodyMedium)
                }
                pending == null -> Text("Sem próximo turno confirmado", style = MaterialTheme.typography.titleLarge)
                else -> {
                    if (commonPlace != null) Text(commonPlace, style = MaterialTheme.typography.headlineSmall)
                    byDate.forEach { (date, day) ->
                        Text(displayShiftDate(date, now), style = MaterialTheme.typography.bodyMedium)
                        day.forEach { shift ->
                            val subUnit = shift.sourceEvidence.firstOrNull()?.subUnit
                            if (commonPlace == null) {
                                val titleLabel = settings.placeName(shift.sourceId).let { base -> if (subUnit.isNullOrBlank()) base else "$base · $subUnit" }
                                Text(titleLabel, style = MaterialTheme.typography.titleMedium)
                            } else if (!subUnit.isNullOrBlank()) {
                                Text(subUnit, style = MaterialTheme.typography.labelLarge)
                            }
                            ShiftTiming(shift)
                        }
                    }
                    Text(
                        untilShift(pending, now),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("next-shift-countdown"),
                    )
                    HorizontalDivider(
                        Modifier.padding(top = ScreenSpacing.compact),
                        color = colors.onPrimaryContainer.copy(alpha = 0.22f),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.content)) {
                        Column(Modifier.weight(1f)) {
                            HomeMetric(if (shifts.size > 1) "Duração total" else "Duração", estimatedDuration ?: "Por confirmar")
                        }
                        Column(Modifier.weight(1f)) {
                            HomeMetric("Bruto estimado", estimatedAmount ?: "Por confirmar")
                        }
                    }
                    byDate.keys.forEach { date ->
                        val tag = if (date == shifts.first().localDate) "next-shift-calendar" else "next-shift-calendar-$date"
                        Button(
                            onClick = { openDate(date) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag(tag),
                        ) {
                            Text(if (byDate.size == 1) "Ver no calendário" else "Ver ${date.format(shiftCalendarDate)} no calendário")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShiftTiming(shift: Shift) {
    val period = shiftPeriod(shift)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.compact),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(shiftHours(shift), style = MaterialTheme.typography.titleMedium)
        SemanticBadge(period.label, shiftPeriodColors(period))
    }
}

private fun displayShiftDate(date: LocalDate, now: Instant): String =
    date.format(if (date.year == now.atZone(LISBON).year) shiftDate else shiftDateWithYear)
        .replaceFirstChar { it.titlecase(portuguese) }

private fun shiftHours(shift: Shift): String =
    "${shift.startLocalDateTime.toLocalTime()} – ${shift.endLocalDateTime.toLocalTime()}" +
        if (shift.endLocalDateTime.toLocalDate() > shift.localDate) " · dia seguinte" else ""

@Composable
private fun UpcomingShiftRow(shift: Shift, name: String, now: Instant, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val period = shiftPeriod(shift)
    val periodColors = shiftPeriodColors(period)
    OutlinedCard(
        onClick = open,
        modifier = Modifier.fillMaxWidth().testTag("upcoming-${shift.stableId}"),
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(ScreenSpacing.content),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.compact),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(displayShiftDate(shift.localDate, now), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                Text(shiftHours(shift), style = MaterialTheme.typography.bodyMedium)
                val starts = shift.startLocalDateTime.atZone(LISBON).toInstant()
                SemanticBadge(if (starts <= now) "${period.label} · Em curso" else period.label, periodColors)
            }
            AppIcon(R.drawable.ic_right, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun HomeMetric(label: String, value: String) {
    Text(label, style = MaterialTheme.typography.labelMedium)
    Text(value, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun MonthSummary(totals: WorkTotals) {
    val colors = MaterialTheme.colorScheme
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surfaceContainerLow),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.padding(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.content)) {
            Text("Resumo do mês", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.content)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Previsão bruta", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    Text(totals.forecast?.let(::euros) ?: "Por confirmar", style = MaterialTheme.typography.titleLarge, color = colors.primary, modifier = Modifier.testTag("month-earnings"))
                    Text(totals.minutes?.let(::hours) ?: "Horas por confirmar", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("month-total"))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Já realizado", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    Text(totals.done?.let(::euros) ?: "Por confirmar", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("done-earnings"))
                    Text(totals.doneMinutes?.let(::hours) ?: "Horas por confirmar", style = MaterialTheme.typography.bodySmall)
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Text(
                "${totals.days} de ${totals.availableDays} dias de funcionamento com turnos",
                modifier = Modifier.testTag("month-coverage"),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WorkPlaceCard(id: String, name: String, summary: String, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val place = placeColors(id)
    OutlinedCard(
        onClick = click,
        modifier = Modifier.fillMaxWidth().testTag("place-$id"),
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(ScreenSpacing.content),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.content),
        ) {
            Surface(color = place.background, contentColor = place.foreground, shape = MaterialTheme.shapes.small) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { AppIcon(R.drawable.ic_files) }
            }
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            AppIcon(R.drawable.ic_right, tint = colors.onSurfaceVariant)
        }
    }
}
