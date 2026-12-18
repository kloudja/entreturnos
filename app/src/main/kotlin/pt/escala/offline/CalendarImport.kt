package pt.escala.offline

import escala.Shift
import escala.normalizeName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.time.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal const val CALENDAR_ZONE = "Europe/Lisbon"
internal const val ORIGIN_PREFIX = "Adicionado por EntreTurnos.\nReferência: "
internal fun calendarHash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal data class CalendarDestination(val id: Long, val account: String, val type: String,
    val name: String, val internalName: String, val owner: String, val access: Int, val sync: Boolean, val visible: Boolean) {
    // Display/capabilities are revalidated too, but renaming a calendar does not change its identity.
    val identity get() = calendarHash(listOf(id, account, type, internalName, owner).joinToString("\u0000"))
}
internal fun googleWritable(c: CalendarDestination) = c.type == "com.google" && c.access >= 500 && c.sync && c.visible
internal fun calendarAccount(c: CalendarDestination) = calendarHash("${c.type}\u0000${c.account}")
internal data class CalendarColor(val key: String, val argb: Int)
internal fun eventDescription(token: String, map: String) = ORIGIN_PREFIX + token + if(map.isBlank()) "" else "\nMapa: $map"

internal data class CalendarFields(val title: String, val location: String, val start: Long, val end: Long,
    val description: String = "", val zone: String = CALENDAR_ZONE, val colorKey: String? = null)
internal data class CalendarEvent(val id: Long, val calendarId: Long, val fields: CalendarFields, val safe: Boolean = true)
internal interface CalendarGateway {
    fun calendars(): List<CalendarDestination>
    fun colors(target: CalendarDestination): List<CalendarColor> = emptyList()
    fun event(id: Long): CalendarEvent?
    fun origin(description: String): List<CalendarEvent>
    fun nearby(calendarId: Long, from: Long, until: Long): List<CalendarEvent>
    fun insert(target: CalendarDestination, fields: CalendarFields): CalendarEvent
    /** Compare and set: no update if any imported field or safety flag has changed. */
    fun update(target: CalendarDestination, before: CalendarEvent, fields: CalendarFields): CalendarEvent
}
internal data class CalendarCandidate(val id: String, val group: String, val evidence: String,
    val source: String, val date: LocalDate, val fields: CalendarFields?, val problem: String? = null,
    val unknownBreak: Boolean = false, val mapUrl: String = "", val colorAccount: String? = null)
internal data class CalendarInput(val date: LocalDate, val source: String?, val candidates: List<CalendarCandidate>,
    val notices: List<String>, val revision: String, val available: Boolean = true, val selected: Set<String>? = null)
internal fun CalendarInput.select(ids: Set<String>): CalendarInput = copy(selected = ids.intersect(candidates.map { it.id }.toSet()),
    revision=calendarHash("$revision|${ids.sorted()}"))

internal fun Shift.overlaps(other: Shift): Boolean =
    stableId != other.stableId &&
        startLocalDateTime < other.endLocalDateTime && other.startLocalDateTime < endLocalDateTime

