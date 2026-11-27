package pt.entreturnos.kmpproof

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

private val PT_MONTH_ABBR = listOf(
    "jan", "fev", "mar", "abr", "mai", "jun",
    "jul", "ago", "set", "out", "nov", "dez",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EntreTurnosProofApp(
    controller: ProofController,
    onPickFile: () -> Unit,
    onLoadSynthetic: () -> Unit,
) {
    val state by controller.state.collectAsState()
    val dark = isSystemInDarkTheme()

    EntreTurnosProofTheme(darkTheme = dark) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "EntreTurnos · Prova KMP-01",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                text = "Compose Multiplatform · ${state.platformLabel} · Europe/Lisbon",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.88f),
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                )
            },
            bottomBar = {
                if (state.candidate == null) {
                    NavigationBar {
                        NavigationBarItem(
                            selected = state.tab == ProofTab.IMPORT,
                            onClick = { controller.selectTab(ProofTab.IMPORT) },
                            modifier = Modifier.testTag("tab_import"),
                            icon = { Text("1", style = MaterialTheme.typography.labelLarge) },
                            label = { Text("Importar") },
                        )
                        NavigationBarItem(
                            selected = state.tab == ProofTab.SCHEDULE,
                            onClick = { controller.selectTab(ProofTab.SCHEDULE) },
                            modifier = Modifier.testTag("tab_schedule"),
                            icon = { Text("2", style = MaterialTheme.typography.labelLarge) },
                            label = { Text("Escala") },
                        )
                    }
                }
            },
        ) { innerPadding ->
            val candidate = state.candidate
            when {
                candidate != null -> PreviewScreen(
                    candidate = candidate,
                    dark = dark,
                    onCancel = controller::cancelPreview,
                    onConfirm = controller::confirmPreview,
                    modifier = Modifier.padding(innerPadding),
                )
                state.tab == ProofTab.IMPORT -> ImportTabScreen(
                    state = state,
                    onPickFile = onPickFile,
                    onLoadSynthetic = onLoadSynthetic,
                    onOpenConfirmed = { controller.selectTab(ProofTab.SCHEDULE) },
                    modifier = Modifier.padding(innerPadding),
                )
                else -> ScheduleTabScreen(
                    state = state,
                    dark = dark,
                    onGoToImport = { controller.selectTab(ProofTab.IMPORT) },
                    onClearLocal = controller::clearLocalData,
                    modifier = Modifier.padding(innerPadding),
                )
            }
        }
    }
}

@Composable
private fun ImportTabScreen(
    state: ProofUiState,
    onPickFile: () -> Unit,
    onLoadSynthetic: () -> Unit,
    onOpenConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Importação partilhada (KMP)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "Perfil sintético: ${SyntheticKmpFixture.CANONICAL_NAME} (alias: ${SyntheticKmpFixture.ALIAS_NAME}).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "Valida acentos PT, turnos noturnos, limites de mês, DST de Lisboa e códigos desconhecidos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                    )
                }
            }
        }

        item {
            Button(
                onClick = onLoadSynthetic,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .testTag("btn_load_synthetic"),
            ) {
                Text("Abrir escala sintética (KMP-01)")
            }
        }

        item {
            OutlinedButton(
                onClick = onPickFile,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .testTag("btn_pick_file"),
            ) {
                Text("Selecionar ficheiro XLSX")
            }
        }

        state.errorMessage?.let { err ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().testTag("txt_error"),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        state.statusMessage?.let { msg ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().testTag("txt_status"),
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        val confirmed = state.confirmed
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Estado local",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (confirmed == null) {
                        Text(
                            text = "Nenhuma escala confirmada no dispositivo.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("import_empty_state"),
                        )
                    } else {
                        Text(
                            text = "${confirmed.fileName} · ${confirmed.shifts.size} turnos · ${formatHours(confirmed.totalElapsedMinutes)} decorridos",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "Resumo canónico: ${confirmed.digest}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        OutlinedButton(
                            onClick = onOpenConfirmed,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Ver escala guardada")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewScreen(
    candidate: ProofCandidate,
    dark: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val record = candidate.record
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Pré-visualização da escala",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.testTag("preview_title"),
                    )
                    Text(
                        text = "Ficheiro: ${record.fileName}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "Identidade: ${record.matchedNames.joinToString(" · ").ifEmpty { record.canonicalName }}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "${record.inspectedSheets} folhas · ${record.shifts.size} turnos · ${record.totalElapsedMinutes} min (${formatHours(record.totalElapsedMinutes)}) · ${record.warnings.size} avisos",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "Resumo canónico: ${record.digest}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.testTag("preview_digest"),
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 50.dp)
                        .testTag("btn_cancel_preview"),
                ) {
                    Text("Cancelar")
                }
                Button(
                    onClick = onConfirm,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 50.dp)
                        .testTag("btn_confirm_import"),
                ) {
                    Text("Confirmar")
                }
            }
        }

        item {
            Text(
                text = "Turnos interpretados (${record.shifts.size})",
                style = MaterialTheme.typography.titleMedium,
            )
        }

        items(record.shifts, key = { it.stableId }) { shift ->
            ShiftCard(shift = shift, dark = dark)
        }

        if (record.warnings.isNotEmpty()) {
            item {
                Text(
                    text = "Avisos pessoais (${record.warnings.size})",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(record.warnings.indices.toList()) { idx ->
                WarningCard(warning = record.warnings[idx], dark = dark)
            }
        }
    }
}

