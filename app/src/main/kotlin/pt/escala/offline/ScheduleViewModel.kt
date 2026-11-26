package pt.escala.offline

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import java.time.YearMonth
import java.time.LocalDate
import escala.Shift

data class ScreenState(val loading: Boolean = true, val settings: Settings = Settings(), val snapshot: Snapshot? = null, val error: String? = null, val lastReadAt: Long? = null, val refreshing: Boolean = false,
    val syncFeedback: String? = null, val syncFinishedAt: Long = 0L, val saveFailures: Int = 0, val hasOnlineSources: Boolean = false)
class ScheduleViewModel @JvmOverloads constructor(app: Application,
    private val repository: LocalRepository = LocalRepository(app),
    private val prefs: Preferences = Preferences(app)) : AndroidViewModel(app) {
    private val retry = MutableStateFlow(0)
    private val _state = MutableStateFlow(ScreenState())
    val state = _state.asStateFlow()
    val appearance = prefs.appearance.stateIn(viewModelScope, SharingStarted.Eagerly, AppAppearance.LIGHT)
    private var syncJob: Job? = null
    private var syncing = false
    private var opened = false
    init {
        viewModelScope.launch {
            var loadedRevision: Int? = null
            combine(prefs.flow, retry, ::Pair).collectLatest { (settings, revision) ->
                // Never retain a different person's results while re-filtering.
                val previous = _state.value
                val samePlaces = (1..2).all { settings.enabled("source-$it") == previous.settings.enabled("source-$it") }
                val sameSources = samePlaces && settings.scenario == previous.settings.scenario &&
                    settings.name1 == previous.settings.name1 && settings.name2 == previous.settings.name2
                if (!samePlaces) syncJob?.cancel()

                // The repository loads every month. Display and personal-record changes only reproject that snapshot.
                val canRetain = sameSources && previous.snapshot != null
                if (canRetain) {
                    _state.value = previous.copy(settings = settings)
                    if (loadedRevision == revision && previous.error == null) return@collectLatest
                } else {
                    _state.value = previous.copy(loading = true, settings = settings, snapshot = null, error = null, lastReadAt = null)
                }
                try {
                    val snapshot = repository.load(settings)
                    val hasOnlineSources = repository.hasOnlineSources()
                    val unreadable = snapshot.sources.isNotEmpty() && snapshot.sources.all { s -> s.result.warnings.any { it.code == "UNREADABLE_XLSX" } }
                    _state.update {
                        it.copy(
                            loading = false,
                            hasOnlineSources = hasOnlineSources,
                            snapshot = if (unreadable && canRetain) previous.snapshot else snapshot,
                            error = if (unreadable) "Não conseguimos ler a sua escala. Os dados guardados não foram alterados." else null,
                            lastReadAt = if (unreadable) previous.lastReadAt.takeIf { canRetain } else System.currentTimeMillis(),
                        )
                    }
                    loadedRevision = revision
                } catch (_: OfficialDataMissingException) {
                    _state.update { it.copy(loading = false, error = "Os seus dados ainda não foram preparados nesta instalação. Use a versão pessoal fornecida para consultar a sua escala.") }
                } catch (_: DemoReadException) {
                    _state.update { it.copy(loading = false, error = "Falha de leitura simulada. Os ficheiros oficiais estão intactos.") }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    _state.update { it.copy(loading = false, error = "Não conseguimos abrir a sua escala. Os dados guardados não foram alterados.") }
                }
                if (!opened) { opened = true; refresh() }
            }
        }.invokeOnCompletion { error -> if (error != null && error !is CancellationException) _state.value = ScreenState(false, error = "Não conseguimos abrir as suas definições.") }
    }
    fun demo(scenario: DemoScenario) = viewModelScope.launch { save { prefs.demo(scenario) } }
    fun setAppearance(value: AppAppearance) = viewModelScope.launch { save { prefs.setAppearance(value) } }
    fun rates(a: Long, b: Long) = viewModelScope.launch { save { prefs.rates(a, b) } }
    fun place(id: Int, value: PlacePreference) = viewModelScope.launch { save { prefs.place(id,value) } }
    fun price(id: Int?, cents: Long, from: LocalDate?, inherit: Boolean) = viewModelScope.launch { save { prefs.price(id,cents,from,inherit) } }
    fun editShift(shift: Shift, edit: ShiftEdit) = viewModelScope.launch { val settings=_state.value.settings; save { prefs.shiftEdit(shift,settings,edit) } }
    fun refresh() {
        if (syncing) return
        val settings = _state.value.settings
        if (settings.synthetic || settings.scenario == DemoScenario.READ_ERROR) {
            _state.value=_state.value.copy(syncFeedback="Dados de teste relidos",syncFinishedAt=System.currentTimeMillis()); retry.value++; return
        }
        if ((1..2).none { settings.enabled("source-$it") }) return
        syncing = true
        syncJob = viewModelScope.launch {
            val started=System.currentTimeMillis()
            val previous=_state.value.snapshot?.sources.orEmpty().associate { it.id to it.contentKey }
            _state.value = _state.value.copy(refreshing = true)
            try {
                repository.refresh(settings) { retry.update { it + 1 } }
                val result=repository.load(settings)
                val successes=result.sources.count { it.confirmedAt != null && it.confirmedAt>=started && it.fetchError==null }
                val message=when { successes==0 -> "Não foi possível atualizar"; successes<result.sources.size -> "Atualização parcial"
                    result.sources.all { previous[it.id]!=null && previous[it.id]==it.contentKey } -> "Sem alterações nas escalas"; else -> "Escalas atualizadas" }
                _state.value=_state.value.copy(syncFeedback=message,syncFinishedAt=System.currentTimeMillis())
            }
            catch (e: CancellationException) { _state.value=_state.value.copy(syncFeedback="Atualização cancelada",syncFinishedAt=System.currentTimeMillis()); throw e }
            catch (_: Exception) { _state.value=_state.value.copy(syncFeedback="Não foi possível atualizar",syncFinishedAt=System.currentTimeMillis()) }
            finally { syncing = false; _state.value = _state.value.copy(refreshing = false); retry.update { it + 1 } }
        }
    }
    fun cancelRefresh() { syncJob?.cancel() }
    fun month(month: YearMonth) = viewModelScope.launch { save { prefs.month(month) } }
    fun names(a: String, b: String) = viewModelScope.launch { save { prefs.names(a, b) } }
    private suspend fun save(action: suspend () -> Unit) {
        try { action() } catch (e: CancellationException) { throw e }
        catch (_: Exception) { _state.update { it.copy(saveFailures = it.saveFailures + 1) } }
    }
}
