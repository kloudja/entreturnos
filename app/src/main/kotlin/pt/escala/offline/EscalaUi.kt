package pt.escala.offline

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import escala.PresetRegistry
import escala.Shift
import java.math.BigDecimal
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val pt = Locale.forLanguageTag("pt-PT")
private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", pt)
private fun titleCase(value: String) = value.replaceFirstChar { it.titlecase(pt) }
private val fullTimestampFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm", pt)
private val syncTimestampFormat = DateTimeFormatter.ofPattern("dd/MM · HH:mm", pt)
private val primaryTabs = listOf(
    Triple(0, "Início", R.drawable.ic_home),
    Triple(2, "Calendário", R.drawable.ic_calendar),
    Triple(1, "Definições", R.drawable.ic_settings)
)
private fun timestamp(value: Long) = Instant.ofEpochMilli(value).atZone(LISBON).format(fullTimestampFormat)
internal data class PlaceColors(val foreground: Color, val background: Color)
@Composable internal fun placeColors(source: String): PlaceColors {
    return paletteColors(LocalPlaceState.current.place(source).palette)
}
@Composable internal fun AppIcon(@DrawableRes id: Int, description: String? = null, tint: Color = LocalContentColor.current) {
    Icon(painterResource(id), description, Modifier.size(24.dp), tint)
}
@Composable internal fun PageTitle(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
@Composable internal fun Panel(palette: PlaceColors? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = palette?.background ?: colors.surface,
        contentColor = palette?.foreground ?: colors.onSurface
    ) {
        Column(Modifier.padding(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.content), content = content)
    }
}

