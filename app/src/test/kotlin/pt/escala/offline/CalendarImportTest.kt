package pt.escala.offline

import escala.*
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*
import java.time.*
import java.util.concurrent.atomic.AtomicBoolean

internal fun testDestination(id: Long = 1, account: String = "conta-$id@example.invalid") =
    CalendarDestination(id, account, "com.google", "Turnos", "calendar-$id", account, 700, true, true)
internal class MemoryCalendarLinks : CalendarLinkStore {
    var links = emptyList<CalendarLink>(); var saves = 0; var failAt = -1
    override fun load() = links.toList()
    override fun save(links: List<CalendarLink>) { saves++; if (saves == failAt) error("STORAGE_FAILURE"); this.links = links.toList() }
}
internal class FakeCalendarGateway : CalendarGateway {
    var targets = listOf(testDestination(), testDestination(2))
    val events = mutableMapOf<Long, CalendarEvent>()
    var writes = 0; var updates = 0; var reject = false; var absent = false; var failWriteAt = -1
    var palette=emptyList<CalendarColor>()
    override fun colors(target:CalendarDestination)=palette
    var afterWrite: () -> Unit = {}; var beforeUpdate: () -> Unit = {}
    private fun access() { if (reject) throw SecurityException(); if (absent) error("NO_PROVIDER") }
    override fun calendars(): List<CalendarDestination> { access(); return targets }
    override fun event(id: Long): CalendarEvent? { access(); return events[id] }
    override fun origin(description: String): List<CalendarEvent> { access(); return events.values.filter { it.fields.description == description } }
    override fun nearby(calendarId: Long, from: Long, until: Long): List<CalendarEvent> { access(); return events.values.filter { it.calendarId == calendarId && it.fields.start < until && it.fields.end > from } }
    override fun insert(target: CalendarDestination, fields: CalendarFields): CalendarEvent {
        access(); writes++; if (writes == failWriteAt) error("INSERT_FAILED")
        return CalendarEvent((events.keys.maxOrNull() ?: 0) + 1, target.id, fields).also { events[it.id] = it; afterWrite() }
    }
    override fun update(target: CalendarDestination, before: CalendarEvent, fields: CalendarFields): CalendarEvent {
        access(); beforeUpdate(); if (events[before.id] != before) throw CalendarChanged()
        updates++; return before.copy(fields = fields).also { events[it.id] = it; afterWrite() }
    }
}
internal fun testShift(date: LocalDate = LocalDate.of(2032, 5, 7), start: String = "08:15", end: String = "12:45",
    source: String = "source-1", cell: String = "B4", legend: String = "A20", unknownBreak: Boolean = false): Shift {
    val a = date.atTime(LocalTime.parse(start)); var b = date.atTime(LocalTime.parse(end)); if (b <= a) b = b.plusDays(1)
    val mins = Duration.between(a.atZone(ZoneId.of(CALENDAR_ZONE)), b.atZone(ZoneId.of(CALENDAR_ZONE))).toMinutes()
    return Shift(source, APP_PERSON_KEY, date, a, b, mins, if (unknownBreak) null else 7, if (unknownBreak) null else mins - 7,
        "CONFIRMED", listOf(Evidence(1, cell, "B3", legend)), calendarHash("$source|$date|$start|$end"))
}
internal fun testInput(vararg shifts: Shift, source: String? = null, name: String = "Pessoa Exemplo"): CalendarInput {
    val snapshot = Snapshot(shifts.groupBy { it.sourceId }.map { (id, entries) -> SourceData(id, ParseResult(entries, emptyList(), 1, 1), 1) })
    return calendarInput(ScreenState(false, Settings(name, name, YearMonth.of(2032, 5)), snapshot), shifts.first().localDate, source)
}

