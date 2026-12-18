package escala

import java.time.LocalTime
import java.util.Locale

enum class CodeKind { WORKING, NON_WORKING, MODIFIER }

enum class OperatingCalendarPolicy {
    WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
    CONTINUOUS_24_7,
}

enum class EmploymentType {
    SERVICE_HOURLY,
    SALARIED_CONTRACT,
    MIXED,
}

/**
 * Shift or absence code definition scoped to an institution/unit preset or user override.
 * Missing start/end times or break minutes stay explicitly null (never guessed).
 */
data class ShiftCodeDefinition(
    val code: String,
    val kind: CodeKind,
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    val unpaidBreakMinutes: Int? = null,
    val label: String = "",
    val caseSensitive: Boolean = false,
) {
    init {
        require(code.isNotBlank() && '\u0000' !in code && '/' !in code && code.length <= 24)
        if (unpaidBreakMinutes != null) require(unpaidBreakMinutes >= 0)
        if (start != null && end != null) require(start != end)
    }

    val hasConfirmedTimes: Boolean get() = kind == CodeKind.WORKING && start != null && end != null
}

/**
 * Hierarchical multi-character shift code dictionary.
 * Exact NFC-normalized matches win first; case-insensitive lookup follows for entries with caseSensitive=false.
 */
data class CodeDictionary(
    val entries: List<ShiftCodeDefinition> = emptyList(),
    val allowCompoundSplit: Boolean = true,
    val mergeHandoverOverlapMinutes: Int = 0,
    val ignoreNumericHourTrainingBadge: Boolean = false,
) {
    private val exactIndex: Map<String, ShiftCodeDefinition> by lazy {
        entries.associateBy { normalizeCodeExact(it.code) }
    }
    private val foldedIndex: Map<String, ShiftCodeDefinition> by lazy {
        entries.filterNot { it.caseSensitive }.associateBy { normalizeCodeFolded(it.code) }
    }

    val isEmpty: Boolean get() = entries.isEmpty()

    fun resolve(rawCode: String): ShiftCodeDefinition? {
        val exact = normalizeCodeExact(rawCode)
        if (exact.isEmpty()) return null
        exactIndex[exact]?.let { return it }
        return foldedIndex[exact.lowercase(Locale.ROOT)]
    }

    fun workingCodes(): List<ShiftCodeDefinition> = entries.filter { it.kind == CodeKind.WORKING }

    fun modifierCodes(): List<ShiftCodeDefinition> = entries.filter { it.kind == CodeKind.MODIFIER }

    /** Creates a child dictionary where [override] definitions replace matching parent codes. */
    fun merge(override: CodeDictionary): CodeDictionary {
        val combined = LinkedHashMap<String, ShiftCodeDefinition>()
        entries.forEach { combined[normalizeCodeFolded(it.code)] = it }
        override.entries.forEach { combined[normalizeCodeFolded(it.code)] = it }
        return CodeDictionary(
            entries = combined.values.toList(),
            allowCompoundSplit = override.allowCompoundSplit,
            mergeHandoverOverlapMinutes = maxOf(mergeHandoverOverlapMinutes, override.mergeHandoverOverlapMinutes),
            ignoreNumericHourTrainingBadge = ignoreNumericHourTrainingBadge || override.ignoreNumericHourTrainingBadge,
        )
    }

    companion object {
        fun normalizeCodeExact(raw: String): String =
            java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFC)
                .replace('\u00a0', ' ')
                .trim()

        fun normalizeCodeFolded(raw: String): String =
            normalizeCodeExact(raw).lowercase(Locale.ROOT)
    }
}

/**
 * Declarative schedule preset combining Entity/Consultancy x Institution x Unit x EmploymentType.
 * Extensible for future Portuguese healthcare schedules (e.g. SNS 24 consultancy) without changing core parser code.
 */
