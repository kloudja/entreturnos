package pt.escala.offline

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import escala.OperatingCalendarPolicy
import escala.PresetRegistry
import escala.Shift
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private val language = Locale.forLanguageTag("pt-PT")
private val monthLabel = DateTimeFormatter.ofPattern("MMMM yyyy",language)
private val fullDate = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", language)
internal val LocalPlaceState = staticCompositionLocalOf { PersonalState() }
internal fun colorName(argb: Int): String {
    val r=(argb shr 16) and 255; val g=(argb shr 8) and 255; val b=argb and 255
    return when { maxOf(r,g,b)-minOf(r,g,b)<35 -> if(r>170) "Cinza claro" else "Cinza"
        r>g*1.25 && r>b*1.25 -> if(g>100) "Laranja" else "Vermelho"
        b>r*1.15 && b>g*1.05 -> "Azul"; g>r*1.12 && g>b*1.05 -> "Verde"
        r>g*1.18 && b>g*1.1 -> "Violeta ou rosa"; g>r && b>r -> "Turquesa"; else -> "Amarelo" }
}
@Composable internal fun DetailValue(label: String,value: String,tag: String?=null) {
    Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,style=MaterialTheme.typography.bodyLarge,fontWeight=FontWeight.SemiBold,modifier=if(tag==null) Modifier else Modifier.testTag(tag))
    }
}
@Composable internal fun MonthControls(month: YearMonth,enabled: Boolean,change: (YearMonth)->Unit,choose: ()->Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { change(month.minusMonths(1)) }, enabled = enabled && month > YearMonth.of(1900, 1)) {
            AppIcon(R.drawable.ic_left, "Mês anterior")
        }
        TextButton(onClick = choose, enabled = enabled, modifier = Modifier.weight(1f).heightIn(min = ScreenSpacing.touchTarget).testTag("choose-month")) {
            Text(month.format(monthLabel).replaceFirstChar { it.titlecase(language) }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        }
        IconButton(onClick = { change(month.plusMonths(1)) }, enabled = enabled && month < YearMonth.of(9999, 12)) {
            AppIcon(R.drawable.ic_right, "Mês seguinte")
        }
    }
}
internal fun notices(
    state: ScreenState,
    month: YearMonth,
    source: String? = null,
    all: List<Shift> = sourceShifts(state),
    shownConflictDates: Set<LocalDate> = emptySet(),
    includeDates: Boolean = false,
): List<String> {
    val raw=state.snapshot?.shifts.orEmpty().filter { state.settings.enabled(it.sourceId) && YearMonth.from(it.localDate)==month && (source==null || source==it.sourceId) }
    return personalNotices(state.snapshot, month, source, state.settings::placeName)
        .filter { state.settings.enabled(it.sourceId) && !(it.message == OverlapNotice && it.date in shownConflictDates) }
        .map { notice ->
            if (includeDates && notice.date != null) "${notice.date.format(fullDate)} · ${notice.message}" else notice.message
        }.distinct() +
        listOfNotNull(if(raw.any { !openDay(it.localDate, state.settings.calendarPolicy(it.sourceId)) }) "Há horários em dias de encerramento. Ficaram fora do resumo; confirme-os com o responsável." else null,
            if(all.any { YearMonth.from(it.localDate)==month && (source==null || source==it.sourceId) && resolveEdit(it,state.settings,all).review })
                "Um turno mudou e as suas anotações precisam de revisão. O valor fica por confirmar até fazer essa ligação." else null)
}
@Composable internal fun WorkPlaceScreen(state:ScreenState,id:String,now:Instant,edit:(Shift)->Unit,import:(LocalDate,String?)->Unit) {
    val all = remember(state.snapshot, state.settings) { sourceShifts(state) }
    val entries = remember(all, id, state.settings.month) { all.filter { it.sourceId == id && YearMonth.from(it.localDate) == state.settings.month } }
    val amounts = remember(entries, state.settings, all) { workDaily(entries, state.settings, all) }
    val days = remember(entries) { entries.groupBy { it.localDate }.toSortedMap() }
    val minutes = remember(entries, state.settings, all) { workMinutes(entries, state.settings, all) }
    val forecast = remember(entries, state.settings, all) { workAmount(entries, state.settings, all) }
    val messages = remember(state.snapshot, state.settings, id) { notices(state, state.settings.month, id, all) }
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().testTag("place-details"), contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.section)) {
        item { PageTitle(state.settings.placeName(id),state.settings.month.format(monthLabel)) }
        if (state.loading) item { CircularProgressIndicator() }
        state.error?.let { message -> item { Panel(warningColors()) { Text(message) } } }
        if (!state.loading && state.snapshot != null) {
            item { Panel { DetailValue("Horas previstas",minutes?.let(::hours) ?: "Por confirmar","place-hours"); DetailValue("Bruto previsto",forecast?.let(::euros) ?: "Por confirmar") } }
            messages.forEach { item { Panel(warningColors()) { Text(it) } } }
            if(entries.isEmpty()) item { Text("Não há turnos para mostrar neste local e mês.") }
            days.forEach { (date,day) -> item(key=date.toString(), contentType = "day") { WorkDayCard(state,date,day,amounts[date],now,edit,all=all) { import(date,id) } } }
        }
    }
}
@Composable internal fun WorkDayCard(
    state: ScreenState,
    date: LocalDate,
    entries: List<Shift>,
    amount: java.math.BigDecimal?,
    now: Instant,
    edit: (Shift) -> Unit,
    showDate: Boolean = true,
    all: List<Shift>? = null,
    import: () -> Unit
) {
    val today = now.atZone(LISBON).toLocalDate()
    val sourceEntries = all ?: remember(state.snapshot, state.settings) { sourceShifts(state) }
    val ordered = remember(entries) { entries.sortedBy { it.startLocalDateTime } }
    Panel {
        if (showDate) {
            Column {
                Text(date.format(fullDate).replaceFirstChar { it.titlecase(language) }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(
                    when { date < today -> "Data passada"; date == today -> "Hoje"; else -> "Agendado" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        DetailValue("Bruto estimado", amount?.let(::euros) ?: "Por confirmar", "day-amount-$date")
        for (shift in ordered) key(shift.stableId) {
            val resolution = remember(shift, state.settings, sourceEntries) { resolveEdit(shift, state.settings, sourceEntries) }
            ShiftRow(state.settings.placeName(shift.sourceId), shift, resolution, now) { edit(shift) }
        }
        OutlinedButton(
            onClick = import,
            enabled = !state.loading && state.error == null,
            modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("add-calendar-$date")
                .semantics { contentDescription = "Adicionar ao calendário · $date" }
        ) { Text("Adicionar ao calendário") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ShiftRow(name: String, shift: Shift, resolution: EditResolution, now: Instant, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val period = shiftPeriod(shift)
    val edit = resolution.edit
    val (status, statusColor) = when {
        resolution.review -> "Rever anotações" to warningColors().foreground
        edit?.attendance == Attendance.MISSED -> "Não realizado" to colors.error
        performed(shift, edit, now) -> "Realizado" to successColors().foreground
        else -> "Por realizar" to colors.onSurfaceVariant
    }
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag("shift-${shift.stableId}"),
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).padding(ScreenSpacing.content),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "${shift.startLocalDateTime.toLocalTime()} – ${shift.endLocalDateTime.toLocalTime()}" +
                        if (shift.endLocalDateTime.toLocalDate() != shift.localDate) " · dia seguinte" else "",
                    style = MaterialTheme.typography.titleMedium
                )
                val subUnit = shift.sourceEvidence.firstOrNull()?.subUnit
                val placeText = if (subUnit.isNullOrBlank()) name else "$name · $subUnit"
                val modifiers = shift.sourceEvidence.flatMap { it.modifiers }.distinct()
                Text(placeText, style = MaterialTheme.typography.bodyMedium, color = placeColors(shift.sourceId).foreground)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.compact),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    SemanticBadge(period.label, shiftPeriodColors(period))
                    modifiers.forEach { mod ->
                        SemanticBadge(mod, PlaceColors(colors.onSecondaryContainer, colors.secondaryContainer))
                    }
                    Text(status, style = MaterialTheme.typography.labelMedium, color = statusColor)
                }
                Text(shiftMinutes(shift, resolution)?.let(::hours) ?: "Horas por confirmar", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (edit != null && edit.extraMinutes > 0) {
                    Text(
                        if (edit.attendance == Attendance.MISSED) "${hours(edit.extraMinutes)} extra registadas, não contabilizadas" else "Inclui ${hours(edit.extraMinutes)} extra",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (!edit?.note.isNullOrBlank()) Text("Tem notas", style = MaterialTheme.typography.labelMedium)
            }
            AppIcon(R.drawable.ic_right, tint = colors.onSurfaceVariant)
        }
    }
}
@Composable internal fun ShiftEditor(state:ScreenState,shift:Shift,now:Instant,cancel:()->Unit,save:(ShiftEdit)->Unit) {
    val all=sourceShifts(state); val resolution=resolveEdit(shift,state.settings,all)
    var chosen by rememberSaveable(shift.stableId) { mutableStateOf(resolution.edit?.id) }
    val original=state.settings.configuration().edits.firstOrNull { it.id==chosen }
    var attendance by rememberSaveable(shift.stableId,chosen) { mutableStateOf((original?.attendance ?: Attendance.AUTO).name) }
    var note by rememberSaveable(shift.stableId,chosen) { mutableStateOf(original?.note ?: "") }
    var periods by rememberSaveable(shift.stableId,chosen) { mutableStateOf(original?.extras?.joinToString("|") { "${it.start}/${it.end}" } ?: "") }
    val extras=periods.split('|').filter { it.isNotBlank() }.map { val p=it.split('/'); ExtraPeriod(LocalTime.parse(p[0]),LocalTime.parse(p[1])) }
    var draftStart by rememberSaveable { mutableStateOf("18:00") }; var draftEnd by rememberSaveable { mutableStateOf("19:00") }
    var addExtra by rememberSaveable { mutableStateOf(false) }
    val total=extras.sumOf { it.minutes }; val valid=note.length<=4000 && total<=1440 && (!resolution.review || chosen!=null)
    LazyColumn(Modifier.widthIn(max=ScreenSpacing.maxWidth).fillMaxSize().imePadding().testTag("shift-editor"),contentPadding=PaddingValues(ScreenSpacing.gutter),verticalArrangement=Arrangement.spacedBy(ScreenSpacing.content)) {
        item { PageTitle("O meu turno","${state.settings.placeName(shift.sourceId)} · ${shift.localDate.format(fullDate)}") }
        item { Panel {
            val period = shiftPeriod(shift)
            SemanticBadge(period.label, shiftPeriodColors(period))
            DetailValue("Horário da escala", "${shift.startLocalDateTime.toLocalTime()} – ${shift.endLocalDateTime.toLocalTime()}")
            DetailValue("Preço por hora", euros(java.math.BigDecimal.valueOf(state.settings.rateAt(shift.sourceId, shift.localDate), 2)))
        } }
        if(resolution.review) item { Panel(warningColors()) {
            Text("O horário mudou. Escolha o registo anterior que pertence a este turno para conservar as suas alterações.")
            Column(Modifier.selectableGroup()) {
                resolution.candidates.forEach { record ->
                    val selected = chosen == record.id
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)
                            .selectable(selected, role = Role.RadioButton, onClick = { chosen = record.id }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null)
                        val recordStatus = if (record.attendance == Attendance.MISSED) "Não realizado" else "Registo guardado"
                        Text(
                            "${record.originalStart.toLocalDate()} · ${record.originalStart.toLocalTime()} – ${record.originalEnd.toLocalTime()} · $recordStatus",
                            Modifier.weight(1f).padding(ScreenSpacing.compact),
                        )
                    }
                }
            }
        } }
        item { Text("Realização",style=MaterialTheme.typography.titleLarge,modifier=Modifier.semantics { heading() }) }
        item { Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
            val colors = MaterialTheme.colorScheme
            listOf(Attendance.AUTO to "Conforme a escala", Attendance.DONE to "Realizado", Attendance.MISSED to "Não realizado").forEach { (value, title) ->
                val selected = attendance == value.name
                Surface(
                    color = if (selected) colors.primaryContainer else colors.surface,
                    contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)
                            .selectable(selected, role = Role.RadioButton, onClick = { attendance = value.name })
                            .padding(horizontal = ScreenSpacing.compact).testTag("attendance-${value.name}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null)
                        Text(title, Modifier.padding(start = ScreenSpacing.compact))
                    }
                }
            }
            Text(
                if (shiftEnded(shift, now)) "Este turno já terminou e conta como realizado por defeito."
                else "Quando terminar, este turno contará como realizado por defeito.",
                style = MaterialTheme.typography.bodySmall,
            )
        } }
        item { Text("Horas extra",style=MaterialTheme.typography.titleLarge,modifier=Modifier.semantics { heading() }); Text("Conta a duração total. Os horários ficam no seu registo e não alteram o evento Google.",style=MaterialTheme.typography.bodySmall) }
        item { DetailValue("Total extra",hours(total),"extra-total") }
        extras.forEachIndexed { index,period -> item { Panel { Text(period.text); TextButton(onClick={periods=extras.filterIndexed { i,_ -> i!=index }.joinToString("|") { "${it.start}/${it.end}" }}, modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget)) { Text("Remover este período") } } } }
        item {
            if(addExtra) Panel {
                TimeChoice("Início",draftStart) { draftStart=it }; TimeChoice("Fim",draftEnd) { draftEnd=it }
                val p=ExtraPeriod(LocalTime.parse(draftStart),LocalTime.parse(draftEnd))
                Text(if(draftStart==draftEnd) "Escolha horas diferentes." else "${hours(p.minutes)}${if(p.end<p.start) " · termina no dia seguinte" else ""}")
                Button(onClick={periods=(extras+p).joinToString("|") { "${it.start}/${it.end}" }; addExtra=false},enabled=draftStart!=draftEnd && total+p.minutes<=1440,modifier=Modifier.heightIn(min = ScreenSpacing.touchTarget).testTag("confirm-extra")) { Text("Adicionar este período") }
                TextButton(onClick={addExtra=false}, modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget)) { Text("Cancelar período") }
            } else OutlinedButton(onClick={addExtra=true},enabled=extras.size<10,modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget).testTag("add-extra")) { Text("Adicionar horas extra") }
        }
        item { OutlinedTextField(note,{note=it},label={Text("Notas privadas")},supportingText={Text("Só ficam nesta app. ${note.length}/4000")},isError=note.length>4000,minLines=3,maxLines=6,modifier=Modifier.fillMaxWidth().testTag("shift-note")) }
        if(attendance==Attendance.MISSED.name) item { Text("Não realizado: valor zero, incluindo horas extra. O registo é conservado.") }
        item { Button(onClick={save(ShiftEdit(original?.id ?: UUID.randomUUID().toString(),shiftGroup(shift,state.settings),shiftEvidence(shift),shift.stableId,shift.startLocalDateTime,shift.endLocalDateTime,Attendance.valueOf(attendance),extras,note))},enabled=valid && !addExtra,modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget).testTag("save-shift")) { Text("Guardar turno") } }
        item { OutlinedButton(onClick=cancel,modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget)) { Text("Cancelar") } }
    }
}
@Composable private fun TimeChoice(label:String,value:String,set:(String)->Unit) {
    val context = LocalPickerContext.current ?: LocalContext.current
    val t = LocalTime.parse(value)
    OutlinedButton(onClick={ TimePickerDialog(context,{_,h,m -> set(LocalTime.of(h,m).toString())},t.hour,t.minute,true).show() },modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget).testTag("extra-${if(label=="Início") "start" else "end"}")) { Text("$label: $value") }
}
@Composable internal fun PriceEditor(settings:Settings,id:Int,cancel:()->Unit,save:(Long,LocalDate?,Boolean)->Unit) {
    val key="source-$id"; val config=settings.configuration()
    val context = LocalPickerContext.current ?: LocalContext.current
    var amount by rememberSaveable(id) { mutableStateOf(rateInput(if(id==0) rateOn(config.globalRates,settings.month.atEndOfMonth()) else settings.rateAt(key,settings.month.atEndOfMonth()))) }
    var inherit by rememberSaveable(id) { mutableStateOf(id!=0 && settings.place(key).rates?.filter { it.date<=settings.month.atEndOfMonth() }?.maxByOrNull { it.date }?.cents.let { it==null || it == -1L }) }
    var all by rememberSaveable(id) { mutableStateOf(false) }; var date by rememberSaveable(id) { mutableStateOf(LocalDate.now(LISBON).toString()) }
    val cents=parseRateCents(amount)
    LazyColumn(Modifier.widthIn(max=ScreenSpacing.maxWidth).fillMaxSize().imePadding().testTag("rates-editor"),contentPadding=PaddingValues(ScreenSpacing.gutter),verticalArrangement=Arrangement.spacedBy(ScreenSpacing.content)) {
        item { PageTitle(if(id==0) "Preço por hora geral" else "Preço · ${settings.placeName(key)}","Estimativa bruta, sem descontos.") }
        if(id!=0) item { Row(Modifier.fillMaxWidth().toggleable(inherit,role=Role.Checkbox,onValueChange={inherit=it}).heightIn(min=ScreenSpacing.touchTarget).testTag("inherit-price"),verticalAlignment=Alignment.CenterVertically) { Checkbox(inherit,onCheckedChange=null); Text("Usar o preço geral",Modifier.padding(start=12.dp)) } }
        if(!inherit) item { OutlinedTextField(amount,{amount=it},label={Text("Euros por hora")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=cents==null,supportingText={Text("De 0,00 a 9999,99 €; até duas casas decimais.")},modifier=Modifier.fillMaxWidth().testTag("rate-value")) }
        item { Column(Modifier.selectableGroup()) { listOf(false to "A partir de uma data",true to "Todos os meses, incluindo anteriores").forEach { (v,title) -> Row(Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget).selectable(all==v,role=Role.RadioButton,onClick={all=v}).testTag(if(v) "price-all" else "price-from"),verticalAlignment=Alignment.CenterVertically) { RadioButton(all==v,onClick=null); Text(title,Modifier.padding(start=12.dp)) } } } }
        if(!all) item { val d=LocalDate.parse(date)
            OutlinedButton(onClick={DatePickerDialog(context,{_,y,m,day -> date=LocalDate.of(y,m+1,day).toString()},d.year,d.monthValue-1,d.dayOfMonth).apply { datePicker.minDate=RATE_BEGIN.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() }.show()},modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget).testTag("price-date")) { Text("Desde ${d.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))}") }
        }
        item { Text(if(all) "Os valores dos meses anteriores também serão recalculados." else "Mantém os valores anteriores à data escolhida. Substitui os preços a partir dessa data.") }
        if(id==0) item { Text("Os locais com preço próprio mantêm esse preço.") }
        item { Panel {
            Text("Regras guardadas",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            val timeline=if(id==0) config.globalRates else settings.place(key).rates
            if(timeline==null) Text("Segue o preço geral.") else timeline.forEach { p ->
                DetailValue(if(p.date==RATE_BEGIN) "Todos os meses" else "Desde ${p.date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))}",if(p.cents<0) "Preço geral" else euros(java.math.BigDecimal.valueOf(p.cents,2)))
            }
        } }
        item { Button(onClick={save(cents ?: 0,if(all) null else LocalDate.parse(date),inherit)},enabled=inherit || cents!=null,modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget).testTag("save-rates")) { Text("Guardar preço") } }
        item { OutlinedButton(onClick=cancel,modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget)) { Text("Cancelar") } }
    }
}
@Composable internal fun PrivateRecordsScreen(state:ScreenState,open:(Shift)->Unit) {
    val rows=state.settings.configuration().edits.filter { it.meaningful && editSource(it,state.settings)!=null }.sortedByDescending { it.originalStart }
    LazyColumn(Modifier.widthIn(max=ScreenSpacing.maxWidth).fillMaxSize().testTag("private-records"),contentPadding=PaddingValues(ScreenSpacing.gutter),verticalArrangement=Arrangement.spacedBy(ScreenSpacing.content)) {
        item { PageTitle("Os meus registos","As atualizações da escala conservam estes dados privados.") }
        if(rows.isEmpty()) item { Text("Ainda não tem alterações ou notas guardadas.") }
        rows.forEach { e -> item(key=e.id) { Panel {
            Text(state.settings.placeName(editSource(e,state.settings)!!),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            DetailValue("Turno registado","${e.originalStart.toLocalDate().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))} · ${e.originalStart.toLocalTime()} – ${e.originalEnd.toLocalTime()}")
            Text(when(e.attendance) { Attendance.AUTO -> "Conforme a escala"; Attendance.DONE -> "Realizado"; Attendance.MISSED -> "Não realizado" })
            if(e.extras.isNotEmpty()) { DetailValue("Horas extra",hours(e.extraMinutes)); e.extras.forEach { Text(it.text) } }
            if(e.note.isNotBlank()) DetailValue("Notas",e.note)
            val shift=sourceShifts(state).firstOrNull { resolveEdit(it,state.settings,sourceShifts(state)).edit?.id==e.id }
            if(shift!=null) TextButton(onClick={open(shift)},modifier=Modifier.heightIn(min=ScreenSpacing.touchTarget)) { Text("Abrir turno") }
            else Text("Registo conservado. O local está desativado ou o turno mudou ou deixou de constar da escala.",style=MaterialTheme.typography.bodySmall)
        } } }
    }
}
@Composable internal fun PlaceEditor(
    state: ScreenState,
    id: Int?,
    cancel: () -> Unit,
    save: (WorkplaceDraft) -> Unit,
    demoName: () -> Unit,
    price: () -> Unit,
    google: () -> Unit,
    remove: () -> Unit,
    loadLabels: suspend (Int) -> List<String>,
) {
    val settings = state.settings
    val synthetic = settings.synthetic
    val key = id?.let { if (synthetic) "demo-$it" else "source-$it" }
    val targetPreviewSlot = if (id == null) nextWorkplaceSlot(settings, state.sourceLinks) else null
    val current = key?.let(settings::place)
        ?: targetPreviewSlot?.let { settings.place("source-$it") }
        ?: PlacePreference()
    val context = LocalContext.current
    var display by rememberSaveable(id) { mutableStateOf(current.name) }; var address by rememberSaveable(id) { mutableStateOf(current.address) }
    var maps by rememberSaveable(id) { mutableStateOf(current.mapsUrl) }; var enabled by rememberSaveable(id) { mutableStateOf(current.enabled) }
    var palette by rememberSaveable(id) { mutableIntStateOf(current.palette) }
    var presetId by rememberSaveable(id) { mutableStateOf(current.presetId) }
    var policyName by rememberSaveable(id) { mutableStateOf(current.calendarPolicy.name) }
    var link by rememberSaveable(id) { mutableStateOf(id?.let { state.sourceLinks.getOrNull(it - 1) }.orEmpty()) }
    var exactName by rememberSaveable(id) { mutableStateOf(id?.let(settings::nameForSlot).orEmpty()) }
    var pause by rememberSaveable(id) { mutableStateOf(current.unpaidBreakMinutes) }
    var availableLabels by remember(id) { mutableStateOf(emptyList<String>()) }
    var pickName by rememberSaveable(id) { mutableStateOf(false) }
    var confirmRemoval by rememberSaveable(id) { mutableStateOf(false) }
    var presetMenuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(id, synthetic) {
        if (id != null && !synthetic) availableLabels = loadLabels(id)
    }
    val suggestions = remember(exactName, availableLabels) { suggestNames(exactName, availableLabels) }
    val validLink = link.isBlank() || isSharePointLink(link.trim())
    val validName = exactName.trim().length <= MAX_NAME_LENGTH && (synthetic || link.isBlank() || exactName.isNotBlank())
    val selectedPolicy = OperatingCalendarPolicy.valueOf(policyName)
    val valid = display.length <= 80 && address.length <= 300 && maps.length <= 2048 &&
        validMapsUrl(maps) && (synthetic || validLink) && validName
    LazyColumn(Modifier.widthIn(max=ScreenSpacing.maxWidth).fillMaxSize().imePadding().testTag("place-editor"),contentPadding=PaddingValues(ScreenSpacing.gutter),verticalArrangement=Arrangement.spacedBy(ScreenSpacing.content)) {
        item {
            if (key == null) PageTitle("Adicionar local", "Configure a instituição, o link, o seu nome e a pausa.")
            else PageTitle("Definições do local", settings.placeName(key))
        }
        if (!synthetic) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
                    Text("Escala", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    Box {
                        val presetLabel = PresetRegistry.find(presetId)?.displayName ?: "Personalizado / legenda na folha"
                        OutlinedButton(onClick = { presetMenuOpen = true }, modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("place-preset")) {
                            Text("Instituição / Modelo: $presetLabel")
                        }
                        DropdownMenu(presetMenuOpen, onDismissRequest = { presetMenuOpen = false }) {
                            DropdownMenuItem(text = { Text("Personalizado / legenda na folha") }, onClick = {
                                presetId = null
                                policyName = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS.name
                                presetMenuOpen = false
                            })
                            PresetRegistry.all.forEach { preset ->
                                DropdownMenuItem(text = { Text(preset.displayName) }, onClick = {
                                    presetId = preset.id
                                    policyName = preset.calendarPolicy.name
                                    if (display.isBlank()) display = preset.displayName
                                    presetMenuOpen = false
                                })
                            }
                        }
                    }
                }
            }
            item {
                OutlinedTextField(
                    link, { link = it }, label = { Text("Link da escala (SharePoint/OneDrive)") },
                    singleLine = true, isError = !validLink, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    supportingText = {
                        Text(if (!validLink) "Use um link HTTPS do SharePoint ou OneDrive."
                        else "Deixe em branco para remover o link. Tem de abrir sem iniciar sessão.")
                    },
                    modifier = Modifier.fillMaxWidth().testTag("place-link"),
                )
            }
            item {
                OutlinedTextField(
                    exactName, { exactName = it }, label = { Text("Nome exato na escala") },
                    singleLine = true, isError = !validName,
                    supportingText = {
                        when {
                            exactName.trim().length > MAX_NAME_LENGTH -> Text("Use até $MAX_NAME_LENGTH caracteres.")
                            link.isNotBlank() && exactName.isBlank() -> Text("Indique o seu nome tal como aparece na escala.")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("place-exact-name"),
                )
                suggestions.forEachIndexed { index, suggestion ->
                    SuggestionChip(
                        onClick = { exactName = suggestion }, label = { Text(suggestion) },
                        modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget).testTag("name-suggestion-$index"),
                    )
                }
                if (availableLabels.isNotEmpty()) OutlinedButton(
                    onClick = { pickName = true },
                    modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget).testTag("pick-name-from-list"),
                ) { Text("Escolher da lista") }
            }
            item {
                Text("Pausa não paga", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                val options = listOf(null to "Automático (modelo/escala)", 0 to "Sem pausa", 30 to "30 min", 60 to "60 min")
                val savedPause = current.unpaidBreakMinutes?.takeUnless { it in listOf(0, 30, 60) }
                Column(Modifier.selectableGroup()) {
                    (options + listOfNotNull(savedPause?.let { it to "$it min" })).forEach { (minutes, title) ->
                        val selected = pause == minutes
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)
                                .selectable(selected, role = Role.RadioButton, onClick = { pause = minutes })
                                .testTag("break-${minutes ?: "auto"}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected, onClick = null)
                            Text(title, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
        }
        item { Row(Modifier.fillMaxWidth().toggleable(enabled,role=Role.Switch,onValueChange={enabled=it}).heightIn(min=ScreenSpacing.touchTarget).testTag("place-enabled"),verticalAlignment=Alignment.CenterVertically) { Switch(enabled,onCheckedChange=null); Text(if(enabled) "Local ativo" else "Local desativado",Modifier.padding(start=12.dp)) }; Text("Ao desativar, deixa de atualizar e de entrar nas consultas e totais. Os seus registos são conservados.",style=MaterialTheme.typography.bodySmall) }
        item { OutlinedTextField(display,{display=it},label={Text("Nome de apresentação")},placeholder={Text(key?.let(::label) ?: "Local")},singleLine=true,modifier=Modifier.fillMaxWidth().testTag("place-display")) }
        if (synthetic && id != null) item { SettingsRow(R.drawable.ic_person,"Nome na escala",settings.nameForSlot(id),"edit-name-$id",action=demoName) }
        if (key != null) item { SettingsRow(R.drawable.ic_euro,"Preço por hora","${euros(java.math.BigDecimal.valueOf(settings.rateAt(key,settings.month.atEndOfMonth()),2))} · ver regra e histórico","place-price-$id",action=price) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
                Text("Dias de funcionamento", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Column(Modifier.selectableGroup()) {
                    listOf(
                        OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS to "Seg–Sex (encerra fins-de-semana e feriados)",
                        OperatingCalendarPolicy.CONTINUOUS_24_7 to "Todos os dias (inclui fins-de-semana e feriados)",
                    ).forEach { (policy, title) ->
                        val selected = selectedPolicy == policy
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)
                                .selectable(selected, role = Role.RadioButton, onClick = { policyName = policy.name })
                                .testTag("policy-${policy.name}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected, onClick = null)
                            Text(title, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
        }
        item { Text("Localização",style=MaterialTheme.typography.titleLarge,modifier=Modifier.semantics { heading() }) }
        item { OutlinedTextField(address,{address=it},label={Text("Morada do estabelecimento")},minLines=2,modifier=Modifier.fillMaxWidth().testTag("place-address")) }
        item { OutlinedTextField(maps,{maps=it},label={Text("Ligação Google Maps")},supportingText={Text("Cole a ligação partilhada pelo Google Maps. Não é preciso permitir a localização do dispositivo.")},isError=!validMapsUrl(maps),modifier=Modifier.fillMaxWidth().testTag("place-maps")) }
        if(maps.isNotBlank() && validMapsUrl(maps)) item { OutlinedButton(onClick={runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,maps.trim().toUri())) }},modifier=Modifier.heightIn(min=ScreenSpacing.touchTarget)) { Text("Abrir no Maps") } }
        item { Text("Cor na aplicação",style=MaterialTheme.typography.titleLarge,modifier=Modifier.semantics { heading() }) }
        item { Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
            paletteNames.forEachIndexed { index, title ->
                val colors = paletteColors(index)
                val selected = palette == index
                Surface(
                    color = colors.background,
                    contentColor = colors.foreground,
                    shape = MaterialTheme.shapes.small,
                    border = if (selected) BorderStroke(1.dp, colors.foreground) else null,
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)
                            .selectable(selected, role = Role.RadioButton, onClick = { palette = index })
                            .padding(horizontal = ScreenSpacing.compact).testTag("palette-$index"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null)
                        Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = ScreenSpacing.compact))
                    }
                }
            }
        } }
        if (id != null) item { SettingsRow(R.drawable.ic_calendar,"Cor no Google Calendar",current.googleArgb?.let(::colorName) ?: "Usar a cor do calendário","google-color",action=google) }
        item { Text("A morada e a cor são aplicadas ao rever uma importação. Os eventos existentes exigem confirmação de alterações.",style=MaterialTheme.typography.bodySmall) }
        item {
            Button(
                onClick = {
                    val preference = current.copy(
                        enabled = enabled, name = display.trim(), address = address.trim(), mapsUrl = maps.trim(),
                        palette = palette, presetId = presetId, calendarPolicy = selectedPolicy, unpaidBreakMinutes = pause,
                    )
                    save(WorkplaceDraft(link.trim(), exactName.trim(), preference))
                },
                enabled = valid && !state.savingSources && !state.loading,
                modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("save-place"),
            ) { Text(if (!synthetic && link.isNotBlank()) "Guardar e obter escala" else "Guardar local") }
        }
        if (!synthetic && id != null && id >= 3) item {
            OutlinedButton(
                onClick = { confirmRemoval = true }, enabled = !state.savingSources && !state.loading,
                modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("remove-place"),
            ) { Text("Remover local") }
        }
        item { OutlinedButton(onClick=cancel,modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget)) { Text("Cancelar") } }
    }
    if (pickName) NamePicker(availableLabels, dismiss = { pickName = false }) {
        exactName = it
        pickName = false
    }
    if (confirmRemoval) AlertDialog(
        onDismissRequest = { confirmRemoval = false },
        title = { Text("Remover local?") },
        text = { Text("O local e o link deixam de aparecer nas definições.") },
        confirmButton = { TextButton(onClick = { confirmRemoval = false; remove() }) { Text("Remover") } },
        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Cancelar") } },
    )
}

