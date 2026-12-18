package pt.escala.offline

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import escala.Shift
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val calendarLocale = Locale.forLanguageTag("pt-PT")
private val weekdays = listOf("Seg", "Ter", "Qua", "Qui", "Sex", "Sáb", "Dom")
private val dayLabel = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", calendarLocale)
private val accessibleDate = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM 'de' uuuu", calendarLocale)
private val firstCalendarMonth = YearMonth.of(1900, 1)
private val lastCalendarMonth = YearMonth.of(9999, 12)
private val calendarDateRange = firstCalendarMonth.atDay(1)..lastCalendarMonth.atEndOfMonth()
private val dayAndMonth = DateTimeFormatter.ofPattern("d MMM", calendarLocale)
private val dayMonthAndYear = DateTimeFormatter.ofPattern("d MMM uuuu", calendarLocale)

private enum class CalendarMode(val label: String, val tag: String) {
    MONTH("Mês", "calendar-grid-view"),
    WEEK("Semana", "calendar-week-view"),
    AGENDA("Agenda", "calendar-month-view"),
}

internal fun calendarWeeks(month: YearMonth): List<List<LocalDate>> {
    val first = month.atDay(1)
    val leadingDays = first.dayOfWeek.value - DayOfWeek.MONDAY.value
    val start = first.minusDays(leadingDays.toLong())
    val weekCount = (leadingDays + month.lengthOfMonth() + 6) / 7
    return List(weekCount) { week -> List(7) { day -> start.plusDays((week * 7 + day).toLong()) } }
}

internal fun calendarSelectedDate(
    month: YearMonth,
    today: LocalDate,
    selection: LocalDate?,
    scheduledDays: Set<LocalDate>
): LocalDate = when {
    selection != null && YearMonth.from(selection) == month -> selection
    YearMonth.from(today) == month -> today
    else -> scheduledDays.filter { YearMonth.from(it) == month }.minOrNull() ?: month.atDay(1)
}