data class SchedulePreset(
    val id: String,
    val entityId: String,
    val entityName: String,
    val institutionId: String,
    val institutionName: String,
    val unitId: String,
    val unitName: String,
    val displayName: String,
    val employmentType: EmploymentType,
    val calendarPolicy: OperatingCalendarPolicy,
    val dictionary: CodeDictionary = CodeDictionary(),
    val requireInSheetLegend: Boolean = true,
    val allowCombinedCodes: Boolean = true,
    val scopeTimeNotesToPersonRow: Boolean = false,
    val trackSubUnitBlocks: Boolean = false,
    val allowMultiMonthHeader: Boolean = false,
    val version: Int = 1,
    val defaultUnpaidBreakByCode: Map<String, Int> = emptyMap(),
    val defaultConfirmedTimesByCode: Map<String, ConfirmedTimes> = emptyMap(),
) {
    fun toSourceConfig(
        sourceId: String,
        personKey: String,
        exactName: String,
        aliases: List<String> = emptyList(),
        employeeId: String? = null,
        includeHidden: Boolean = false,
        unpaidBreakByCode: Map<String, Int> = emptyMap(),
        confirmedTimesByCode: Map<String, ConfirmedTimes> = emptyMap(),
    ): SourceConfig = SourceConfig(
        sourceId = sourceId,
        personKey = personKey,
        exactName = exactName,
        includeHidden = includeHidden,
        allowCombinedCodes = allowCombinedCodes,
        unpaidBreakByCode = defaultUnpaidBreakByCode + unpaidBreakByCode,
        confirmedTimesByCode = defaultConfirmedTimesByCode + confirmedTimesByCode,
        aliases = aliases,
        employeeId = employeeId,
        dictionary = dictionary,
        requireInSheetLegend = requireInSheetLegend,
        scopeTimeNotesToPersonRow = scopeTimeNotesToPersonRow,
        trackSubUnitBlocks = trackSubUnitBlocks,
        allowMultiMonthHeader = allowMultiMonthHeader,
    )
}

object PresetRegistry {
    const val PRECISE_ALHANDRA = "precise-alhandra"
    const val PRECISE_FORTE_DA_CASA = "precise-forte-da-casa"
    const val PRECISE_ULS_LOURES = "precise-uls-loures"
    const val IPO_LISBOA_INTERNAMENTO = "ipo-lisboa-internamento"
    const val IPO_LISBOA_HOSPITAL_DIA = "ipo-lisboa-hospital-dia"
    const val COLEGIO_PEDRO_ARRUPE = "colegio-pedro-arrupe"

    private val ipoLisboaBaseDictionary = CodeDictionary(
        entries = listOf(
            ShiftCodeDefinition("M", CodeKind.WORKING, LocalTime.of(8, 0), LocalTime.of(16, 30), 0, "Manhã (08:00–16:30)"),
            ShiftCodeDefinition("M1", CodeKind.WORKING, LocalTime.of(8, 0), LocalTime.of(16, 0), 0, "Manhã (08:00–16:00)"),
            ShiftCodeDefinition("M42", CodeKind.WORKING, LocalTime.of(8, 0), LocalTime.of(15, 30), 0, "Manhã (08:00–15:30)"),
            ShiftCodeDefinition("T1", CodeKind.WORKING, LocalTime.of(15, 30), LocalTime.of(23, 0), 0, "Tarde (15:30–23:00)"),
            ShiftCodeDefinition("N1", CodeKind.WORKING, LocalTime.of(22, 30), LocalTime.of(8, 30), 0, "Noite (22:30–08:30)"),
            ShiftCodeDefinition("D", CodeKind.NON_WORKING, label = "Descanso"),
            ShiftCodeDefinition("F", CodeKind.NON_WORKING, label = "Folga"),
            ShiftCodeDefinition("Fr", CodeKind.NON_WORKING, label = "Compensação por feriado"),
            ShiftCodeDefinition("Lf", CodeKind.NON_WORKING, label = "Férias"),
            ShiftCodeDefinition("Mt", CodeKind.NON_WORKING, label = "Maternidade"),
            ShiftCodeDefinition("GrzR", CodeKind.NON_WORKING, label = "Gravidez de Risco"),
            ShiftCodeDefinition("As", CodeKind.NON_WORKING, label = "Actividade Sindical"),
            ShiftCodeDefinition("Reab", CodeKind.MODIFIER, label = "Especialidade de Reabilitação"),
            ShiftCodeDefinition("PF", CodeKind.MODIFIER, label = "Troca a Pedido Funcionário"),
        ),
        allowCompoundSplit = true,
        mergeHandoverOverlapMinutes = 30,
        ignoreNumericHourTrainingBadge = true,
    )