internal fun calendarInput(state: ScreenState, date: LocalDate, source: String?): CalendarInput {
    val all=sourceShifts(state)
    val shifts = all.filter { it.localDate == date && (source == null || source == it.sourceId) }
    val candidates = shifts.sortedWith(compareBy<Shift> { it.startLocalDateTime }.thenBy { it.sourceId }.thenBy { it.stableId }).map { shift ->
        val name = state.settings.nameForSource(shift.sourceId)
        val group = calendarHash(listOf(shift.sourceId, shift.personKey, normalizeName(name), date).joinToString("\u0000"))
        val evidence = shift.sourceEvidence.map { "${it.sheet}:${it.cell}:${it.header}:${it.legend}:${it.timeBasis}" }.distinct().sorted()
        val config=state.settings.place(shift.sourceId)
        val subUnit = shift.sourceEvidence.firstOrNull()?.subUnit
        val displayTitle = state.settings.placeName(shift.sourceId).let { base -> if (subUnit.isNullOrBlank()) base else "$base · $subUnit" }
        val fields = confirmedCalendarFields(shift)?.copy(title="Turno · $displayTitle",
            location=config.address.ifBlank { displayTitle }, colorKey=config.googleColor)
        val edit=resolveEdit(shift,state.settings,all)
        val overlap = all.any(shift::overlaps)
        CalendarCandidate(shift.stableId, group, if (evidence.isEmpty()) "" else calendarHash(evidence.joinToString("|")),
            shift.sourceId, date, fields, when { fields == null -> "Este horário precisa de confirmação e não será adicionado."
                edit.review -> "Há notas ou alterações suas que precisam de ligação a este horário. Reveja o turno na app."
                edit.edit?.attendance==Attendance.MISSED -> "Marcou este turno como não realizado. Não será adicionado; um evento anterior não é apagado automaticamente."
                overlap -> "Há turnos sobrepostos. Confirme os horários antes de os adicionar."; else -> null }, shift.unpaidBreakMinutes == null,
                config.mapsUrl,config.googleAccount)
    }
    val notices = personalNotices(state.snapshot, YearMonth.from(date), source).filter { it.date == null || it.date == date }.map { it.message }.distinct()
    val available = !state.loading && state.error == null && state.snapshot != null
    return CalendarInput(date, source, candidates, notices,
        calendarHash("$available|$date|$source|$candidates|$notices"), available)
}
internal fun confirmedCalendarFields(shift: Shift): CalendarFields? {
    val zone = ZoneId.of(CALENDAR_ZONE)
    val start = shift.startLocalDateTime; val end = shift.endLocalDateTime
    if (start.toLocalDate() != shift.localDate || end <= start ||
        zone.rules.getValidOffsets(start).size != 1 || zone.rules.getValidOffsets(end).size != 1) return null
    val a = start.atZone(zone).toInstant().toEpochMilli(); val b = end.atZone(zone).toInstant().toEpochMilli()
    if (b <= a) return null
    return CalendarFields("Turno · ${label(shift.sourceId)}", label(shift.sourceId), a, b)
}

/** Journal is durable BEFORE the provider call. A token is random and carries no profile/source information. */
internal data class CalendarLink(val token: String, val target: CalendarDestination, val group: String,
    val evidence: String, val stableId: String, val eventId: Long?, val imported: CalendarFields,
    val pending: CalendarFields? = null, val retired: Boolean = false)
internal interface CalendarLinkStore { fun load(): List<CalendarLink>; fun save(links: List<CalendarLink>) }
internal enum class CalendarAction { ADD, UPDATE, KEEP, REVIEW }
internal data class CalendarRow(val candidate: CalendarCandidate, val action: CalendarAction,
    val link: CalendarLink? = null, val before: CalendarEvent? = null, val message: String = "",
    val decision: String? = null)
internal data class CalendarPlan(val input: CalendarInput, val target: CalendarDestination, val rows: List<CalendarRow>, val decisions: Set<String>, val colors: List<CalendarColor> = emptyList()) {
    val adds get() = rows.count { it.action == CalendarAction.ADD }
    val updates get() = rows.count { it.action == CalendarAction.UPDATE }
    val keeps get() = rows.count { it.action == CalendarAction.KEEP }
    val reviews get() = rows.count { it.action == CalendarAction.REVIEW }
}
internal data class CalendarResult(val added: Int = 0, val updated: Int = 0, val kept: Int = 0,
    val failed: Int = 0, val review: Int = 0, val cancelled: Boolean = false, val stale: Boolean = false, val remaining: Int = 0) {
    val text get() = "$added adicionados · $updated atualizados · $kept mantidos · $failed por confirmar · $review para revisão." +
        (if (cancelled) " Operação interrompida; os eventos já gravados foram conservados." else "") +
        (if (stale) " Os dados mudaram ou deixaram de estar disponíveis. Reveja o resultado antes de continuar." else "") +
        (if (remaining > 0) " $remaining por executar." else "")
}
internal class CalendarChanged : Exception()

