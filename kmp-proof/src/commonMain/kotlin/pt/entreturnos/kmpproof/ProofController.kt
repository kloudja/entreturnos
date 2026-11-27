package pt.entreturnos.kmpproof

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ProofTab { IMPORT, SCHEDULE }

data class ProofCandidate(
    val fileName: String,
    val record: ConfirmedProofRecord,
)

data class ProofUiState(
    val tab: ProofTab = ProofTab.IMPORT,
    val platformLabel: String = "KMP",
    val confirmed: ConfirmedProofRecord? = null,
    val restoredFromDisk: Boolean = false,
    val candidate: ProofCandidate? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

class ProofController(
    private val store: ProofLocalStore,
    platformLabel: String,
    private val parser: KmpScheduleParser = KmpScheduleParser(),
    private val config: KmpSourceConfig = SyntheticKmpFixture.defaultConfig,
) {
    private val _state: MutableStateFlow<ProofUiState>
    val state: StateFlow<ProofUiState>

    init {
        val restored = store.load()?.let(ProofRecordCodec::decode)
        _state = MutableStateFlow(
            if (restored != null) {
                ProofUiState(
                    tab = ProofTab.SCHEDULE,
                    platformLabel = platformLabel,
                    confirmed = restored,
                    restoredFromDisk = true,
                    statusMessage = "Escala restaurada após reinício (${restored.fileName}).",
                )
            } else {
                ProofUiState(
                    tab = ProofTab.IMPORT,
                    platformLabel = platformLabel,
                )
            },
        )
        state = _state.asStateFlow()
    }

    fun selectTab(tab: ProofTab) {
        _state.update { it.copy(tab = tab) }
    }

    fun stageFile(file: PickedScheduleFile) {
        val parsed = parser.parseBytes(file.bytes, config)
        if (parsed.warnings.any { it.code == "UNREADABLE_XLSX" }) {
            _state.update {
                it.copy(
                    candidate = null,
                    errorMessage = "Ficheiro XLSX inválido ou corrompido (${file.fileName}). Os dados guardados foram preservados.",
                    statusMessage = null,
                )
            }
            return
        }
        val record = ConfirmedProofRecord.fromParseResult(file.fileName, config, parsed)
        _state.update {
            it.copy(
                candidate = ProofCandidate(file.fileName, record),
                errorMessage = null,
                statusMessage = "Pré-visualização pronta. Confirme para guardar localmente.",
            )
        }
    }

    fun cancelPreview() {
        _state.update {
            it.copy(
                candidate = null,
                errorMessage = null,
                statusMessage = "Pré-visualização cancelada. Nada foi guardado.",
            )
        }
    }

    fun confirmPreview() {
        val staged = _state.value.candidate ?: return
        store.save(ProofRecordCodec.encode(staged.record))
        _state.update {
            it.copy(
                tab = ProofTab.SCHEDULE,
                confirmed = staged.record,
                restoredFromDisk = false,
                candidate = null,
                errorMessage = null,
                statusMessage = "Escala confirmada e guardada localmente (${staged.record.shifts.size} turnos).",
            )
        }
    }

    fun clearLocalData() {
        store.clear()
        _state.update {
            it.copy(
                tab = ProofTab.IMPORT,
                confirmed = null,
                restoredFromDisk = false,
                candidate = null,
                errorMessage = null,
                statusMessage = "Seleção local removida.",
            )
        }
    }

    fun reportPickerError(message: String) {
        _state.update {
            it.copy(
                errorMessage = message,
                statusMessage = null,
            )
        }
    }
}