    private val ipoHospitalDiaOverrides = CodeDictionary(
        entries = listOf(
            ShiftCodeDefinition("M5", CodeKind.WORKING, LocalTime.of(8, 0), LocalTime.of(15, 0), 0, "Manhã (08:00–15:00)"),
            ShiftCodeDefinition("M6", CodeKind.WORKING, LocalTime.of(8, 30), LocalTime.of(15, 30), 0, "Manhã (08:30–15:30)"),
            ShiftCodeDefinition("M9", CodeKind.WORKING, LocalTime.of(9, 0), LocalTime.of(16, 0), 0, "Manhã (09:00–16:00)"),
            ShiftCodeDefinition("M10", CodeKind.WORKING, LocalTime.of(9, 0), LocalTime.of(17, 0), 0, "Manhã (09:00–17:00)"),
            ShiftCodeDefinition("MT1", CodeKind.WORKING, LocalTime.of(8, 0), LocalTime.of(16, 0), 60, "Manhã - Tarde (08:00–16:00 · 7h)"),
            ShiftCodeDefinition("T6", CodeKind.WORKING, LocalTime.of(13, 0), LocalTime.of(20, 0), 0, "Tarde (13:00–20:00)"),
            ShiftCodeDefinition("Do", CodeKind.NON_WORKING, label = "Doença"),
            ShiftCodeDefinition("BC1", CodeKind.NON_WORKING, label = "Bolsa Compensação Atual - Dias"),
            ShiftCodeDefinition("Ndf", CodeKind.NON_WORKING, label = "Não Definida - Dias"),
            ShiftCodeDefinition("TL", CodeKind.NON_WORKING, label = "Dia de tolerância"),
            ShiftCodeDefinition("½TL½TL", CodeKind.NON_WORKING, label = "Dia de tolerância"),
            // Unconfirmed unit-specific codes (M27, MT3, LFAC, Lsv, JMéd) are intentionally omitted
            // so the parser never guesses their hours and prompts human confirmation instead.
        ),
        allowCompoundSplit = true,
        mergeHandoverOverlapMinutes = 30,
        ignoreNumericHourTrainingBadge = true,
    )

    private val ulsLouresDictionary = CodeDictionary(
        entries = listOf(
            // Confirmed by Nurse A and corroborated by workbook H.Mensais totals (M=5h, T=3h, M/T=8h).
            // Units with distinct hours (e.g. 09:00-13:00 or CAC) can override via confirmedTimesByCode.
            ShiftCodeDefinition("M", CodeKind.WORKING, LocalTime.of(8, 0), LocalTime.of(13, 0), 0, "Manhã (08:00–13:00)"),
            ShiftCodeDefinition("T", CodeKind.WORKING, LocalTime.of(14, 0), LocalTime.of(17, 0), 0, "Tarde (14:00–17:00)"),
            ShiftCodeDefinition("FE", CodeKind.NON_WORKING, label = "Férias"),
            ShiftCodeDefinition("LM", CodeKind.NON_WORKING, label = "Licença de maternidade"),
            ShiftCodeDefinition("Dç", CodeKind.NON_WORKING, label = "Doença / Baixa"),
            ShiftCodeDefinition("LC", CodeKind.NON_WORKING, label = "Licença de casamento"),
            ShiftCodeDefinition("FA", CodeKind.NON_WORKING, label = "Falta"),
            // '*' is intentionally unmapped so it remains flagged for confirmation.
        ),
        allowCompoundSplit = true,
        mergeHandoverOverlapMinutes = 0,
    )

    private val colegioPedroArrupeDictionary = CodeDictionary(
        entries = listOf(
            ShiftCodeDefinition("M", CodeKind.WORKING, LocalTime.of(9, 0), LocalTime.of(17, 0), 0, "Permanência (09:00–17:00)"),
            ShiftCodeDefinition("T*", CodeKind.WORKING, LocalTime.of(14, 0), LocalTime.of(17, 0), 0, "Tarde dividida (14:00–17:00)"),
            // M* start/end on split handover days has not been explicitly confirmed; keep null so times are never guessed.
            ShiftCodeDefinition("M*", CodeKind.WORKING, null, null, null, "Manhã dividida (horário por confirmar)"),
        ),
        allowCompoundSplit = false,
    )

