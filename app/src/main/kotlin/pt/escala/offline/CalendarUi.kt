package pt.escala.offline

import android.Manifest
import android.app.Application
import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal data class CalendarUiState(val destinations: List<CalendarDestination> = emptyList(), val permission: Boolean = false,
    val loading: Boolean = false, val busy: Boolean = false, val target: CalendarDestination? = null,
    val plan: CalendarPlan? = null, val result: CalendarResult? = null, val message: String? = null, val selectedIds: Set<String> = emptySet())

internal class CalendarViewModel @JvmOverloads constructor(app: Application,
    private val importer: CalendarImporter = CalendarImporter(AndroidCalendarGateway(app), FileCalendarLinks(app.filesDir))) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(CalendarUiState())
    val state = _state.asStateFlow()
    @Volatile private var input: CalendarInput? = null
    private var allInput: CalendarInput? = null
    private var generation = 0
    private var destinationGeneration = 0
    private var stop = AtomicBoolean(false)
    fun input(value: CalendarInput) {
        if (allInput?.revision == value.revision) return
        val hadPlan = _state.value.plan != null
        if (input != null) generation++
        allInput = value
        val selected=value.candidates.map { it.id }.toSet()
        input = value.select(selected)
        val state = _state.value
        _state.value = if (state.busy) state.copy(selectedIds = selected) else state.copy(
            plan = null,
            result = null,
            target = null,
            loading = state.loading && state.target == null,
            message = if (hadPlan) "A escala mudou. Escolha o destino e reveja os horários." else null,
            selectedIds = selected
        )
    }
    fun toggle(id: String) {
        val all=allInput ?: return
        if (_state.value.busy || _state.value.loading || all.candidates.none { it.id == id }) return
        val selected=_state.value.selectedIds.let { if(id in it) it-id else it+id }
        input=all.select(selected); generation++
        val target=_state.value.target
        _state.value=_state.value.copy(selectedIds=selected,plan=null,result=null,loading=false)
        if(target!=null) choose(target)
    }
    fun destinations(permission: Boolean) {
        if (_state.value.busy) return
        generation++
        val request = ++destinationGeneration
        _state.value = CalendarUiState(permission = permission, loading = permission,selectedIds=input?.selected.orEmpty())
        if (!permission) return
        viewModelScope.launch {
            try {
                val destinations = importer.destinations()
                if (request == destinationGeneration) _state.value = _state.value.copy(destinations = destinations, loading = false)
            } catch (e: CancellationException) { throw e }
            catch (_: SecurityException) {
                if (request == destinationGeneration) _state.value = _state.value.copy(
                    permission = false, loading = false, message = "O acesso ao calendário deixou de estar disponível."
                )
            } catch (_: Exception) {
                if (request == destinationGeneration) _state.value = _state.value.copy(
                    loading = false, message = "Não conseguimos consultar os calendários deste dispositivo. Pode voltar à sua escala."
                )
            }
        }
    }
    fun choose(target: CalendarDestination, decisions: Set<String> = emptySet()) {
        val state = _state.value
        if (state.busy || !state.permission || target !in state.destinations) return
        val current = input ?: return
        val request = ++generation
        _state.value = _state.value.copy(target = target, plan = null, result = null, loading = true, message = null)
        viewModelScope.launch {
            try {
                val plan = importer.plan(current, target, decisions)
                if (request == generation && input?.revision == current.revision)
                    _state.value = _state.value.copy(plan = plan, loading = false)
            } catch (e: CancellationException) { throw e }
            catch (_: SecurityException) {
                if (request == generation) _state.value = _state.value.copy(
                    permission = false, loading = false, target = null, message = "O acesso ao calendário foi recusado ou revogado."
                )
            }
            catch (_: Exception) { if (request == generation) _state.value = _state.value.copy(loading = false, plan = null,
                message = "Não foi possível validar este destino e os eventos. Atualize a lista e reveja antes de continuar.") }
        }
    }
    fun confirm() {
        val state = _state.value
        val plan = state.plan ?: return
        if (state.busy || state.loading || plan.adds + plan.updates == 0) return
        _state.value = state.copy(busy = true, message = null)
        stop = AtomicBoolean(false)
        viewModelScope.launch {
            try {
                val result = importer.execute(plan, { input ?: plan.input.copy(available = false, revision = "closed") }, stop)
                _state.value = _state.value.copy(busy = false, plan = null, result = result)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _state.value = _state.value.copy(busy = false, plan = null,
                message = "A operação ficou por confirmar. Reveja o resultado antes de tentar novamente.") }
        }
    }
    fun cancel() { stop.set(true) }
    fun leave() {
        generation++
        destinationGeneration++
        input = null
        allInput = null
        _state.value = CalendarUiState()
    }
}