internal class CalendarImporter(private val gateway: CalendarGateway, private val store: CalendarLinkStore,
    private val eligible: (CalendarDestination) -> Boolean = ::googleWritable) {
    companion object { private val operationLock = Mutex() }
    suspend fun destinations(): List<CalendarDestination> = withContext(Dispatchers.IO) { gateway.calendars().filter(eligible) }
    suspend fun plan(input: CalendarInput, target: CalendarDestination, decisions: Set<String> = emptySet()): CalendarPlan =
        withContext(Dispatchers.IO) { operationLock.withLock { planLocked(input, target, decisions) } }

    private fun validTarget(target: CalendarDestination) {
        if (!eligible(target) || gateway.calendars().none { it == target && eligible(it) }) throw CalendarChanged()
    }
    private fun replace(link: CalendarLink) { store.save(store.load().filterNot { it.token == link.token } + link) }
    private fun proof(link: CalendarLink): CalendarEvent? {
        val hits = listOfNotNull(link.imported.description,link.pending?.description).distinct().flatMap(gateway::origin).distinctBy { it.id }
        val hit = hits.singleOrNull() ?: return null
        if (hit.calendarId != link.target.id || !hit.safe || gateway.calendars().none { it.identity == link.target.identity }) return null
        if (link.eventId != null && hit.id != link.eventId) return null
        return hit
    }
    private fun planLocked(input: CalendarInput, target: CalendarDestination, decisions: Set<String>): CalendarPlan {
        validTarget(target)
        if (!input.available) throw CalendarChanged()
        // Only a saved pending operation with the same random token and exact fields may be recovered.
        store.load().filter { it.pending != null && !it.retired }.forEach { link ->
            val event = proof(link)
            if (event != null && event.fields == link.pending) replace(link.copy(eventId = event.id, imported = event.fields, pending = null))
            else if (event != null && link.eventId != null && event.fields == link.imported) replace(link.copy(pending = null))
        }
        val links = store.load()
        val palette=if(input.candidates.any { (input.selected==null || it.id in input.selected) && it.fields?.colorKey!=null }) gateway.colors(target).sortedBy { it.key } else emptyList()
        val from = input.date.atStartOfDay(ZoneId.of(CALENDAR_ZONE)).toInstant().toEpochMilli()
        val until = input.date.plusDays(2).atStartOfDay(ZoneId.of(CALENDAR_ZONE)).toInstant().toEpochMilli()
        val nearby = gateway.nearby(target.id, from, until)
        val rows = input.candidates.filter { input.selected==null || it.id in input.selected }.map { c ->
            fun review(message: String, link: CalendarLink? = null, decision: String? = null) =
                CalendarRow(c, CalendarAction.REVIEW, link, message = message, decision = decision)
            if (c.problem != null || c.fields == null) return@map review(c.problem ?: "Horário por confirmar.")
            if(c.fields.colorKey!=null && (c.colorAccount!=calendarAccount(target) || palette.none { it.key==c.fields.colorKey }))
                return@map review("A cor escolhida pertence a outra conta ou deixou de estar disponível. Escolha uma cor válida nas definições do local.")
            val family = links.filter { it.group == c.group && !it.retired }
            val atTarget = family.filter { it.target.identity == target.identity }
            val exact = atTarget.filter { it.stableId == c.id }
            val possible = if (exact.isNotEmpty()) exact else atTarget.filter { it.evidence.isNotEmpty() && it.evidence == c.evidence &&
                input.candidates.count { other -> other.group == c.group && other.evidence == c.evidence } == 1 &&
                input.candidates.none { other -> other.id != c.id && other.id == it.stableId } }
            val link = possible.singleOrNull()
            if (possible.size > 1) return@map review("Há mais de uma associação possível. Reveja este turno no calendário.")
            val unlinked = nearby.filter { event -> links.none { known -> known.eventId == event.id && known.target.identity == target.identity &&
                (known.group == c.group || event.fields.title != c.fields.title) } }
            val collision = unlinked.any { it.fields.description.startsWith(ORIGIN_PREFIX) || it.fields.title == c.fields.title }
            if (link != null) {
                val event = proof(link)
                if (event == null) {
                    val byId = link.eventId?.let(gateway::event)
                    val missing = byId == null && listOfNotNull(link.imported.description,link.pending?.description).distinct().flatMap(gateway::origin).isEmpty() && !collision
                    val key = "missing:${link.token}"
                    if (missing && key in decisions) return@map CalendarRow(c, CalendarAction.ADD, link,
                        message = "Recriação confirmada; a associação anterior será conservada no histórico.")
                    return@map review(if (missing) "O evento deixou de estar disponível ou a tentativa foi interrompida. Confirme no calendário antes de criar outro."
                        else "O evento foi movido ou a sua origem já não é verificável. Reveja-o no calendário.", link, if (missing) key else null)
                }
                if (link.pending != null || event.fields != link.imported) return@map review("O evento foi alterado fora da app ou ficou uma alteração por confirmar. Será mantido sem alterações.", link)
                val desired = c.fields.copy(description = eventDescription(link.token,c.mapUrl))
                return@map CalendarRow(c, if (desired == event.fields) CalendarAction.KEEP else CalendarAction.UPDATE, link, event)
            }
            if (collision) return@map review("Já existe um evento semelhante ou uma referência sem associação privada. Confirme-o no calendário; não será alterado.")
            val unmatched = atTarget.filter { old -> input.candidates.none { other -> other.id != c.id && other.group == c.group &&
                (other.id == old.stableId || (other.evidence.isNotEmpty() && other.evidence == old.evidence &&
                    input.candidates.count { it.group == c.group && it.evidence == other.evidence } == 1)) } }
            if (unmatched.isNotEmpty()) return@map review("A escala mudou e não conseguimos identificar o intervalo anterior com segurança.")
            val elsewhere = family.filter { it.target.identity != target.identity && (it.stableId == c.id || it.evidence == c.evidence) }
            if (elsewhere.isNotEmpty()) {
                // A different account/calendar is never a silent move or a silent duplicate.
                val key = "copy:${c.id}"
                if (elsewhere.any { it.stableId != c.id || it.pending != null || proof(it)?.fields != it.imported })
                    return@map review("Há uma associação noutro calendário que precisa de revisão.")
                if (key !in decisions) return@map review("Este turno já está noutro calendário. Criar uma cópia mantém o evento anterior.", decision = key)
            }
            CalendarRow(c, CalendarAction.ADD)
        }
        return CalendarPlan(input, target, rows, decisions,palette)
    }

    suspend fun execute(plan: CalendarPlan, current: () -> CalendarInput, cancelled: AtomicBoolean): CalendarResult = withContext(Dispatchers.IO) {
        operationLock.withLock {
            var result = CalendarResult(review = plan.reviews)
            try {
                if (current().revision != plan.input.revision || planLocked(current(), plan.target, plan.decisions) != plan)
                    return@withLock result.copy(stale = true, remaining = plan.rows.size - plan.reviews)
                for (row in plan.rows) {
                    if (cancelled.get()) { result = result.copy(cancelled = true); break }
                    if (current().revision != plan.input.revision) { result = result.copy(stale = true); break }
                    if (row.action == CalendarAction.REVIEW) continue
                    try {
                        validTarget(plan.target)
                        if (row.action == CalendarAction.KEEP) {
                            if (proof(row.link!!) != row.before) throw CalendarChanged()
                            result = result.copy(kept = result.kept + 1); continue
                        }
                        // Recheck each item against current provider/local state, including sibling writes.
                        val fresh = planLocked(current(), plan.target, plan.decisions).rows.single { it.candidate.id == row.candidate.id }
                        if (fresh != row) throw CalendarChanged()
                        val token = if (row.action == CalendarAction.UPDATE) row.link!!.token else UUID.randomUUID().toString()
                        val fields = row.candidate.fields!!.copy(description = eventDescription(token,row.candidate.mapUrl))
                        val journal = if (row.action == CalendarAction.UPDATE) row.link!!.copy(stableId = row.candidate.id, evidence = row.candidate.evidence, pending = fields)
                            else CalendarLink(token, plan.target, row.candidate.group, row.candidate.evidence, row.candidate.id, null, fields, fields)
                        if (row.action == CalendarAction.ADD && row.link != null) {
                            store.save(store.load().map { if (it.token == row.link.token) it.copy(retired = true) else it } + journal)
                        } else replace(journal)
                        val written = if (row.action == CalendarAction.ADD) gateway.insert(plan.target, fields)
                            else gateway.update(plan.target, row.before!!, fields)
                        if (written.fields != fields || !written.safe || written.calendarId != plan.target.id) throw CalendarChanged()
                        // If this save fails, the prewritten token lets the next preview recover the result.
                        replace(journal.copy(eventId = written.id, imported = written.fields, pending = null))
                        if (row.action == CalendarAction.ADD) result = result.copy(added = result.added + 1)
                        else result = result.copy(updated = result.updated + 1)
                    } catch (_: Exception) { result = result.copy(failed = result.failed + 1) }
                }
            } catch (_: Exception) { result = result.copy(stale = true) }
            result.copy(remaining = plan.rows.size - result.review - result.added - result.updated - result.kept - result.failed)
        }
    }
}