internal fun calendarWeek(date: LocalDate): List<LocalDate> {
    val monday = date.minusDays((date.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())
    return List(7) { monday.plusDays(it.toLong()) }
}

internal fun calendarConflictDays(shifts: List<Shift>): Set<LocalDate> {
    val ordered = shifts.sortedBy(Shift::startLocalDateTime)
    return buildSet {
        ordered.forEachIndexed { index, shift ->
            for (otherIndex in index + 1 until ordered.size) {
                val other = ordered[otherIndex]
                if (other.startLocalDateTime >= shift.endLocalDateTime) break
                if (shift.overlaps(other)) {
                    add(shift.localDate)
                    add(other.localDate)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalendarTab(
    state: ScreenState,
    now: Instant,
    onMonth: (YearMonth) -> Unit,
    choose: () -> Unit,
    edit: (Shift) -> Unit,
    import: (LocalDate, String?) -> Unit,
    requestedDate: LocalDate? = null,
    onDateRequestHandled: () -> Unit = {},
    month: YearMonth = state.settings.month
) {
    val today = now.atZone(LISBON).toLocalDate()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var selection by rememberSaveable { mutableStateOf<Long?>(null) }
    var mode by rememberSaveable { mutableStateOf(CalendarMode.MONTH) }
    val canNavigate = !state.loading
    val shifts = remember(state.snapshot, state.settings) { sourceShifts(state) }
    val anyContinuous = remember(state.settings) { state.settings.anyContinuousPlace() }
    val byDay = remember(shifts) {
        shifts.sortedWith(compareBy(Shift::localDate, Shift::startLocalDateTime, Shift::sourceId, Shift::stableId))
            .groupBy(Shift::localDate)
    }
    val monthDays = remember(byDay, month) { byDay.filterKeys { YearMonth.from(it) == month } }
    val conflicts = remember(shifts) { calendarConflictDays(shifts) }
    val selected = remember(month, today, selection, monthDays) {
        calendarSelectedDate(month, today, selection?.let(LocalDate::ofEpochDay), monthDays.keys)
    }
    val amounts = remember(monthDays, state.settings, shifts) {
        workDaily(monthDays.values.flatten(), state.settings, shifts)
    }
    val agendaDays = remember(mode, selected, monthDays) {
        if (mode == CalendarMode.AGENDA) monthDays.keys.toList() else listOf(selected)
    }
    val warnings = remember(state.snapshot, state.settings, month, agendaDays, conflicts) {
        notices(state, month, all = shifts, shownConflictDates = conflicts.intersect(agendaDays.toSet()), includeDates = true)
    }
    val hasSchedule = state.snapshot != null && (state.error == null || shifts.isNotEmpty())
    val detailsIndex = if (mode == CalendarMode.AGENDA) 1 else 2

    fun changeMonth(target: YearMonth) {
        if (target != month && target in firstCalendarMonth..lastCalendarMonth) {
            onMonth(target)
        }
    }

    fun selectDay(date: LocalDate) {
        selection = date.toEpochDay()
        changeMonth(YearMonth.from(date))
    }

    LaunchedEffect(requestedDate, month, state.loading, mode) {
        if (requestedDate == null || state.loading) return@LaunchedEffect
        selection = requestedDate.toEpochDay()
        if (mode == CalendarMode.AGENDA) {
            mode = CalendarMode.MONTH
            return@LaunchedEffect
        }
        if (hasSchedule) listState.scrollToItem(detailsIndex)
        onDateRequestHandled()
    }

    fun userSelectDay(date: LocalDate) {
        if (requestedDate != null) onDateRequestHandled()
        selectDay(date)
    }

    val gutter = Modifier.padding(horizontal = ScreenSpacing.gutter)
    LazyColumn(
        modifier = Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().testTag("calendar-tab"),
        state = listState,
        contentPadding = PaddingValues(vertical = ScreenSpacing.section),
        verticalArrangement = Arrangement.spacedBy(ScreenSpacing.content)
    ) {
        item(key = "calendar-controls") {
            Column(gutter, verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Calendário",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall
                    )
                    FlowRow {
                        TextButton(
                            onClick = {
                                if (mode == CalendarMode.AGENDA) mode = CalendarMode.WEEK
                                userSelectDay(today)
                            },
                            enabled = YearMonth.from(today) == month || canNavigate,
                            modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget).testTag("calendar-today")
                        ) { Text("Hoje") }
                        if (hasSchedule && mode != CalendarMode.AGENDA) TextButton(
                            onClick = { scope.launch { listState.scrollToItem(detailsIndex) } },
                            modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget).testTag("calendar-open-agenda")
                        ) { Text("Ver agenda") }
                    }
                }
                TestNotice(state)
                val chooseDate = {
                    if (requestedDate != null) onDateRequestHandled()
                    choose()
                }
                if (mode == CalendarMode.WEEK) {
                    WeekControls(selected, month, canNavigate, ::userSelectDay, chooseDate)
                } else {
                    MonthControls(month, canNavigate, change = { target ->
                        if (requestedDate != null) onDateRequestHandled()
                        changeMonth(target)
                    }, choose = chooseDate)
                }
                FlowRow(
                    Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.compact),
                ) {
                    CalendarMode.entries.forEach { option ->
                        FilterChip(
                            selected = mode == option,
                            onClick = { mode = option },
                            label = { Text(option.label) },
                            leadingIcon = if (mode == option) {
                                { Text("✓", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge) }
                            } else null,
                            modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget).testTag(option.tag),
                        )
                    }
                }
                if (state.error != null) {
                    Panel(PlaceColors(MaterialTheme.colorScheme.onErrorContainer, MaterialTheme.colorScheme.errorContainer)) {
                        Text(state.error)
                        if (hasSchedule) Text("A mostrar a última escala legível.", style = MaterialTheme.typography.bodyMedium)
                    }
                } else if (state.loading && !hasSchedule) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.content),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text("A preparar os seus turnos…")
                    }
                }
            }
        }
        if (mode != CalendarMode.AGENDA) item(key = "calendar-grid") {
            val weeks = remember(mode, month, selected) {
                if (mode == CalendarMode.WEEK) listOf(calendarWeek(selected)) else calendarWeeks(month)
            }
            CalendarGrid(weeks, month, selected, today, byDay, conflicts, hasSchedule, canNavigate, anyContinuous, ::userSelectDay)
        }
        if (hasSchedule) {
            item(key = "agenda-heading") {
                FlowRow(
                    gutter.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (mode == CalendarMode.AGENDA) "Turnos do mês" else "Turnos do dia",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (mode != CalendarMode.AGENDA) TextButton(
                        onClick = { scope.launch { listState.scrollToItem(0) } },
                        modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget)
                    ) { Text("Ver calendário") }
                }
            }
            items(agendaDays, key = { "agenda-$it" }, contentType = { "agenda-day" }) { date ->
                val day = monthDays[date].orEmpty()
                Column(
                    gutter.then(if (mode == CalendarMode.AGENDA) Modifier else Modifier.testTag("calendar-selected-day")),
                    verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact),
                ) {
                    if (date in conflicts) {
                        Panel(conflictColors()) {
                            Text("Conflito de horários", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                            Text("Há turnos sobrepostos. Reveja os intervalos antes de os adicionar ao calendário.")
                        }
                    }
                    if (day.isEmpty()) EmptyAgendaDay(date, today, anyContinuous)
                    else WorkDayCard(state, date, day, amounts[date], now, edit, all = shifts) { import(date, null) }
                }
            }
            if (agendaDays.isEmpty()) item(key = "agenda-empty-month") {
                Box(gutter) { Panel { Text("Sem turnos confirmados neste mês.") } }
            }
            if (warnings.isNotEmpty()) item(key = "calendar-notice-heading") {
                Text("Informações do mês", gutter.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            }
            itemsIndexed(warnings, key = { index, warning -> "calendar-notice-$index-$warning" }) { _, warning ->
                Box(gutter) { Panel(warningColors()) { Text(warning) } }
            }
        }
    }
}

