package pt.entreturnos.kmpproof.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import pt.entreturnos.kmpproof.AndroidFileProofStore
import pt.entreturnos.kmpproof.EntreTurnosProofApp
import pt.entreturnos.kmpproof.PickedScheduleFile
import pt.entreturnos.kmpproof.ProofController
import pt.entreturnos.kmpproof.SyntheticKmpFixture
import java.io.File

class ProofMainActivity : ComponentActivity() {
    internal lateinit var controller: ProofController
        private set

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            val fileName = resolveDisplayName(uri) ?: "escala-selecionada.xlsx"
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Não foi possível ler o ficheiro selecionado.")
            controller.stageFile(PickedScheduleFile(fileName = fileName, bytes = bytes))
        }.onFailure { err ->
            controller.reportPickerError(err.message ?: "Erro ao abrir o ficheiro selecionado.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = AndroidFileProofStore(filesDir)
        if (intent?.getBooleanExtra(EXTRA_RESET_STORAGE, false) == true) {
            store.clear()
        }
        controller = ProofController(store = store, platformLabel = "Android")
        ensureSyntheticFileSeeded()

        setContent {
            EntreTurnosProofApp(
                controller = controller,
                onPickFile = {
                    openDocumentLauncher.launch(
                        arrayOf(
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            "application/octet-stream",
                            "*/*",
                        ),
                    )
                },
                onLoadSynthetic = {
                    loadSeededSyntheticFile()
                },
            )
        }
    }

    private fun ensureSyntheticFileSeeded(): File {
        val outFile = File(filesDir, SyntheticKmpFixture.FILE_NAME)
        if (!outFile.isFile) {
            assets.open(SyntheticKmpFixture.FILE_NAME).use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return outFile
    }

    private fun loadSeededSyntheticFile() {
        runCatching {
            val file = ensureSyntheticFileSeeded()
            controller.stageFile(
                PickedScheduleFile(
                    fileName = file.name,
                    bytes = file.readBytes(),
                ),
            )
        }.onFailure { err ->
            controller.reportPickerError(err.message ?: "Erro ao ler a escala sintética local.")
        }
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    companion object {
        const val EXTRA_RESET_STORAGE = "pt.entreturnos.kmpproof.RESET_STORAGE"

        fun launchIntent(resetStorage: Boolean = false): Intent = Intent().apply {
            putExtra(EXTRA_RESET_STORAGE, resetStorage)
        }
    }
}