    val all: List<SchedulePreset> = listOf(
        SchedulePreset(
            id = PRECISE_ALHANDRA,
            entityId = "precise",
            entityName = "Precise",
            institutionId = "uls-estuario-tejo",
            institutionName = "ULS Estuário do Tejo",
            unitId = "alhandra",
            unitName = "Alhandra",
            displayName = "Alhandra",
            employmentType = EmploymentType.SERVICE_HOURLY,
            calendarPolicy = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
            requireInSheetLegend = true,
            allowCombinedCodes = true,
            defaultUnpaidBreakByCode = mapOf("M" to 0, "T" to 0),
            defaultConfirmedTimesByCode = mapOf(
                "M" to ConfirmedTimes(LocalTime.of(9, 0), LocalTime.of(13, 0)),
                "T" to ConfirmedTimes(LocalTime.of(14, 0), LocalTime.of(17, 0)),
            ),
        ),
        SchedulePreset(
            id = PRECISE_FORTE_DA_CASA,
            entityId = "precise",
            entityName = "Precise",
            institutionId = "uls-estuario-tejo",
            institutionName = "ULS Estuário do Tejo",
            unitId = "forte-da-casa",
            unitName = "Forte da Casa",
            displayName = "Forte da Casa",
            employmentType = EmploymentType.SERVICE_HOURLY,
            calendarPolicy = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
            requireInSheetLegend = true,
            allowCombinedCodes = true,
            defaultUnpaidBreakByCode = mapOf("M" to 0, "T" to 0),
            defaultConfirmedTimesByCode = mapOf(
                "M" to ConfirmedTimes(LocalTime.of(9, 0), LocalTime.of(13, 0)),
                "T" to ConfirmedTimes(LocalTime.of(14, 0), LocalTime.of(17, 0)),
            ),
        ),
        SchedulePreset(
            id = PRECISE_ULS_LOURES,
            entityId = "precise",
            entityName = "Precise",
            institutionId = "uls-loures",
            institutionName = "ULS Loures",
            unitId = "telemedicina-ucsp",
            unitName = "Telemedicina (UCSP)",
            displayName = "ULS Loures",
            employmentType = EmploymentType.SERVICE_HOURLY,
            calendarPolicy = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
            dictionary = ulsLouresDictionary,
            requireInSheetLegend = false,
            allowCombinedCodes = true,
            scopeTimeNotesToPersonRow = true,
            trackSubUnitBlocks = true,
        ),
        SchedulePreset(
            id = IPO_LISBOA_INTERNAMENTO,
            entityId = "ipo-lisboa",
            entityName = "IPO Lisboa, EPE",
            institutionId = "ipo-lisboa",
            institutionName = "IPO Lisboa, EPE",
            unitId = "internamento",
            unitName = "Internamento",
            displayName = "IPO Lisboa · Internamento",
            employmentType = EmploymentType.SALARIED_CONTRACT,
            calendarPolicy = OperatingCalendarPolicy.CONTINUOUS_24_7,
            dictionary = ipoLisboaBaseDictionary,
            requireInSheetLegend = false,
            allowCombinedCodes = true,
            scopeTimeNotesToPersonRow = true,
            allowMultiMonthHeader = true,
        ),
        SchedulePreset(
            id = IPO_LISBOA_HOSPITAL_DIA,
            entityId = "ipo-lisboa",
            entityName = "IPO Lisboa, EPE",
            institutionId = "ipo-lisboa",
            institutionName = "IPO Lisboa, EPE",
            unitId = "hospital-de-dia",
            unitName = "Hospital de Dia / Consultas Externas",
            displayName = "IPO Lisboa · Hospital de Dia",
            employmentType = EmploymentType.SALARIED_CONTRACT,
            // Hospital de Dia also opens on Saturdays (08:30-16:00), so never drop weekend shifts silently.
            calendarPolicy = OperatingCalendarPolicy.CONTINUOUS_24_7,
            dictionary = ipoLisboaBaseDictionary.merge(ipoHospitalDiaOverrides),
            requireInSheetLegend = false,
            allowCombinedCodes = true,
            scopeTimeNotesToPersonRow = true,
            allowMultiMonthHeader = true,
        ),
        SchedulePreset(
            id = COLEGIO_PEDRO_ARRUPE,
            entityId = "colegio-pedro-arrupe",
            entityName = "Colégio Pedro Arrupe",
            institutionId = "colegio-pedro-arrupe",
            institutionName = "Colégio Pedro Arrupe",
            unitId = "enfermaria",
            unitName = "Enfermaria (Permanência)",
            displayName = "Colégio Pedro Arrupe",
            employmentType = EmploymentType.SERVICE_HOURLY,
            calendarPolicy = OperatingCalendarPolicy.WEEKDAYS_EXCLUDING_PT_HOLIDAYS,
            dictionary = colegioPedroArrupeDictionary,
            requireInSheetLegend = false,
            allowCombinedCodes = false,
            scopeTimeNotesToPersonRow = true,
        ),
        // Future extensibility point: SNS 24 consultancy preset will register here once
        // representative samples and confirmed shift/pay rules are supplied.
    )

    private val byId: Map<String, SchedulePreset> = all.associateBy { it.id }

    fun find(id: String?): SchedulePreset? = id?.let(byId::get)
}