internal fun calendarInterval(f: CalendarFields): String {
    val zone = ZoneId.of(CALENDAR_ZONE)
    val a = Instant.ofEpochMilli(f.start).atZone(zone); val b = Instant.ofEpochMilli(f.end).atZone(zone)
    return "${a.toLocalTime()} – ${b.toLocalTime()}" + if (b.toLocalDate() != a.toLocalDate()) " (fim no dia seguinte, ${b.dayOfMonth}/${b.monthValue})" else ""
}

@Composable internal fun CalendarRoute(schedule: ScreenState, date: LocalDate, source: String?, back: () -> Unit,
    vm: CalendarViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val input = remember(schedule.settings, schedule.snapshot, schedule.loading, schedule.error, date, source) {
        calendarInput(schedule, date, source)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val asked = remember { context.getSharedPreferences("calendar-permission", 0) }
    var denied by remember { mutableStateOf(asked.getBoolean("asked", false)) }
    var permissionRevision by remember { mutableIntStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Two consecutive denials have equal grant results but may change the system's rationale state.
        permissionRevision++
        denied = !calendarPermissions(context)
        vm.destinations(calendarPermissions(context))
    }
    val permanentlyDenied = remember(denied, permissionRevision, state.permission) {
        denied && context.hostActivity()?.let { activity ->
            listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR).none { activity.shouldShowRequestPermissionRationale(it) }
        } == true
    }
    // Runs on each composition, before any confirmation callback can see an old schedule.
    SideEffect { vm.input(input) }
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.destinations(calendarPermissions(context))
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    val close: () -> Unit = { if (state.busy) vm.cancel() else { vm.leave(); back() } }
    BackHandler(onBack = close)
    CalendarScreen(input, state, denied, allow = {
        asked.edit { putBoolean("asked", true) }
        request.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
    }, settings = {
        context.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }, permanent = permanentlyDenied, refresh = { vm.destinations(calendarPermissions(context)) }, choose = vm::choose, confirm = vm::confirm, back = close,
        selectedIds=state.selectedIds,toggle=vm::toggle,profile=schedule.settings)
}