@Composable private fun ScheduleHeader(
    syncText: String,
    refreshing: Boolean,
    enabled: Boolean,
    announce: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val inHome = onBack == null
    Column(modifier.fillMaxWidth().background(if (inHome) colors.background else colors.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = if (inHome) 0.dp else ScreenSpacing.gutter, vertical = ScreenSpacing.compact),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.compact)
        ) {
            if (onBack != null) IconButton(onClick = onBack) { AppIcon(R.drawable.ic_left, "Voltar") }
            Column(Modifier.weight(1f)) {
                Text("EntreTurnos", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.testTag("app-name"))
                Text(
                    syncText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("sync-status").semantics { if (announce) liveRegion = LiveRegionMode.Polite }
                )
            }
            IconButton(onClick = onRefresh, enabled = enabled, modifier = Modifier.testTag("sync-global")) {
                if (refreshing) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else AppIcon(R.drawable.ic_sync, "Atualizar escalas")
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable internal fun EscalaUi(state: ScreenState, onMonth: (YearMonth) -> Unit, onNames: (String, String) -> Unit,
    onDemo: (DemoScenario) -> Unit, onRefresh: () -> Unit, onRates: (Long, Long) -> Unit, onCancelRefresh: () -> Unit = {},
    onPlace:(Int,PlacePreference)->Unit={_,_->},onPrice:(Int?,Long,LocalDate?,Boolean)->Unit={_,_,_,_->},onShift:(Shift,ShiftEdit)->Unit={_,_->},now:Instant=Instant.now(),
    appearance: AppAppearance = AppAppearance.LIGHT, onAppearance: (AppAppearance) -> Unit = {},
    onConfigureSources: (List<ScheduleSourceInput>) -> Unit = {},
    onNameForSlot: (Int, String) -> Unit = { slot, value ->
        if (slot == 1) onNames(value, state.settings.name2) else if (slot == 2) onNames(state.settings.name1, value)
    },
    onAddPlace: (String, String?) -> Unit = { _, _ -> }) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf("main") }
    var source by rememberSaveable { mutableStateOf<String?>(null) }
    var showMonth by rememberSaveable { mutableStateOf(false) }
    var editSource by rememberSaveable { mutableIntStateOf(0) }
    var editingPlace by rememberSaveable { mutableIntStateOf(0) }
    var priceTarget by rememberSaveable { mutableIntStateOf(-1) }
    var googleColorFor by rememberSaveable { mutableIntStateOf(0) }
    var selectedShift by rememberSaveable { mutableStateOf<String?>(null) }
    val savedEditors=rememberSaveableStateHolder()
    val savedScreens = rememberSaveableStateHolder()
    var requestedCalendarDate by rememberSaveable { mutableStateOf<String?>(null) }
    var calendarPreviewMonth by rememberSaveable { mutableStateOf<String?>(null) }
    val shownCalendarMonth = calendarPreviewMonth?.let(YearMonth::parse) ?: state.settings.month
    val changeCalendarMonth: (YearMonth) -> Unit = {
        calendarPreviewMonth = null
        onMonth(it)
    }
    var calendarDay by rememberSaveable { mutableStateOf<String?>(null) }
    var calendarSource by rememberSaveable { mutableStateOf<String?>(null) }
    val calendarVm: CalendarViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val calendarState by calendarVm.state.collectAsStateWithLifecycle()
    val openCalendar: (LocalDate, String?) -> Unit = { day, place -> calendarDay = day.toString(); calendarSource = place }
    val snacks = remember { SnackbarHostState() }
    LaunchedEffect(state.saveFailures) {
        if (state.saveFailures > 0) snacks.showSnackbar("Não foi possível guardar as definições.")
    }
    var pendingNameSlot by rememberSaveable { mutableIntStateOf(0) }
    var pendingNameValue by rememberSaveable { mutableStateOf<String?>(null) }
    val currentPendingSlotName = if (pendingNameSlot > 0) state.settings.nameForSlot(pendingNameSlot) else ""
    LaunchedEffect(currentPendingSlotName, state.loading, pendingNameSlot, pendingNameValue) {
        if (pendingNameSlot > 0 && pendingNameValue != null && !state.loading && currentPendingSlotName == pendingNameValue) {
            pendingNameSlot = 0; pendingNameValue = null; snacks.showSnackbar("Nome guardado.")
        }
    }
    val back: () -> Unit = {
        when { calendarDay != null -> if (calendarState.busy) calendarVm.cancel() else { calendarVm.leave(); calendarDay = null }
            selectedShift!=null -> selectedShift=null
            googleColorFor!=0 -> googleColorFor=0
            priceTarget!=-1 -> priceTarget=-1
            editSource != 0 -> editSource = 0; showMonth -> showMonth = false
            editingPlace!=0 -> { savedEditors.removeState("place-$editingPlace"); editingPlace=0 }
            source != null -> source = null
            page == "sources" -> page = if (tab == 1) "data" else "main"
            page != "main" -> page = "main"
            else -> { tab = 0; calendarPreviewMonth = null; requestedCalendarDate = null }
        }
    }
    val tabRoot = calendarDay == null && selectedShift == null && googleColorFor == 0 && priceTarget == -1 &&
        editingPlace == 0 && !showMonth && editSource == 0 && source == null && page == "main"
    val hasBack = !tabRoot || tab != 0
    BackHandler(hasBack, back)
    var feedback by remember { mutableStateOf(false) }
    LaunchedEffect(state.syncFinishedAt) { feedback=state.syncFinishedAt>0; if(feedback) { delay(4500); feedback=false } }
    val lastUpdate = remember(state.snapshot) {
        state.snapshot?.sources.orEmpty().mapNotNull { it.confirmedAt }.minOrNull()?.let {
            "Atualização: ${Instant.ofEpochMilli(it).atZone(LISBON).format(syncTimestampFormat)}"
        } ?: "Ainda sem atualização online"
    }
    val syncText=when { state.refreshing -> "A atualizar escalas…"; feedback && state.syncFeedback!=null -> state.syncFeedback
        else -> lastUpdate }
    val canRefresh = selectedShift == null && page != "sources" && !state.loading && !state.refreshing &&
        (state.hasOnlineSources || state.settings.synthetic || state.settings.scenario == DemoScenario.READ_ERROR) &&
        !calendarState.busy && state.settings.placeSlots().any { state.settings.enabled("source-$it") }
    CompositionLocalProvider(LocalPlaceState provides state.settings.configuration()) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background, snackbarHost = { SnackbarHost(snacks) },
        topBar = {
            if (tabRoot) {
                Spacer(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).windowInsetsTopHeight(WindowInsets.safeDrawing))
            } else {
                ScheduleHeader(
                    syncText, state.refreshing, canRefresh, feedback, onRefresh,
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                    onBack = back
                )
            }
        }, bottomBar = {
            val density = LocalDensity.current
            val keyboardVisible = WindowInsets.ime.getBottom(density) > 0
            val availableWidth = LocalWindowInfo.current.containerSize.width
            val useCompactLabels = density.fontScale > 1.6f && with(density) { availableWidth.toDp() < 360.dp }
            if (calendarDay == null && !keyboardVisible) NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 0.dp
            ) {
                primaryTabs.forEach { (index, title, icon) ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = {
                            if (editingPlace != 0) savedEditors.removeState("place-$editingPlace")
                            if (index != 2) {
                                calendarPreviewMonth = null
                                requestedCalendarDate = null
                            }
                            tab = index
                            page = "main"
                            source = null
                            editSource = 0
                            showMonth = false
                            editingPlace = 0
                            priceTarget = -1
                            googleColorFor = 0
                            selectedShift = null
                        },
                        icon = { AppIcon(icon) },
                        label = {
                            if (useCompactLabels) Text(title, style = compactLabel, textAlign = TextAlign.Center)
                            else Text(title, textAlign = TextAlign.Center)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier.testTag("nav-$index")
                    )
                }
            }
        }) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets), contentAlignment = Alignment.TopCenter) {
            when {
                calendarDay != null -> CalendarRoute(state, LocalDate.parse(calendarDay), calendarSource, { calendarDay = null }, calendarVm)
                selectedShift!=null -> {
                    val shift=sourceShifts(state).firstOrNull { it.stableId==selectedShift }
                    if(shift!=null) ShiftEditor(state,shift,now,{selectedShift=null}) { onShift(shift,it); selectedShift=null }
                    else if(state.loading) CircularProgressIndicator() else Column(Modifier.padding(20.dp)) { Text("Este horário mudou. Volte à escala para rever o turno."); TextButton(onClick={selectedShift=null}) { Text("Voltar") } }
                }
                googleColorFor!=0 -> GoogleColorPicker(state.settings,googleColorFor,{googleColorFor=0}) { onPlace(googleColorFor,it); googleColorFor=0 }
                priceTarget!=-1 -> PriceEditor(state.settings,priceTarget,{priceTarget=-1}) { cents,from,inherit -> onPrice(if(priceTarget==0) null else priceTarget,cents,from,inherit); priceTarget=-1 }
                showMonth -> MonthEditor(if (tab == 2) shownCalendarMonth else state.settings.month, { showMonth = false }) {
                    if (tab == 2) changeCalendarMonth(it) else onMonth(it)
                    showMonth = false
                }
                editSource != 0 -> NameEditor(editSource, state.settings, { editSource = 0 }) { newName ->
                    pendingNameSlot = editSource; pendingNameValue = newName.trim()
                    onNameForSlot(editSource, newName); editSource = 0
                }
                editingPlace!=0 -> savedEditors.SaveableStateProvider("place-$editingPlace") { PlaceEditor(state.settings,editingPlace,back,{onPlace(editingPlace,it); savedEditors.removeState("place-$editingPlace"); editingPlace=0},{editSource=editingPlace},{priceTarget=editingPlace},{googleColorFor=editingPlace}) }
                source != null -> savedScreens.SaveableStateProvider("details-$source") {
                    WorkPlaceScreen(state, source!!, now, { selectedShift = it.stableId }, openCalendar)
                }
                page == "sources" -> SourceSettingsScreen(state, back, onConfigureSources)
                tab == 0 -> savedScreens.SaveableStateProvider("home") {
                    HomeScreen(
                        state, now, onMonth, { showMonth = true }, { source = it }, { tab = 1 },
                        { onDemo(DemoScenario.STANDARD) },
                        openDate = { date ->
                            requestedCalendarDate = date.toString()
                            calendarPreviewMonth = YearMonth.from(date).toString()
                            tab = 2
                        },
                        header = { ScheduleHeader(syncText, state.refreshing, canRefresh, feedback, onRefresh) },
                        configureSources = { page = "sources" }
                    )
                }
                tab == 2 -> savedScreens.SaveableStateProvider("shift-calendar") {
                    CalendarTab(
                        state, now, changeCalendarMonth, { showMonth = true }, { selectedShift = it.stableId }, openCalendar,
                        requestedDate = requestedCalendarDate?.let(LocalDate::parse),
                        onDateRequestHandled = { requestedCalendarDate = null },
                        month = shownCalendarMonth
                    )
                }
                page == "data" -> DataScreen(state, onRefresh, onCancelRefresh) { page = "sources" }
                page == "notices" -> PersonalNoticesScreen(state)
                page == "records" -> PrivateRecordsScreen(state) { selectedShift=it.stableId }
                page == "tests" -> TestingScreen(state, { onDemo(it); tab = 0; page = "main" })
                page == "add-place" -> AddPlaceScreen({ page = "main" }) { display, preset -> onAddPlace(display, preset); page = "main" }
                page == "appearance" -> AppearanceScreen(appearance, onAppearance)
                else -> SettingsScreen(state, appearance, { editingPlace = it }, { priceTarget=0 }, { page = it })
            }
        }
    }
    }
}