@Composable
private fun WeekControls(
    date: LocalDate,
    month: YearMonth,
    canNavigate: Boolean,
    select: (LocalDate) -> Unit,
    choose: () -> Unit,
) {
    val days = remember(date) { calendarWeek(date) }
    val start = days.first()
    val end = days.last()
    val range = when {
        YearMonth.from(start) == YearMonth.from(end) -> "${start.dayOfMonth}–${end.format(dayMonthAndYear)}"
        start.year == end.year -> "${start.format(dayAndMonth)} – ${end.format(dayMonthAndYear)}"
        else -> "${start.format(dayMonthAndYear)} – ${end.format(dayMonthAndYear)}"
    }
    val previous = date.minusWeeks(1)
    val next = date.plusWeeks(1)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = { select(previous) },
            enabled = previous in calendarDateRange && (canNavigate || YearMonth.from(previous) == month),
            modifier = Modifier.testTag("calendar-previous-week")
        ) { AppIcon(R.drawable.ic_left, "Semana anterior") }
        TextButton(onClick = choose, enabled = canNavigate, modifier = Modifier.weight(1f).heightIn(min = ScreenSpacing.touchTarget)) {
            Text(
                range,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        IconButton(
            onClick = { select(next) },
            enabled = next in calendarDateRange && (canNavigate || YearMonth.from(next) == month),
            modifier = Modifier.testTag("calendar-next-week")
        ) { AppIcon(R.drawable.ic_right, "Semana seguinte") }
    }
}