@Composable private fun NamePicker(labels: List<String>, dismiss: () -> Unit, select: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(query, labels) {
        val tokens = foldTokens(query)
        labels.filter { label ->
            val words = foldTokens(label)
            tokens.all { token -> words.any { it.contains(token) } }
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        modifier = Modifier.testTag("name-picker-dialog"),
        title = { Text("Escolher nome na escala") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)) {
                OutlinedTextField(query, { query = it }, label = { Text("Pesquisar nome") }, singleLine = true)
                if (matches.isEmpty()) Text("Nenhum nome encontrado.")
                else LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(matches) { label ->
                        TextButton(onClick = { select(label) }, modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)) {
                            Text(label)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Cancelar") } },
    )
}
@Composable internal fun GoogleColorPicker(settings:Settings,id:Int,cancel:()->Unit,save:(PlacePreference)->Unit) {
    val context=LocalContext.current; val scope=rememberCoroutineScope(); val gateway=remember { AndroidCalendarGateway(context) }
    var targets by remember { mutableStateOf<List<Pair<CalendarDestination,List<CalendarColor>>>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }; var message by remember { mutableStateOf<String?>(null) }
    var permitted by remember { mutableStateOf(calendarPermissions(context)) }; var asked by rememberSaveable { mutableStateOf(false) }
    fun load() { if(loading) return; loading=true; scope.launch { try { targets=withContext(Dispatchers.IO) { gateway.calendars().filter(::googleWritable).distinctBy(::calendarAccount).map { it to gateway.colors(it) } }; message=null }
        catch(_:Exception) { message="Não foi possível consultar as cores. Confirme as permissões e volte a tentar." }; loading=false } }
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permitted=calendarPermissions(context); asked=true; if(permitted) load() }
    val owner=LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_RESUME) { permitted=calendarPermissions(context); if(permitted) load() } }
        owner.lifecycle.addObserver(observer); if(permitted) load()
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val current=settings.place("source-$id")
    LazyColumn(Modifier.widthIn(max=ScreenSpacing.maxWidth).fillMaxSize().testTag("google-color-list"),contentPadding=PaddingValues(ScreenSpacing.gutter),verticalArrangement=Arrangement.spacedBy(ScreenSpacing.content)) {
        item { PageTitle("Cor no Google Calendar",settings.placeName("source-$id")) }
        item { Text("A paleta depende da conta Google. A cor da aplicação é independente. Escolher uma cor não grava eventos.") }
        item { OutlinedButton(onClick={save(current.copy(googleAccount=null,googleColor=null,googleArgb=null))},modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget)) { Text("Usar a cor do calendário") } }
        if(!permitted) item { Text("É preciso acesso ao calendário para ler as cores disponíveis.")
            if(!asked) Button(onClick={launcher.launch(arrayOf(android.Manifest.permission.READ_CALENDAR,android.Manifest.permission.WRITE_CALENDAR))}) { Text("Permitir acesso ao calendário") }
            else OutlinedButton(onClick={context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,"package:${context.packageName}".toUri()))}) { Text("Abrir permissões da app") }
        }
        if(loading) item { CircularProgressIndicator() }
        message?.let { item { Text(it) } }
        if(permitted && !loading && targets.isEmpty()) item { Text("Não há contas Google com calendários elegíveis neste dispositivo.") }
        targets.forEach { (target,colors) ->
            item { Text(target.account,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold) }
            if(colors.isEmpty()) item { Text("Esta conta não disponibiliza uma paleta de eventos neste dispositivo. Pode usar a cor do calendário.") }
            colors.forEachIndexed { n,color -> item { OutlinedButton(onClick={save(current.copy(googleAccount=calendarAccount(target),googleColor=color.key,googleArgb=color.argb))},modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget)) {
                Box(Modifier.size(24.dp).background(Color(color.argb),MaterialTheme.shapes.small)); Text("${colorName(color.argb)} · ${n+1}${if(current.googleAccount==calendarAccount(target) && current.googleColor==color.key) " · selecionada" else ""}",Modifier.padding(start=12.dp))
            } } }
        }
        item { OutlinedButton(onClick=cancel,modifier=Modifier.fillMaxWidth().heightIn(min=ScreenSpacing.touchTarget)) { Text("Cancelar") } }
    }
}