/** Pure JVM reconciliation tests: no Android provider, account or calendar is accessed. */
class CalendarImportTest {
    private val gateway = FakeCalendarGateway()
    private val store = MemoryCalendarLinks()
    private val importer = CalendarImporter(gateway, store)
    private val target = testDestination()
    private val input = testInput(testShift())
    private suspend fun write(value: CalendarInput = input, dest: CalendarDestination = target): CalendarResult {
        val plan = importer.plan(value, dest)
        return importer.execute(plan, { value }, AtomicBoolean(false))
    }
    @Test fun onlyWritableVisibleSyncedGoogleAndDistinctAccounts() = runBlocking {
        gateway.targets = listOf(target, testDestination(2), target.copy(id = 3, type = "LOCAL"), target.copy(id = 4, access = 200),
            target.copy(id = 5, sync = false), target.copy(id = 6, visible = false), target.copy(id = 7, type = "com.google.fake"))
        assertEquals(listOf(target, testDestination(2)), importer.destinations())
        assertEquals(0, gateway.writes)
    }
    @Test fun noDestinationAndNoProviderAndDeniedPermission() = runBlocking {
        gateway.targets = emptyList(); assertTrue(importer.destinations().isEmpty())
        gateway.absent = true; assertTrue(runCatching { importer.destinations() }.isFailure)
        gateway.absent = false; gateway.reject = true
        assertTrue(runCatching { importer.destinations() }.exceptionOrNull() is SecurityException)
    }
    @Test fun previewAndCancelNeverWrite() = runBlocking {
        val plan = importer.plan(input, target)
        assertEquals(1, plan.adds); assertEquals(0, gateway.writes); assertTrue(store.links.isEmpty())
        val result = importer.execute(plan, { input }, AtomicBoolean(true))
        assertTrue(result.cancelled); assertEquals(0, gateway.writes)
    }
    @Test fun firstImportThenNoOpAcrossRestart() = runBlocking {
        assertEquals(1, write().added)
        val restarted = CalendarImporter(gateway, store)
        val plan = restarted.plan(input, target)
        assertEquals(1, plan.keeps)
        assertEquals(1, restarted.execute(plan, { input }, AtomicBoolean(false)).kept)
        assertEquals(1, gateway.writes); assertEquals(0, gateway.updates)
        assertTrue(gateway.events.values.single().fields.description.startsWith(ORIGIN_PREFIX))
    }
    @Test fun fullMonthAndPlaceShareTheSameIdentityAndOnlySelectedDayPlaceWrites() = runBlocking {
        val a = testShift(); val b = testShift(start = "14:00", end = "17:00", source = "source-2")
        val day = testInput(a, b, testShift(date = a.localDate.plusDays(1)))
        val place = testInput(a, b, source = "source-1")
        assertEquals(1, write(place).added)
        val plan = importer.plan(day, target)
        assertEquals(1, plan.keeps); assertEquals(1, plan.adds)
        assertEquals(1, importer.execute(plan, { day }, AtomicBoolean(false)).added)
        assertEquals(2, gateway.events.size)
    }
    @Test fun concurrentConfirmationAndIndependentImportersDoNotDuplicate() = runBlocking {
        val plan = importer.plan(input, target)
        val other = CalendarImporter(gateway, store)
        awaitAll(async(Dispatchers.Default) { importer.execute(plan, { input }, AtomicBoolean(false)) },
            async(Dispatchers.Default) { other.execute(plan, { input }, AtomicBoolean(false)) })
        assertEquals(1, gateway.writes); assertEquals(1, gateway.events.size)
    }
    @Test fun changedStableIdUsesUnambiguousEvidenceAndShowsPreviousTime() = runBlocking {
        write()
        val changed = testInput(testShift(start = "08:24", end = "12:37"))
        assertNotEquals(input.candidates.single().id, changed.candidates.single().id)
        val plan = importer.plan(changed, target)
        assertEquals(1, plan.updates); assertNotNull(plan.rows.single().before)
        assertEquals(1, importer.execute(plan, { changed }, AtomicBoolean(false)).updated)
        assertEquals(1, gateway.events.size); assertEquals(1, importer.plan(changed, target).keeps)
    }
    @Test fun ambiguousEvidenceAndUnmatchedOldIntervalsRequireReview() = runBlocking {
        val two = testInput(testShift(), testShift(start = "14:00", end = "18:00"))
        write(two)
        val changed = testInput(testShift(start = "08:00"), testShift(start = "14:15", end = "18:00"))
        assertEquals(2, importer.plan(changed, target).reviews)
        val movedCell = testInput(testShift(start = "08:00", cell = "C6"))
        assertEquals(1, importer.plan(movedCell, target).reviews); assertEquals(0, gateway.updates)
    }
    @Test fun distinctPeriodsWithDistinctEvidenceCanBeReconciledSeparately() = runBlocking {
        write(testInput(testShift(), testShift(start = "14:00", end = "18:00", legend = "A21")))
        val changed = testInput(testShift(start = "08:30"), testShift(start = "14:00", end = "18:00", legend = "A21"))
        val plan = importer.plan(changed, target)
        assertEquals(1, plan.updates); assertEquals(1, plan.keeps)
        assertEquals(1, importer.execute(plan, { changed }, AtomicBoolean(false)).updated)
    }
    @Test fun homonymousExternalEventIsNeverAdoptedOrModified() = runBlocking {
        gateway.events[99] = CalendarEvent(99, target.id, input.candidates.single().fields!!)
        val plan = importer.plan(input, target)
        assertEquals(1, plan.reviews); write()
        assertEquals(0, gateway.updates); assertEquals(0, gateway.writes)
    }
    @Test fun externalEditAndMoveAndReusedNumericIdAreProtected() = runBlocking {
        write(); val old = gateway.events.values.single()
        gateway.events[old.id] = old.copy(fields = old.fields.copy(start = old.fields.start + 60000))
        assertEquals(1, importer.plan(input, target).reviews)
        gateway.events[old.id] = old.copy(calendarId = 2)
        assertEquals(1, importer.plan(input, target).reviews)
        gateway.events[old.id] = old.copy(fields = old.fields.copy(description = "Evento de outra app"))
        assertNull(importer.plan(input, target).rows.single().decision)
        assertEquals(0, gateway.updates)
    }
    @Test fun deletedEventNeedsExplicitRecreationAndThenIsIdempotent() = runBlocking {
        write(); gateway.events.clear()
        val review = importer.plan(input, target)
        val key = review.rows.single().decision!!
        assertEquals(1, review.reviews)
        val approved = importer.plan(input, target, setOf(key))
        assertEquals(1, approved.adds)
        assertEquals(1, importer.execute(approved, { input }, AtomicBoolean(false)).added)
        assertEquals(1, importer.plan(input, target).keeps)
    }
    @Test fun missingPrivateAssociationDoesNotAdoptProviderMarker() = runBlocking {
        write(); store.links = emptyList()
        assertEquals(1, importer.plan(input, target).reviews); assertEquals(1, gateway.writes)
    }
    @Test fun changedDestinationRequiresExplicitCopyAndPreservesOriginal() = runBlocking {
        write()
        val other = testDestination(2)
        val plan = importer.plan(input, other)
        assertEquals(1, plan.reviews)
        val approved = importer.plan(input, other, setOf(plan.rows.single().decision!!))
        assertEquals(1, importer.execute(approved, { input }, AtomicBoolean(false)).added)
        assertEquals(setOf(1L, 2L), gateway.events.values.map { it.calendarId }.toSet()); assertEquals(0, gateway.updates)
    }
    @Test fun replacedCalendarAccountInvalidatesPlan() = runBlocking {
        val plan = importer.plan(input, target)
        gateway.targets = listOf(target.copy(account = "outra@example.invalid"))
        assertTrue(importer.execute(plan, { input }, AtomicBoolean(false)).stale); assertEquals(0, gateway.writes)
    }
    @Test fun permissionRevocationAndSourceChangeBeforeConfirmationPreventWrites() = runBlocking {
        val plan = importer.plan(input, target)
        gateway.reject = true
        assertTrue(importer.execute(plan, { input }, AtomicBoolean(false)).stale)
        gateway.reject = false
        assertTrue(importer.execute(plan, { testInput(testShift(start = "08:45")) }, AtomicBoolean(false)).stale)
        assertEquals(0, gateway.writes)
    }
    @Test fun profileChangeDoesNotMatchAnOldPersonsAssociation() = runBlocking {
        write()
        assertEquals(1, importer.plan(testInput(testShift(), name = "Pessoa Diferente"), target).reviews)
    }
    @Test fun journalRecoversFailureAfterProviderBeforeLocalCommit() = runBlocking {
        store.failAt = 2
        assertEquals(1, write().failed); assertEquals(1, gateway.events.size)
        assertNotNull(store.links.single().pending)
        store.failAt = -1
        assertEquals(1, CalendarImporter(gateway, store).plan(input, target).keeps)
        assertNull(store.links.single().pending); assertEquals(1, gateway.writes)
    }
    @Test fun journalMustPersistBeforeProviderWrite() = runBlocking {
        store.failAt = 1
        assertEquals(1, write().failed); assertEquals(0, gateway.writes)
        store.failAt = -1; assertEquals(1, write().added)
    }
    @Test fun interruptedUpdateRecoversExactWrittenFieldsWithoutRepeatingWrite() = runBlocking {
        write()
        val changed = testInput(testShift(start = "08:24"))
        store.failAt = store.saves + 2
        assertEquals(1, write(changed).failed)
        assertEquals(1, gateway.updates)
        store.failAt = -1
        assertEquals(1, CalendarImporter(gateway, store).plan(changed, target).keeps)
        assertEquals(1, gateway.updates)
    }
    @Test fun partialFailureAndRetryKeepCommittedItemsAndRequireReviewForUncertainOne() = runBlocking {
        val two = testInput(testShift(), testShift(start = "14:00", end = "18:00", legend = "A21"))
        gateway.failWriteAt = 2
        val result = write(two)
        assertEquals(1, result.added); assertEquals(1, result.failed)
        val retry = importer.plan(two, target)
        assertEquals(1, retry.keeps); assertEquals(1, retry.reviews)
        val approved = importer.plan(two, target, setOf(retry.rows.single { it.decision != null }.decision!!))
        assertEquals(1, importer.execute(approved, { two }, AtomicBoolean(false)).added)
        assertEquals(2, gateway.events.size)
    }
    @Test fun cancellationAfterOneWriteConservesAssociationAndRetryDoesNotDuplicate() = runBlocking {
        val two = testInput(testShift(), testShift(start = "14:00", end = "18:00", legend = "A21"))
        val cancel = AtomicBoolean(false); gateway.afterWrite = { cancel.set(true) }
        val result = importer.execute(importer.plan(two, target), { two }, cancel)
        assertEquals(1, result.added); assertTrue(result.cancelled); assertEquals(1, result.remaining)
        gateway.afterWrite = {}
        assertEquals(1, write(two).added); assertEquals(2, gateway.events.size)
    }
    @Test fun changeDuringOperationStopsRemainingItems() = runBlocking {
        val two = testInput(testShift(), testShift(start = "14:00", end = "18:00", legend = "A21"))
        var current = two
        gateway.afterWrite = { current = current.copy(revision = "new") }
        val result = importer.execute(importer.plan(two, target), { current }, AtomicBoolean(false))
        assertTrue(result.stale); assertEquals(1, result.added); assertEquals(1, gateway.writes)
    }
    @Test fun compareAndSetProtectsExternalEditBetweenReadAndUpdate() = runBlocking {
        write(); val changed = testInput(testShift(start = "08:30")); val plan = importer.plan(changed, target)
        gateway.beforeUpdate = { val event = gateway.events.values.single(); gateway.events[event.id] = event.copy(safe = false) }
        assertEquals(1, importer.execute(plan, { changed }, AtomicBoolean(false)).failed)
        assertEquals(0, gateway.updates)
    }
    @Test fun unknownPauseAndPartialMinutesDoNotShortenOrSplitCalendarInterval() {
        val shift = testShift(start = "08:17", end = "12:46", unknownBreak = true)
        val c = testInput(shift).candidates.single()
        assertTrue(c.unknownBreak); assertNull(c.problem)
        assertEquals(269, (c.fields!!.end - c.fields.start) / 60000)
    }
    @Test fun nightCrossingMonthUsesRealInstantsAndLisbonZone() {
        val fields = confirmedCalendarFields(testShift(date = LocalDate.of(2032, 5, 31), start = "23:47", end = "00:18"))!!
        assertEquals(31, (fields.end - fields.start) / 60000)
        assertEquals(Instant.parse("2032-05-31T22:47:00Z").toEpochMilli(), fields.start)
        assertTrue(calendarInterval(fields).contains("fim no dia seguinte"))
    }
    @Test fun lisbonDstGapAndFoldAreRejectedButValidCrossingsUseElapsedTime() {
        val spring = LocalDate.of(2032, 3, 28); val autumn = LocalDate.of(2032, 10, 31)
        assertNull(confirmedCalendarFields(testShift(date = spring, start = "01:30", end = "03:00")))
        assertNull(confirmedCalendarFields(testShift(date = autumn, start = "01:30", end = "03:00")))
        val short = confirmedCalendarFields(testShift(date = spring, start = "00:30", end = "03:30"))!!
        val long = confirmedCalendarFields(testShift(date = autumn, start = "00:30", end = "03:30"))!!
        assertEquals(120, (short.end - short.start) / 60000); assertEquals(240, (long.end - long.start) / 60000)
    }
    @Test fun overlapsAreReviewEvenWhenConflictIsOutsideSelectedPlace() = runBlocking {
        val conflict = testInput(testShift(), testShift(start = "11:00", end = "15:00", source = "source-2"), source = "source-1")
        assertEquals(1, conflict.candidates.size); assertEquals(1, importer.plan(conflict, target).reviews)
        write(conflict); assertEquals(0, gateway.writes)
    }
    @Test fun rejectedTimesNeverBecomeEventsAndNoFinancialOrProfileDataIsExported() = runBlocking {
        val rejected = input.copy(candidates = listOf(input.candidates.single().copy(fields = null, problem = "Por confirmar")), revision = "bad")
        assertEquals(1, importer.plan(rejected, target).reviews)
        write(); val f = gateway.events.values.single().fields
        assertEquals("Turno · Alhandra", f.title); assertEquals("Alhandra", f.location)
        assertFalse(f.toString().contains("Pessoa")); assertFalse(f.toString().contains("€")); assertFalse(f.toString().contains("http"))
    }
    @Test fun disappearedShiftNeverDeletesExistingEvent() = runBlocking {
        write()
        val empty = input.copy(candidates = emptyList(), revision = "removed")
        assertTrue(importer.plan(empty, target).rows.isEmpty()); assertEquals(1, gateway.events.size)
    }
}