@Composable internal fun CalendarScreen(input: CalendarInput, state: CalendarUiState, denied: Boolean = false,
    allow: () -> Unit = {}, settings: () -> Unit = {}, permanent: Boolean = false, refresh: () -> Unit = {},
    choose: (CalendarDestination, Set<String>) -> Unit = { _, _ -> }, confirm: () -> Unit = {}, back: () -> Unit = {},
    selectedIds: Set<String>? = null, toggle: ((String) -> Unit)? = null, profile: Settings = Settings()) {
    val pt = Locale.forLanguageTag("pt-PT")
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().testTag("calendar-list").semantics { paneTitle = "Adicionar ao calendário" }, contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.content)) {
        item {
            PageTitle("Adicionar ao calendário", input.date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", pt)))
            Text(input.source?.let(profile::placeName) ?: "Todos os locais deste dia", style = MaterialTheme.typography.titleMedium)
        }
        item { Text("Cada intervalo confirmado dá origem a um evento. A conta escolhida pode sincronizar estes horários. Não são enviados nomes do perfil, valores ou ficheiros.") }
        input.notices.forEachIndexed { i, note -> item(key = "notice-$i") { Panel(warningColors()) { Text(note) } } }
        if (!input.available) item { Panel(warningColors()) { Text("A escala está a ser preparada ou não está disponível. Volte a revê-la antes de continuar.") } }
        if (input.candidates.isEmpty()) item { Text("Não há horários confirmados para adicionar neste dia. Os horários rejeitados ficam excluídos.") }
        input.candidates.forEach { c -> item(key = "preview-${c.id}") {
            CalendarPanel(source = c.source) {
                val selection = if (toggle == null) Modifier else Modifier
                    .toggleable(
                        value = c.id in selectedIds.orEmpty(),
                        enabled = !state.busy && !state.loading,
                        role = Role.Checkbox,
                        onValueChange = { toggle(c.id) },
                    )
                    .heightIn(min = ScreenSpacing.touchTarget)
                    .testTag("calendar-select-${c.id}")
                Row(Modifier.fillMaxWidth().then(selection), verticalAlignment = Alignment.CenterVertically) {
                    if (toggle != null) Checkbox(c.id in selectedIds.orEmpty(), onCheckedChange = null)
                    Column(Modifier.weight(1f).padding(start = if (toggle == null) 0.dp else ScreenSpacing.content)) {
                        Text(profile.placeName(c.source), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        c.fields?.let { Text(calendarInterval(it)) }
                    }
                }
                c.fields?.location?.takeIf { it!=profile.placeName(c.source) }?.let { Text(it) }
                c.problem?.let { SemanticBadge(it, warningColors()) }
                if (c.unknownBreak) Text("O intervalo está confirmado, mas o tempo de pausa e as horas trabalhadas estão por confirmar. Não será criada uma pausa.", style = MaterialTheme.typography.bodySmall)
            }
        } }
        item { Text("Destino Google", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
        when {
            !state.permission -> item { CalendarPanel {
                Text(if (denied) "Sem acesso ao calendário. Pode continuar a consultar turnos e ganhos." else "Para escolher o destino e evitar duplicados, permita ler e adicionar eventos no calendário.")
                if (permanent) OutlinedButton(onClick = settings, modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget)) { Text("Abrir permissões da app") }
                else Button(onClick = allow, modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget).testTag("calendar-permission")) { Text(if (denied) "Tentar permitir acesso" else "Permitir acesso ao calendário") }
            } }
            !state.loading && state.destinations.isEmpty() -> item { CalendarPanel {
                Text("Não há um calendário Google disponível para escrita e sincronização neste dispositivo. Confirme a conta e os calendários nas definições do dispositivo e volte a atualizar a lista.")
                OutlinedButton(onClick = refresh, modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget)) { Text("Atualizar lista") }
            } }
            else -> item { Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val colors = MaterialTheme.colorScheme
                state.destinations.forEach { target ->
                    val selected = state.target == target
                    Card(
                        Modifier.fillMaxWidth().selectable(selected, enabled = !state.busy && !state.loading, role = Role.RadioButton,
                            onClick = { choose(target, emptySet()) }).testTag("calendar-destination-${target.id}"),
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected) colors.primaryContainer else colors.surface,
                            contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface,
                        ),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).padding(ScreenSpacing.content),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected, onClick = null)
                            Column(Modifier.weight(1f).padding(start = ScreenSpacing.content)) {
                                Text(target.name, style = MaterialTheme.typography.titleMedium)
                                Text(target.account)
                                Text(if (selected) "Selecionado · Google" else "Google", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            } }
        }
        if (state.loading || state.busy) item {
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                CircularProgressIndicator(); Text(if (state.busy) "A guardar os eventos…" else "A validar o calendário…")
            }
        }
        state.message?.let { message -> item { Panel(warningColors()) {
            Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        } } }
        state.plan?.let { plan ->
            item { CalendarPanel {
                Text("Rever antes de confirmar", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text("${plan.adds} novos · ${plan.keeps} já adicionados · ${plan.updates} alterações · ${plan.reviews} para revisão", modifier = Modifier.testTag("calendar-counts"))
                Text("Destino: ${plan.target.name} · ${plan.target.account}")
            } }
            plan.rows.forEach { row -> item(key = "plan-${row.candidate.id}") { CalendarPanel(source = row.candidate.source) {
                Text("${profile.placeName(row.candidate.source)} · ${row.candidate.fields?.let(::calendarInterval) ?: "Horário por confirmar"}", fontWeight = FontWeight.Bold)
                when (row.action) {
                    CalendarAction.ADD -> Text("Será adicionado")
                    CalendarAction.UPDATE -> Text("Alterações do turno")
                    CalendarAction.KEEP -> SemanticBadge("Já adicionado · será mantido", successColors())
                    CalendarAction.REVIEW -> SemanticBadge("Precisa de revisão · não será gravado", warningColors())
                }
                row.before?.takeIf { row.action == CalendarAction.UPDATE }?.let {
                    Text("Anterior: ${calendarInterval(it.fields)}"); Text("Novo: ${calendarInterval(row.candidate.fields!!)}")
                    if(it.fields.location!=row.candidate.fields.location) { Text("Local anterior: ${it.fields.location}"); Text("Novo local: ${row.candidate.fields.location}") }
                    if(it.fields.title!=row.candidate.fields.title) { Text("Título anterior: ${it.fields.title}"); Text("Novo título: ${row.candidate.fields.title}") }
                    val oldMap=it.fields.description.substringAfter("\nMapa: ","")
                    if(oldMap!=row.candidate.mapUrl) { Text("Mapa anterior: ${oldMap.ifBlank { "Sem ligação" }}"); Text("Novo mapa: ${row.candidate.mapUrl.ifBlank { "Sem ligação" }}") }
                    if(it.fields.colorKey!=row.candidate.fields.colorKey) {
                        Text("Cor anterior: ${if(it.fields.colorKey==null) "Do calendário" else "${plan.colors.firstOrNull { c -> c.key==it.fields.colorKey }?.let { c -> colorName(c.argb) } ?: "Personalizada"}"}")
                        Text("Nova cor: ${if(row.candidate.fields.colorKey==null) "Do calendário" else "${plan.colors.firstOrNull { c -> c.key==row.candidate.fields.colorKey }?.let { c -> colorName(c.argb) } ?: "Personalizada"}"}")
                    }
                }
                if (row.message.isNotEmpty()) Text(row.message)
                row.decision?.let { key ->
                    Row(Modifier.fillMaxWidth().selectable(key in plan.decisions, enabled = !state.busy, role = Role.Checkbox,
                        onClick = { choose(plan.target, plan.decisions + key) }).heightIn(min = ScreenSpacing.touchTarget).testTag("calendar-decision-${row.candidate.id}")) {
                        Checkbox(key in plan.decisions, onCheckedChange = null)
                        Text(if (key.startsWith("copy:")) "Confirmo criar também neste destino, mantendo o anterior" else "Confirmei no calendário e quero criar de novo", Modifier.weight(1f).padding(8.dp))
                    }
                }
            } } }
            if (plan.adds + plan.updates > 0) item {
                Button(onClick = confirm, enabled = input.available && !state.busy && !state.loading, modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("calendar-confirm")) {
                    Text(if (plan.updates > 0) "Confirmar alterações" else "Adicionar ${plan.adds} ${if (plan.adds == 1) "turno" else "turnos"}")
                }
            }
        }
        state.result?.let { result -> item { Panel(if (result.failed > 0 || result.stale || result.cancelled || result.review > 0) warningColors() else successColors()) {
            Text("Resultado", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(result.text, Modifier.testTag("calendar-result").semantics { liveRegion = LiveRegionMode.Polite })
            Text("A gravação neste dispositivo não confirma a sincronização com o Google.")
            OutlinedButton(onClick = { state.target?.let { choose(it, emptySet()) } }, modifier = Modifier.heightIn(min = ScreenSpacing.touchTarget).testTag("calendar-retry")) { Text("Rever resultado") }
        } } }
        item { OutlinedButton(onClick = back, modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("calendar-cancel")) { Text(if (state.busy) "Interromper após este evento" else if (state.result != null) "Voltar à escala" else "Cancelar") } }
    }
}

@Composable private fun CalendarPanel(source: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Panel(palette = source?.let { placeColors(it) }, content = content)
}