@Composable
private fun ScheduleTabScreen(
    state: ProofUiState,
    dark: Boolean,
    onGoToImport: () -> Unit,
    onClearLocal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val confirmed = state.confirmed
    if (confirmed == null) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Nenhuma escala confirmada",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("schedule_empty"),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Importe e confirme uma escala no separador Importar para guardar localmente.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onGoToImport,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Ir para Importar")
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (state.restoredFromDisk) "Restaurado após reinício" else "Guardado localmente",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("persistence_badge"),
                    )
                    Text(
                        text = "${confirmed.fileName} · ${confirmed.matchedNames.joinToString(" · ")}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "${confirmed.shifts.size} turnos · ${confirmed.totalElapsedMinutes} min decorridos · ${confirmed.totalWorkedMinutes ?: "?"} min trabalhados · ${confirmed.warnings.size} avisos",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.testTag("confirmed_summary"),
                    )
                    Text(
                        text = "Resumo canónico: ${confirmed.digest}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.testTag("confirmed_digest"),
                    )
                }
            }
        }

        item {
            Text(
                text = "Turnos confirmados (${confirmed.shifts.size})",
                style = MaterialTheme.typography.titleMedium,
            )
        }

        items(confirmed.shifts, key = { it.stableId }) { shift ->
            ShiftCard(shift = shift, dark = dark)
        }

        if (confirmed.warnings.isNotEmpty()) {
            item {
                Text(
                    text = "Avisos pessoais (${confirmed.warnings.size})",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(confirmed.warnings.indices.toList()) { idx ->
                WarningCard(warning = confirmed.warnings[idx], dark = dark)
            }
        }

        item {
            OutlinedButton(
                onClick = onClearLocal,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("btn_clear_local"),
            ) {
                Text("Limpar dados locais")
            }
        }
    }
}

@Composable
private fun ShiftCard(shift: KmpShift, dark: Boolean) {
    val isOvernight = shift.endLocalDateTime.date > shift.localDate
    val isMonthBoundary = shift.endLocalDateTime.date.monthNumber != shift.localDate.monthNumber
    val isDstAdjusted = isOvernight && shift.elapsedMinutes != 240L &&
        shift.startLocalDateTime.time == LocalTime(23, 0) &&
        shift.endLocalDateTime.time == LocalTime(3, 0)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = formatPtDate(shift.localDate),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "${formatTime(shift.startLocalDateTime.time)}–${formatTime(shift.endLocalDateTime.time)}" +
                        if (isOvernight) " (+1d)" else "",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TagChip(
                    label = "${shift.elapsedMinutes} min (${formatHours(shift.elapsedMinutes)})",
                    bg = MaterialTheme.colorScheme.primaryContainer,
                    fg = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                if (shift.unpaidBreakMinutes != null && shift.unpaidBreakMinutes > 0) {
                    TagChip(
                        label = "Pausa ${shift.unpaidBreakMinutes}m · Trab ${shift.workedMinutes}m",
                        bg = MaterialTheme.colorScheme.secondaryContainer,
                        fg = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (isDstAdjusted) {
                    TagChip(
                        label = "DST Lisboa",
                        bg = if (dark) ProofStatusColors.nightBgDark else ProofStatusColors.nightBgLight,
                        fg = if (dark) ProofStatusColors.nightFgDark else ProofStatusColors.nightFgLight,
                    )
                }
                if (isMonthBoundary) {
                    TagChip(
                        label = "Limite mês",
                        bg = MaterialTheme.colorScheme.tertiaryContainer,
                        fg = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }

            val ev = shift.sourceEvidence.joinToString(", ") { "F${it.sheet}·${it.cell}" }
            Text(
                text = "Origem: $ev · ID ${shift.stableId.take(10)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WarningCard(warning: KmpParseWarning, dark: Boolean) {
    val bg = if (dark) ProofStatusColors.warningBgDark else ProofStatusColors.warningBgLight
    val fg = if (dark) ProofStatusColors.warningFgDark else ProofStatusColors.warningFgLight
    Surface(
        color = bg,
        contentColor = fg,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val dateText = warning.localDate?.let(::formatPtDate) ?: warning.month?.toString() ?: "Geral"
            Text(
                text = "$dateText · ${warningLabelPt(warning.code)}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Código: ${warning.code}" + (warning.cell?.let { " · Célula F${warning.sheet}·$it" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun TagChip(label: String, bg: Color, fg: Color) {
    Surface(
        color = bg,
        contentColor = fg,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private fun formatPtDate(date: LocalDate): String {
    val d = date.dayOfMonth.toString().padStart(2, '0')
    val m = PT_MONTH_ABBR[date.monthNumber - 1]
    return "$d $m ${date.year}"
}

private fun formatTime(time: LocalTime): String =
    "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"

private fun formatHours(minutes: Long): String {
    val h = minutes / 60
    val m = minutes % 60
    return "${h}h${m.toString().padStart(2, '0')}"
}

private fun warningLabelPt(code: String): String = when (code) {
    "UNKNOWN_OR_AMBIGUOUS_CODE" -> "Código desconhecido ou ambíguo"
    "AMBIGUOUS_LOCAL_TIME" -> "Hora local ambígua (DST Europe/Lisbon)"
    "UNREADABLE_XLSX" -> "Ficheiro XLSX ilegível"
    "PERSON_NOT_FOUND_IN_SOURCE" -> "Profissional não encontrado na escala"
    "BREAK_UNCONFIRMED" -> "Pausa não confirmada"
    else -> code
}
