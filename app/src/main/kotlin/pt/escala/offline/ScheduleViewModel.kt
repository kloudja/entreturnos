package pt.escala.offline

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import java.time.YearMonth
import java.time.LocalDate
import escala.Shift

data class ScreenState(val loading: Boolean = true, val settings: Settings = Settings(), val snapshot: Snapshot? = null, val error: String? = null, val lastReadAt: Long? = null, val refreshing: Boolean = false,
    val syncFeedback: String? = null, val syncFinishedAt: Long = 0L, val saveFailures: Int = 0, val hasOnlineSources: Boolean = false,
    val needsSources: Boolean = false, val sourceLinks: List<String> = emptyList(), val savingSources: Boolean = false, val sourcesSaved: Int = 0)
internal data class WorkplaceDraft(val link: String, val exactName: String, val preference: PlacePreference)

class ScheduleViewModel @JvmOverloads constructor(app: Application,
    private val repository: LocalRepository = LocalRepository(app),
    private val prefs: Preferences = Preferences(app)) : AndroidViewModel(app) {
    private val retry = MutableStateFlow(0)
    private val sourceRevision = MutableStateFlow(0)
    private val _state = MutableStateFlow(ScreenState())
    val state = _state.asStateFlow()
    val appearance = prefs.appearance.stateIn(viewModelScope, SharingStarted.Eagerly, AppAppearance.LIGHT)
    private var syncJob: Job? = null
    private var syncing = false
    private var opened = false
    private var refreshAfterSave: Int? = null
    init {
        viewModelScope.launch {
            var loadedRevision: Pair<Int, Int>? = null
            combine(prefs.withSources(sourceRevision), retry, ::Pair).collectLatest { (profile, reload) ->
                val (settings, configuration) = profile
                val revision = configuration to reload
                // Never retain a different person's results while re-filtering.
                val previous = _state.value
                val slots = settings.placeSlots()
                val prevSlots = previous.settings.placeSlots()
                val samePlaces = slots == prevSlots && slots.all {
                    val id = "source-$it"
                    val place = settings.place(id)
                    val previousPlace = previous.settings.place(id)
                    place.enabled == previousPlace.enabled && place.presetId == previousPlace.presetId &&
                        place.unpaidBreakMinutes == previousPlace.unpaidBreakMinutes
                }
                val sameSources = samePlaces && settings.scenario == previous.settings.scenario &&
                    slots.all { settings.nameForSlot(it) == previous.settings.nameForSlot(it) }
                if (!samePlaces) syncJob?.cancel()

                // The repository loads every month. Display and personal-record changes only reproject that snapshot.
                val canRetain = sameSources && previous.snapshot != null && loadedRevision?.first == configuration
                if (canRetain) {
                    _state.value = previous.copy(settings = settings)
                    if (loadedRevision == revision && previous.error == null) return@collectLatest
                } else {
                    _state.value = previous.copy(loading = true, settings = settings, snapshot = null, error = null, lastReadAt = null)
                }
                try {
                    val snapshot = repository.load(settings)
                    val links = repository.sourceLinks(slots.maxOrNull() ?: 2)
                    val hasOnlineSources = links.any { it.isNotBlank() }
                    val unreadable = snapshot.sources.isNotEmpty() && snapshot.sources.all { s -> s.result.warnings.any { it.code in setOf("UNREADABLE_XLSX", "UNREADABLE_PDF", "PDF_REQUIRES_VISUAL_IMPORT") } }
                    val missingCopy = !settings.synthetic && snapshot.sources.isNotEmpty() && snapshot.sources.all { it.cachedAt == 0L }
                    _state.update {
                        it.copy(
                            loading = false,
                            hasOnlineSources = hasOnlineSources,
                            needsSources = false,
                            sourceLinks = links,
                            snapshot = if (unreadable && canRetain) previous.snapshot else snapshot,
                            error = when {
                                unreadable -> "Não conseguimos ler a sua escala. Os dados guardados não foram alterados."
                                missingCopy && snapshot.sources.any { source -> source.fetchError != null } ->
                                    "Ainda não há uma cópia da escala. Verifique a ligação e consulte as definições do local."
                                else -> null
                            },
                            lastReadAt = if (unreadable || missingCopy) previous.lastReadAt.takeIf { canRetain } else System.currentTimeMillis(),
                        )
                    }
                    loadedRevision = revision
                } catch (_: OfficialDataMissingException) {
                    _state.update { it.copy(loading = false, needsSources = true, hasOnlineSources = false, sourceLinks = emptyList()) }
                } catch (_: DemoReadException) {
                    _state.update { it.copy(loading = false, needsSources = false, error = "Falha de leitura simulada. Os ficheiros oficiais estão intactos.") }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    _state.update { it.copy(loading = false, error = "Não conseguimos abrir a sua escala. Os dados guardados não foram alterados.") }
                }
                if (!_state.value.savingSources && configuration >= (refreshAfterSave ?: 0) &&
                    !opened && !settings.synthetic && settings.scenario != DemoScenario.READ_ERROR && _state.value.hasOnlineSources
                ) {
                    refreshAfterSave = null
                    opened = true
                    refresh()
                }
            }
        }.invokeOnCompletion { error -> if (error != null && error !is CancellationException) _state.value = ScreenState(false, error = "Não conseguimos abrir as suas definições.") }
    }
    fun demo(scenario: DemoScenario) = viewModelScope.launch { save { prefs.demo(scenario) } }
    fun setAppearance(value: AppAppearance) = viewModelScope.launch { save { prefs.setAppearance(value) } }
    fun rates(a: Long, b: Long) = viewModelScope.launch { save { prefs.rates(a, b) } }
    fun place(id: Int, value: PlacePreference) = viewModelScope.launch { save { prefs.place(id, value) } }
    fun price(id: Int?, cents: Long, from: LocalDate?, inherit: Boolean) = viewModelScope.launch { save { prefs.price(id, cents, from, inherit) } }
    fun editShift(shift: Shift, edit: ShiftEdit) = viewModelScope.launch { val settings = _state.value.settings; save { prefs.shiftEdit(shift, settings, edit) } }

    internal suspend fun personLabelsForSlot(slot: Int): List<String> = repository.personLabels(slot)

    internal fun saveWorkplace(slot: Int?, draft: WorkplaceDraft, triggerRefresh: Boolean = true) {
        val state = _state.value
        val targetSlot = slot ?: nextWorkplaceSlot(state.settings, state.sourceLinks) ?: return
        saveWorkplaceChange {
            validatePlace(draft.preference.copy(exactName = draft.exactName.trim()))
            updateWorkplaceConfiguration(
                updateSource = { repository.saveWorkplaceSlot(targetSlot, draft) },
                updatePreferences = { prefs.saveWorkplace(targetSlot, draft.preference, draft.exactName) },
            )
            if (draft.link.isNotBlank()) {
                opened = !triggerRefresh
                refreshAfterSave = if (triggerRefresh) sourceRevision.value + 1 else null
            }
        }
    }

    internal fun removeWorkplace(slot: Int) = saveWorkplaceChange {
        updateWorkplaceConfiguration(
            updateSource = { repository.clearWorkplaceSlot(slot) },
            updatePreferences = { prefs.removePlace(slot) },
        )
    }

    private suspend fun updateWorkplaceConfiguration(
        updateSource: suspend () -> Unit,
        updatePreferences: suspend () -> Unit,
    ) {
        val previousConfig = repository.backupConfig()
        updateSource()
        try {
            updatePreferences()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { repository.restoreConfig(previousConfig) }
                .onFailure { e.addSuppressed(it) }
            throw e
        }
    }

    private fun saveWorkplaceChange(change: suspend () -> Unit) {
        if (_state.value.savingSources || _state.value.loading) return
        _state.update { it.copy(savingSources = true) }
        viewModelScope.launch {
            try {
                syncJob?.cancelAndJoin()
                change()
                _state.update {
                    it.copy(
                        loading = true, snapshot = null, lastReadAt = null,
                        sourcesSaved = it.sourcesSaved + 1, syncFeedback = null, syncFinishedAt = 0L,
                    )
                }
                sourceRevision.update { it + 1 }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _state.update { it.copy(saveFailures = it.saveFailures + 1) } }
            finally { _state.update { it.copy(savingSources = false) } }
        }
    }

    internal fun configureSources(sources: List<ScheduleSourceInput>) {
        if (_state.value.savingSources || !validScheduleSources(sources)) return
        _state.update { it.copy(savingSources = true) }
        viewModelScope.launch {
            try {
                syncJob?.cancelAndJoin()
                repository.configureSources(sources)
                prefs.syncConfiguredSources(sources)
                opened = false
                _state.update { it.copy(loading = true, needsSources = false, snapshot = null, lastReadAt = null, syncFeedback = null, syncFinishedAt = 0L, sourcesSaved = it.sourcesSaved + 1) }
                sourceRevision.update { it + 1 }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _state.update { it.copy(saveFailures = it.saveFailures + 1) } }
            finally { _state.update { it.copy(savingSources = false) } }
        }
    }

    fun refresh() {
        if (syncing || _state.value.savingSources) return
        val settings = _state.value.settings
        if (settings.synthetic || settings.scenario == DemoScenario.READ_ERROR) {
            _state.value = _state.value.copy(syncFeedback = "Dados de teste relidos", syncFinishedAt = System.currentTimeMillis()); retry.value++; return
        }
        if (!_state.value.hasOnlineSources || settings.placeSlots().none { settings.enabled("source-$it") }) return
        syncing = true
        syncJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            val previous = _state.value.snapshot?.sources.orEmpty().associate { it.id to it.contentKey }
            _state.value = _state.value.copy(refreshing = true)
            try {
                repository.refresh(settings) { retry.update { it + 1 } }
                val result = repository.load(settings)
                val successes = result.sources.count { it.confirmedAt != null && it.confirmedAt >= started && it.fetchError == null }
                val message = when {
                    successes == 0 -> "Não foi possível atualizar"
                    successes < result.sources.size -> "Atualização parcial"
                    result.sources.all { previous[it.id] != null && previous[it.id] == it.contentKey } -> "Sem alterações nas escalas"
                    else -> "Escalas atualizadas"
                }
                _state.value = _state.value.copy(syncFeedback = message, syncFinishedAt = System.currentTimeMillis())
            }
            catch (e: CancellationException) { _state.value = _state.value.copy(syncFeedback = "Atualização cancelada", syncFinishedAt = System.currentTimeMillis()); throw e }
            catch (_: Exception) { _state.value = _state.value.copy(syncFeedback = "Não foi possível atualizar", syncFinishedAt = System.currentTimeMillis()) }
            finally { syncing = false; _state.value = _state.value.copy(refreshing = false); retry.update { it + 1 } }
        }
    }
    fun cancelRefresh() { syncJob?.cancel() }
    fun month(month: YearMonth) = viewModelScope.launch { save { prefs.month(month) } }
    fun names(a: String, b: String) = viewModelScope.launch { save { prefs.names(a, b) } }
    fun nameForSlot(slot: Int, name: String) = viewModelScope.launch { save { prefs.nameForSlot(slot, name) } }
    private suspend fun save(action: suspend () -> Unit) {
        try { action() } catch (e: CancellationException) { throw e }
        catch (_: Exception) { _state.update { it.copy(saveFailures = it.saveFailures + 1) } }
    }
}