@Composable
private fun CalendarGrid(
    weeks: List<List<LocalDate>>,
    month: YearMonth,
    selected: LocalDate,
    today: LocalDate,
    byDay: Map<LocalDate, List<Shift>>,
    conflicts: Set<LocalDate>,
    hasSchedule: Boolean,
    canNavigate: Boolean,
    anyContinuous: Boolean,
    select: (LocalDate) -> Unit
) {
    val target = ScreenSpacing.touchTarget
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val columns = (maxWidth / target).toInt().coerceIn(1, 7)
        val side = ((maxWidth - target * columns) / 2).coerceIn(0.dp, ScreenSpacing.gutter)
        val regular = columns == 7
        val stackedWeekend = columns == 6
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = side),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(Modifier.selectableGroup().padding(vertical = ScreenSpacing.compact)) {
                if (regular || stackedWeekend) {
                    Row(Modifier.fillMaxWidth()) {
                        val headerDays = if (stackedWeekend) 5 else columns
                        DayOfWeek.values().take(headerDays).forEach { day ->
                            Text(
                                weekdayLabel(day),
                                modifier = Modifier.weight(1f).padding(vertical = ScreenSpacing.compact),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                        if (stackedWeekend) Box(Modifier.weight(1f))
                    }
                }
                weeks.forEach { week ->
                    val rows = if (regular || stackedWeekend) listOf(week) else week.chunked(columns)
                    rows.forEach { row ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            val dates = if (stackedWeekend) row.take(5) else row
                            dates.forEach { date ->
                                CalendarDateCell(
                                    date, month, selected, today, byDay[date].orEmpty(), date in conflicts, hasSchedule, canNavigate,
                                    anyContinuous, Modifier.weight(1f), showWeekday = !regular && !stackedWeekend, select = select
                                )
                            }
                            if (stackedWeekend) {
                                Column(Modifier.weight(1f)) {
                                    row.drop(5).forEach { date ->
                                        CalendarDateCell(
                                            date, month, selected, today, byDay[date].orEmpty(), date in conflicts, hasSchedule,
                                            canNavigate, anyContinuous, Modifier.fillMaxWidth(), showWeekday = true, select = select
                                        )
                                    }
                                }
                            } else if (row.size < columns) {
                                Box(Modifier.weight((columns - row.size).toFloat()))
                            }
                        }
                    }
                }
                Text(
                    "Traços ou número: turnos · !: conflito · ×: encerrado · F: feriado",
                    modifier = Modifier.padding(horizontal = ScreenSpacing.content, vertical = ScreenSpacing.compact),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun weekdayLabel(day: DayOfWeek) = weekdays[day.ordinal]

@Composable
private fun CalendarDateCell(
    date: LocalDate,
    month: YearMonth,
    selected: LocalDate,
    today: LocalDate,
    shifts: List<Shift>,
    hasConflict: Boolean,
    hasSchedule: Boolean,
    canNavigate: Boolean,
    anyContinuous: Boolean,
    modifier: Modifier,
    showWeekday: Boolean,
    select: (LocalDate) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val dateMonth = YearMonth.from(date)
    val isSelected = date == selected
    val isToday = date == today
    val outsideMonth = dateMonth != month
    val holidayName = holiday(date)
    val weekend = date.dayOfWeek.value >= DayOfWeek.SATURDAY.value
    val closedDay = !anyContinuous && (holidayName != null || weekend)
    val canSelect = !outsideMonth || (canNavigate && dateMonth in firstCalendarMonth..lastCalendarMonth)
    val off = shiftPeriodColors(ShiftPeriod.OFF)
    val background = when {
        closedDay -> off.background
        isSelected -> scheme.primaryContainer
        else -> Color.Transparent
    }
    val content = when {
        closedDay -> off.foreground
        outsideMonth -> scheme.onSurfaceVariant
        isSelected -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
    val description = buildString {
        append(date.format(accessibleDate))
        if (isToday) append(", hoje")
        if (outsideMonth) append(", fora do mês")
        if (holidayName != null) append(", feriado: $holidayName")
        when {
            closedDay && holidayName == null && weekend -> append(", centro de saúde encerrado")
            hasSchedule && (!closedDay || shifts.isNotEmpty()) -> append(", ${shiftCount(shifts.size)}")
        }
        if (hasConflict) append(", conflito de horários")
    }
    Box(
        modifier.heightIn(min = ScreenSpacing.touchTarget).clip(shape)
            .selectable(isSelected, enabled = canSelect, role = Role.RadioButton, onClick = { select(date) })
            .testTag("date-$date").semantics { contentDescription = description }
            .padding(2.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).background(background, shape)
                .then(if (isSelected) Modifier.border(2.dp, scheme.primary, shape) else Modifier)
                .padding(vertical = 2.dp)
                .clearAndSetSemantics {},
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (showWeekday) {
                Text(weekdayLabel(date.dayOfWeek), style = compactLabel, color = content, textAlign = TextAlign.Center)
            }
            Text(
                date.dayOfMonth.toString(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isToday || isSelected || shifts.isNotEmpty()) FontWeight.Bold else FontWeight.Normal,
                color = content,
                textDecoration = if (isToday) TextDecoration.Underline else null,
                maxLines = 1
            )
            when {
                hasConflict -> Text(
                    "!${shifts.size}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = conflictColors().foreground,
                )
                shifts.size > 2 -> Text("${shifts.size}", style = MaterialTheme.typography.labelSmall, color = content)
                shifts.isNotEmpty() -> Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    shifts.forEach { shift ->
                        val color = shiftPeriodColors(shiftPeriod(shift)).foreground
                        Box(Modifier.size(width = 8.dp, height = 3.dp).background(color, CircleShape))
                    }
                }
                closedDay && holidayName != null -> Text("F", style = MaterialTheme.typography.labelSmall, color = content)
                closedDay && weekend -> Text("×", style = MaterialTheme.typography.labelSmall, color = content)
                else -> Box(Modifier.size(3.dp))
            }
        }
    }
}

private fun shiftCount(count: Int) = when (count) {
    0 -> "Sem turnos confirmados"
    1 -> "1 turno"
    else -> "$count turnos"
}

@Composable
private fun EmptyAgendaDay(date: LocalDate, today: LocalDate, anyContinuous: Boolean = false) {
    val holidayName = holiday(date)
    Panel {
        Text(
            date.format(dayLabel).replaceFirstChar { it.titlecase(calendarLocale) },
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() }
        )
        if (date == today) Text("Hoje", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        if (holidayName != null) Text("Feriado · $holidayName")
        Text(
            if (anyContinuous || openDay(date)) shiftCount(0) else "Centro de saúde encerrado",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
