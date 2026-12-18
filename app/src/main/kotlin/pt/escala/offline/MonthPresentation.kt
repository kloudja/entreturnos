package pt.escala.offline

import escala.Shift
import java.time.*

data class MonthCoverage(val workedDays: Int, val monthDays: Int, val percent: Int) {
    val text get() = "$workedDays de $monthDays dias do mês com turnos ($percent%)"
}
fun monthCoverage(shifts: List<Shift>, month: YearMonth): MonthCoverage {
    val days = shifts.filter { YearMonth.from(it.localDate) == month }.map { it.localDate }.distinct().size
    val total = month.lengthOfMonth()
    return MonthCoverage(days, total, (days * 100 + total / 2) / total)
}
data class PersonalNotice(val sourceId: String, val date: LocalDate?, val message: String, val incomplete: Boolean = true)
internal const val OverlapNotice = "Tem horários sobrepostos neste dia. Confirme os turnos antes de se orientar por eles."

private val breakWarningCodes = setOf("BREAK_UNCONFIRMED", "BREAK_POLICY_CONFLICT", "INVALID_BREAK")

fun personalNotices(
    snapshot: Snapshot?,
    month: YearMonth,
    sourceId: String? = null,
    placeName: (String) -> String = ::label,
): List<PersonalNotice> {
    val fetchNotices = snapshot?.sources.orEmpty().filter { it.fetchError != null && (sourceId == null || it.id == sourceId) }
        .mapNotNull { source ->
            when {
                source.cachedAt == 0L -> PersonalNotice(source.id, null, "${placeName(source.id)}: ${fetchMessage(source.fetchError, hasCopy = false)}")
                source.result.shifts.any { YearMonth.from(it.localDate) == month } -> PersonalNotice(source.id, null, "Não conseguimos obter uma versão recente desta escala. Está a consultar a última cópia guardada. Pode tentar novamente nas definições.")
                else -> null
            }
        }
    return fetchNotices + snapshot?.warnings.orEmpty().filter { it.personKey == APP_PERSON_KEY && (it.month == null || it.month == month) && (sourceId == null || it.sourceId == sourceId) }.mapNotNull { warning ->
        val isBreakWarning = warning.code in breakWarningCodes
        val message = when (warning.code) {
            "PERSON_NOT_FOUND_IN_SHEET", "PERSON_NOT_FOUND_IN_SOURCE" -> "Não encontrámos o seu nome nesta escala. Em Definições › ${placeName(warning.sourceId)}, escolha o seu nome da lista."
            "AMBIGUOUS_PERSON_MATCH" -> "Encontrámos mais do que uma linha compatível com o seu nome. Confirme a identificação nas definições."
            "POSSIBLE_ACCENT_OR_ALIAS_MATCH" -> "Não encontrámos o nome exato, mas existe um nome semelhante com outra acentuação. Confirme o nome nas definições."
            "UNREADABLE_XLSX", "UNREADABLE_PDF" -> "Não conseguimos abrir a sua escala. Os dados guardados não foram alterados."
            "PDF_REQUIRES_VISUAL_IMPORT" -> "Este PDF parece ser digitalizado (imagem) e ainda requer revisão visual ou entrada manual."
            "MISSING_DAYS" -> "Esta escala parece incompleta para o período indicado. Confirme os dias em falta com o responsável."
            "CODE_WITHOUT_VALID_DAY", "MERGED_PERSON", "PERSON_WITHOUT_HEADER", "DAY_HEADER_MISSING", "MONTH_MISSING_OR_CONFLICT" -> "Há um turno seu cuja data não conseguimos confirmar. Peça a confirmação ao responsável pela escala."
            "UNKNOWN_OR_AMBIGUOUS_CODE", "FORMULA_OR_MERGED_SHIFT", "COMBINED_CODE_UNCONFIRMED", "OVERLAPPING_COMBINATION", "AMBIGUOUS_LOCAL_TIME" -> "Há um horário seu que precisa de confirmação. Esse turno ainda não foi incluído no total."
            "UNSTRUCTURED_TIME_NOTE" -> "Não conseguimos confirmar os seus horários nesta escala. Peça a confirmação ao responsável. A parte por confirmar não foi incluída no total."
            in breakWarningCodes -> "Não sabemos se os turnos deste local têm pausa não paga (ex.: almoço). Em Definições › ${placeName(warning.sourceId)} › Pausa, escolha «Sem pausa» ou os minutos. Até lá, horas e valor ficam por confirmar."
            "CROSS_SOURCE_OVERLAP", "SHIFT_OVERLAP" -> OverlapNotice
            else -> null
        } ?: return@mapNotNull null
        PersonalNotice(warning.sourceId, warning.localDate.takeUnless { isBreakWarning }, message)
    }.distinct()
}