@Composable internal fun TestNotice(state: ScreenState) {
    if (state.settings.synthetic || state.settings.scenario == DemoScenario.READ_ERROR) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
            Text("Modo de teste · dados fictícios", Modifier.fillMaxWidth().padding(ScreenSpacing.content), style = MaterialTheme.typography.labelMedium)
        }
    }
}
@Composable private fun NoticeCard(note: PersonalNotice, settings: Settings) {
    Panel(warningColors()) {
        Text(settings.placeName(note.sourceId) + (note.date?.let { " · " + it.format(DateTimeFormatter.ofPattern("d MMMM", pt)) } ?: ""), style = MaterialTheme.typography.labelLarge)
        Text(note.message, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable internal fun SettingsRow(@DrawableRes icon: Int, title: String, summary: String, tag: String, tint: Color? = null, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedCard(
        onClick = action,
        colors = CardDefaults.outlinedCardColors(containerColor = colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag(tag)
    ) {
        Row(
            Modifier.padding(ScreenSpacing.content).heightIn(min = ScreenSpacing.touchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.content)
        ) {
            Surface(color = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.small) {
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { AppIcon(icon, tint = tint ?: colors.primary) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            AppIcon(R.drawable.ic_right, tint = colors.onSurfaceVariant)
        }
    }
}
@Composable private fun SettingsScreen(state: ScreenState, appearance: AppAppearance, edit: (Int) -> Unit, rates: () -> Unit, page: (String) -> Unit) {
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().testTag("settings-list"), contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { PageTitle("Definições") }
        item { SettingsRow(R.drawable.ic_settings, "Tema da app", appearance.label, "open-appearance") { page("appearance") } }
        item { Text("LOCAIS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        state.settings.placeSlots().forEach { i -> item(key = "place-slot-$i") {
            val id = if (state.settings.synthetic) "demo-$i" else "source-$i"
            SettingsRow(R.drawable.ic_files,state.settings.placeName(id),if(state.settings.enabled(id)) "Ativo · nome, preço, localização e cores" else "Desativado · dados conservados","place-settings-$i",tint=placeColors(id).foreground) { edit(i) }
        } }
        if (!state.settings.synthetic && state.settings.placeSlots().size < MAX_WORKPLACES) item {
            OutlinedButton(
                onClick = { page("add-place") },
                modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("add-place"),
            ) { Text("Adicionar local") }
        }
        item { Text("REMUNERAÇÃO", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { SettingsRow(R.drawable.ic_euro,"Preço por hora geral","${euros(BigDecimal.valueOf(rateOn(state.settings.configuration().globalRates,state.settings.month.atEndOfMonth()),2))} · usado nos locais sem preço próprio","edit-rates",action=rates) }
        item { Text("DADOS E PRIVACIDADE", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { SettingsRow(R.drawable.ic_files, "Escalas consultadas", "Origem, datas de leitura e privacidade", "open-data") { page("data") } }
        item { SettingsRow(R.drawable.ic_info, "Informações da minha escala", "Só o que afeta os seus turnos neste mês", "open-notices") { page("notices") } }
        item { SettingsRow(R.drawable.ic_calendar,"Os meus registos","Realização, notas e horas extra conservadas","open-records") { page("records") } }
        item { Text("AJUDA", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { SettingsRow(R.drawable.ic_test, "Testar situações de erro", "Demonstrações identificadas, sem alterar a sua escala", "open-tests") { page("tests") } }
    }
}

@Composable private fun AppearanceScreen(appearance: AppAppearance, select: (AppAppearance) -> Unit) {
    LazyColumn(
        Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize(),
        contentPadding = PaddingValues(ScreenSpacing.gutter),
        verticalArrangement = Arrangement.spacedBy(ScreenSpacing.content),
    ) {
        item { PageTitle("Tema da app") }
        item {
            Panel {
                Column(Modifier.selectableGroup()) {
                    AppAppearance.entries.forEach { option ->
                        val selected = option == appearance
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)
                                .selectable(selected, role = Role.RadioButton, onClick = { select(option) })
                                .testTag("appearance-${option.name}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ScreenSpacing.content),
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(option.label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}
@Composable private fun DataScreen(state: ScreenState, refresh: () -> Unit, cancel: () -> Unit, configure: () -> Unit) {
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().testTag("data-list"), contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { PageTitle("Escalas consultadas", "Os ficheiros de origem são sempre apenas de leitura.") }
        item { Panel { Text(if (state.settings.synthetic) "Está num teste com dados fictícios." else "Consulta cópias das escalas oficiais. Ao abrir a app, tentamos obter versões recentes pela internet."); Text("Os ficheiros oficiais nunca são alterados. Sem ligação, pode consultar a última cópia guardada.", style = MaterialTheme.typography.bodyMedium) } }
        if (!state.settings.synthetic && state.settings.scenario != DemoScenario.READ_ERROR) item {
            SettingsRow(R.drawable.ic_files, "Configurar fontes", "Links de leitura do SharePoint ou OneDrive", "open-sources", action = configure)
        }
        state.snapshot?.sources.orEmpty().forEach { source -> item {
            Panel {
                Text(state.settings.placeName(source.id), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                source.attemptedAt?.let { DetailValue("Última tentativa",timestamp(it)) }
                source.confirmedAt?.let { DetailValue("Origem confirmada",timestamp(it)) }
                source.downloadedAt?.let { DetailValue(if(source.confirmedAt==null) "Cópia obtida no PC" else "Cópia obtida",timestamp(it)) }
                DetailValue("Cópia no dispositivo",if (source.cachedAt > 0) timestamp(source.cachedAt) else "Ainda sem cópia legível")
                fetchMessage(source.fetchError, source.cachedAt > 0)?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            }
        } }
        item { Panel {
            Text("Obter escala mais recente", style = MaterialTheme.typography.titleMedium)
            Text("Obtém uma cópia de cada local. Se houver uma falha, mantém os dados guardados.", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = refresh, enabled = !state.loading && !state.refreshing && !state.settings.synthetic && state.hasOnlineSources, modifier = Modifier.testTag("fetch-latest")) { Text(if (state.refreshing) "A obter escalas…" else "Obter escala mais recente") }
            if (state.refreshing) TextButton(onClick = cancel) { Text("Cancelar obtenção") }
            if (!state.hasOnlineSources) Text("A obtenção online requer que as fontes estejam configuradas neste telemóvel.")
            state.lastReadAt?.let { DetailValue("Última leitura",timestamp(it)) }
        } }
    }
}

@Composable private fun AddPlaceScreen(cancel: () -> Unit, add: (String, String?) -> Unit) {
    var displayName by rememberSaveable { mutableStateOf("") }
    var presetId by rememberSaveable { mutableStateOf<String?>(PresetRegistry.PRECISE_ULS_LOURES) }
    LazyColumn(
        Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().imePadding().testTag("add-place-screen"),
        contentPadding = PaddingValues(ScreenSpacing.gutter),
        verticalArrangement = Arrangement.spacedBy(ScreenSpacing.content),
    ) {
        item { PageTitle("Adicionar local", "Escolha uma instituição pré-configurada ou crie um local personalizado.") }
        item {
            Panel {
                Text("Instituição / Unidade", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Column(Modifier.selectableGroup()) {
                    val options: List<Pair<String?, String>> = PresetRegistry.all.map { it.id to it.displayName } + (null to "Outro local (personalizado)")
                    options.forEach { (id, title) ->
                        val selected = presetId == id
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)
                                .selectable(selected, role = Role.RadioButton, onClick = { presetId = id })
                                .testTag("add-preset-${id ?: "custom"}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected, onClick = null)
                            Text(title, Modifier.padding(start = 12.dp))
                        }
                    }
                }
                OutlinedTextField(
                    displayName, { displayName = it },
                    label = { Text("Nome de apresentação (opcional)") },
                    placeholder = { Text(PresetRegistry.find(presetId)?.displayName ?: "Ex.: Hospital / Clínica") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("add-place-name"),
                )
                Button(
                    onClick = { add(displayName.trim(), presetId) },
                    enabled = displayName.length <= 80,
                    modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("confirm-add-place"),
                ) { Text("Adicionar local") }
                OutlinedButton(onClick = cancel, modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget)) { Text("Cancelar") }
            }
        }
    }
}

@Composable private fun SourceSettingsScreen(state: ScreenState, close: () -> Unit, save: (List<ScheduleSourceInput>) -> Unit) {
    val initialSaveCount = rememberSaveable { state.sourcesSaved }
    val initialCount = rememberSaveable { maxOf(2, state.sourceLinks.size, state.settings.placeSlots().maxOrNull() ?: 2) }
    var slotCount by rememberSaveable { mutableIntStateOf(initialCount) }
    val initialLinks = remember(state.sourceLinks, initialCount) {
        (0 until initialCount).map { state.sourceLinks.getOrNull(it).orEmpty() }
    }
    val initialNames = remember(state.settings, initialCount) {
        (1..initialCount).map { state.settings.nameForSlot(it) }
    }
    val initialPresets = remember(state.settings, initialCount) {
        (1..initialCount).map { state.settings.place("source-$it").presetId }
    }
    val links = remember { mutableStateListOf<String>().apply { addAll(initialLinks) } }
    val names = remember { mutableStateListOf<String>().apply { addAll(initialNames) } }
    val presets = remember { mutableStateListOf<String?>().apply { addAll(initialPresets) } }
    while (links.size < slotCount) { links.add(""); names.add(""); presets.add(if (links.size == 3) PresetRegistry.PRECISE_ULS_LOURES else null) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(state.sourcesSaved) { if (state.sourcesSaved != initialSaveCount) close() }
    val sources = (0 until slotCount).map { idx ->
        val slot = idx + 1
        val pid = presets[idx]
        ScheduleSourceInput(
            url = links[idx],
            name = names[idx],
            displayName = state.settings.place("source-$slot").name.ifBlank { PresetRegistry.find(pid)?.displayName.orEmpty() },
            presetId = pid,
        )
    }
    val changed = slotCount != initialCount ||
        (0 until initialCount).any { links[it].trim() != initialLinks[it] || presets[it] != initialPresets[it] }
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().imePadding().testTag("source-setup"),
        contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(ScreenSpacing.content)) {
        item { PageTitle("Configurar fontes", "Cole o link de leitura do ficheiro Excel (.xlsx ou .xlsb) de pelo menos um local. O link tem de abrir sem iniciar sessão.") }
        items(slotCount, key = { "source-field-${it + 1}" }) { idx ->
            val id = idx + 1
            val askName = idx >= initialNames.size || initialNames[idx].isBlank()
            SourceFields(
                id = id,
                title = state.settings.placeName("source-$id"),
                link = links[idx],
                onLink = { links[idx] = it },
                name = names[idx],
                onName = { names[idx] = it },
                presetId = presets[idx],
                onPreset = { presets[idx] = it },
                askName = askName,
                saving = state.savingSources,
            )
        }
        if (slotCount < MAX_WORKPLACES) item {
            OutlinedButton(
                onClick = { slotCount++ },
                enabled = !state.savingSources,
                modifier = Modifier.fillMaxWidth().heightIn(min = ScreenSpacing.touchTarget).testTag("add-source"),
            ) { Text("Adicionar outra fonte") }
        }
        item {
            Button(onClick = { focus.clearFocus(); save(sources) }, enabled = !state.savingSources && changed && validScheduleSources(sources),
                modifier = Modifier.testTag("save-sources")) { Text(if (state.savingSources) "A guardar…" else "Guardar e obter escalas") }
        }
    }
}

@Composable private fun SourceFields(
    id: Int,
    title: String,
    link: String,
    onLink: (String) -> Unit,
    name: String,
    onName: (String) -> Unit,
    presetId: String?,
    onPreset: (String?) -> Unit,
    askName: Boolean,
    saving: Boolean,
) {
    val invalidLink = link.isNotBlank() && !isSharePointLink(link.trim())
    var presetMenu by remember { mutableStateOf(false) }
    Panel {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Box {
            val presetLabel = PresetRegistry.find(presetId)?.displayName ?: "Legenda na folha (padrão)"
            OutlinedButton(onClick = { presetMenu = true }, enabled = !saving, modifier = Modifier.fillMaxWidth().testTag("source-preset-$id")) {
                Text("Modelo: $presetLabel")
            }
            DropdownMenu(presetMenu, onDismissRequest = { presetMenu = false }) {
                DropdownMenuItem(text = { Text("Legenda na folha (padrão)") }, onClick = { onPreset(null); presetMenu = false })
                PresetRegistry.all.forEach { preset ->
                    DropdownMenuItem(text = { Text(preset.displayName) }, onClick = { onPreset(preset.id); presetMenu = false })
                }
            }
        }
        OutlinedTextField(link, onLink, Modifier.fillMaxWidth().testTag("source-link-$id"), enabled = !saving, singleLine = true,
            label = { Text("Link do Excel") }, isError = invalidLink,
            supportingText = if (invalidLink) ({ Text("Use um link HTTPS do SharePoint ou OneDrive.") }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false))
        if (askName) OutlinedTextField(name, onName, Modifier.fillMaxWidth().testTag("source-name-$id"), enabled = !saving, singleLine = true,
            label = { Text("Nome exato na escala") }, supportingText = { Text("Como aparece no ficheiro Excel.") })
    }
}
@Composable private fun PersonalNoticesScreen(state: ScreenState) {
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().testTag("notices-list"), contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { PageTitle("A minha escala", "Informações relativas aos seus turnos de ${state.settings.month.format(monthFormat)}.") }
        val notes = personalNotices(state.snapshot, state.settings.month)
        if (notes.isEmpty()) item { Text("Não há informações adicionais sobre os seus turnos neste mês.") }
        notes.forEach { note -> item { NoticeCard(note, state.settings) } }
    }
}
@Composable private fun TestingScreen(state: ScreenState, select: (DemoScenario) -> Unit) {
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().testTag("testing-list"), contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { PageTitle("Testar situações de erro", "Os testes são fictícios e nunca alteram os ficheiros oficiais.") }
        item { Text("Para terminar, escolha Voltar à minha escala. Os preços por hora são preservados.", style = MaterialTheme.typography.bodyMedium) }
        listOf(DemoScenario.STANDARD, DemoScenario.REJECTED_DATES, DemoScenario.EMPTY, DemoScenario.READ_ERROR).forEach { scenario -> item {
            OutlinedCard(onClick = { select(scenario) }, enabled = !state.loading, modifier = Modifier.fillMaxWidth().testTag("scenario-${scenario.name}")) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (scenario == DemoScenario.STANDARD) "Voltar à minha escala" else scenario.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(scenario.description, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } }
    }
}

@Composable private fun MonthEditor(current: YearMonth, dismiss: () -> Unit, choose: (YearMonth) -> Unit) {
    var year by rememberSaveable { mutableStateOf(current.year.toString()) }
    var month by rememberSaveable { mutableIntStateOf(current.monthValue) }
    var expanded by remember { mutableStateOf(false) }
    val validYear = year.toIntOrNull()?.takeIf { it in 1900..9999 }
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().imePadding(), contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { PageTitle("Escolher mês e ano", "Escolha o mês que pretende consultar.") }
        item {
            Panel {
                Box {
                    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text(titleCase(Month.of(month).getDisplayName(TextStyle.FULL, pt))) }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        (1..12).forEach { value -> DropdownMenuItem(text = { Text(titleCase(Month.of(value).getDisplayName(TextStyle.FULL, pt))) }, onClick = { month = value; expanded = false }) }
                    }
                }
                OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, label = { Text("Ano") }, supportingText = { Text("Entre 1900 e 9999") }, isError = validYear == null, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().testTag("year-input"))
                Button(onClick = { validYear?.let { choose(YearMonth.of(it, month)) } }, enabled = validYear != null, modifier = Modifier.fillMaxWidth()) { Text("Ver mês") }
                TextButton(onClick = dismiss) { Text("Cancelar") }
            }
        }
    }
}
@Composable private fun NameEditor(source: Int, settings: Settings, dismiss: () -> Unit, save: (String) -> Unit) {
    var name by rememberSaveable(source) { mutableStateOf(settings.nameForSlot(source)) }
    val trimmed = name.trim()
    val valid = trimmed.isNotBlank() && trimmed.length <= MAX_NAME_LENGTH
    LazyColumn(Modifier.widthIn(max = ScreenSpacing.maxWidth).fillMaxSize().imePadding(), contentPadding = PaddingValues(ScreenSpacing.gutter), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { PageTitle("Nome na escala",settings.placeName(if(settings.synthetic) "demo-$source" else "source-$source")) }
        item {
            Panel {
                OutlinedTextField(name, { name = it }, label = { Text("Nome exato") }, isError = !valid, supportingText = { Text(when { trimmed.isBlank() -> "Introduza um nome."; trimmed.length > MAX_NAME_LENGTH -> "O nome pode ter no máximo $MAX_NAME_LENGTH caracteres."; else -> "Use o nome exato tal como aparece na escala." }) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("name-input"))

                Button(onClick = { save(trimmed) }, enabled = valid, modifier = Modifier.fillMaxWidth()) { Text("Guardar") }
                TextButton(onClick = dismiss) { Text("Cancelar") }
            }
        }
    }
}
