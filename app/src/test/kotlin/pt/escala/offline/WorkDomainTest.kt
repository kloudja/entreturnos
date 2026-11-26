package pt.escala.offline

import escala.*
import org.junit.Test
import org.junit.Assert.*
import java.time.*
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean

class WorkDomainTest {
    private val settings=Settings("Pessoa Exemplo","Pessoa Exemplo",YearMonth.of(2032,5))
    private fun shift(date:LocalDate=LocalDate.of(2032,5,7),start:String="08:15",end:String="12:45",source:String="source-1",cell:String="B4",legend:String="A20") =
        testShift(date,start,end,source,cell,legend).let { it.copy(unpaidBreakMinutes=0,workedMinutes=it.elapsedMinutes) }
    private fun state(shifts:List<Shift>,s:Settings=settings)=ScreenState(false,s,Snapshot(shifts.groupBy { it.sourceId }.map { (id,list) -> SourceData(id,ParseResult(list,emptyList(),1,1),1) }))
    private fun edit(s:Shift,status:Attendance=Attendance.AUTO,extras:List<ExtraPeriod> = emptyList(),note:String="") = ShiftEdit("note-${s.stableId}",shiftGroup(s,settings),shiftEvidence(s),s.stableId,s.startLocalDateTime,s.endLocalDateTime,status,extras,note)
    private fun withEdits(vararg e:ShiftEdit)=settings.copy(personal=PersonalState(edits=e.toList()))
    @Test fun nationalHolidaysAndBusinessDaysIncludeMovableHolidays() {
        assertEquals(LocalDate.of(2026,4,5),easter(2026)); assertEquals("Corpo de Deus",holiday(LocalDate.of(2026,6,4)))
        assertEquals(LocalDate.of(2032,3,28),easter(2032)); assertEquals("Corpo de Deus",holiday(LocalDate.of(2032,5,27)))
        assertEquals(13,nationalHolidays(2026).size)
        assertEquals(20,businessDays(YearMonth.of(2026,2))); assertEquals(21,businessDays(YearMonth.of(2024,2)))
        assertEquals(21,businessDays(YearMonth.of(2026,4))); assertEquals(20,businessDays(YearMonth.of(2032,5)))
        assertFalse(openDay(LocalDate.of(2026,4,3))); assertFalse(openDay(LocalDate.of(2026,5,2)))
    }
    @Test fun closedDaysAreExcludedWithoutChangingParserData() {
        val raw=listOf(shift(),shift(LocalDate.of(2032,5,8)),shift(LocalDate.of(2032,5,27)))
        val screen=state(raw); assertEquals(3,screen.snapshot!!.shifts.size); assertEquals(1,sourceShifts(screen).size)
        val totals=workTotals(screen,settings.month,Instant.parse("2032-06-01T00:00:00Z"))
        assertEquals(BigDecimal("72.00"),totals.forecast); assertEquals(1,totals.days); assertEquals(20,totals.availableDays)
    }
    @Test fun forecastAndRealizedAreSeparatedWithAutomaticEndTime() {
        val screen=state(listOf(shift(LocalDate.of(2032,5,6)),shift()))
        val totals=workTotals(screen,settings.month,Instant.parse("2032-05-07T06:00:00Z"))
        assertEquals(BigDecimal("144.00"),totals.forecast); assertEquals(BigDecimal("72.00"),totals.done)
        assertEquals(540L,totals.minutes); assertEquals(270L,totals.doneMinutes)
    }
    @Test fun missedShiftIsZeroIncludingExtraEvenWithUnknownBaseHours() {
        val s=shift().copy(workedMinutes=null,unpaidBreakMinutes=null)
        val e=edit(s,Attendance.MISSED,listOf(ExtraPeriod(LocalTime.of(18,0),LocalTime.of(19,30))),"Conservada")
        val totals=workTotals(state(listOf(s),withEdits(e)),settings.month,Instant.parse("2032-06-01T00:00:00Z"))
        assertEquals(BigDecimal("0.00"),totals.forecast); assertEquals(BigDecimal("0.00"),totals.done); assertEquals(0L,totals.minutes)
        assertEquals(90,e.extraMinutes); assertEquals("Conservada",e.note)
    }
    @Test fun extraUsesMinutesAcrossSeveralPeriodsAndMidnight() {
        val s=shift(); val periods=listOf(ExtraPeriod(LocalTime.of(17,7),LocalTime.of(17,39)),ExtraPeriod(LocalTime.of(23,45),LocalTime.of(0,18)))
        assertEquals(65,periods.sumOf { it.minutes })
        val config=withEdits(edit(s,extras=periods))
        assertEquals(335L,workMinutes(listOf(s),config)); assertEquals(BigDecimal("89.33"),workAmount(listOf(s),config))
        assertEquals(270L,(confirmedCalendarFields(s)!!.end-confirmedCalendarFields(s)!!.start)/60000)
    }
    @Test fun unknownPauseRemainsUnknownWhenExtraIsKnown() {
        val s=shift().copy(workedMinutes=null,unpaidBreakMinutes=null)
        val config=withEdits(edit(s,extras=listOf(ExtraPeriod(LocalTime.of(18,0),LocalTime.of(19,0)))))
        assertNull(workMinutes(listOf(s),config)); assertNull(workAmount(listOf(s),config))
    }
    @Test fun completedOverrideAndNotesSurviveSafeSourceTimeChange() {
        val original=shift(); val e=edit(original,Attendance.MISSED,listOf(ExtraPeriod(LocalTime.of(18,0),LocalTime.of(19,0))),"Não substituir")
        val changed=shift(start="08:30")
        val config=withEdits(e); val r=resolveEdit(changed,config,listOf(changed))
        assertEquals(e,r.edit); assertFalse(r.review); assertEquals(BigDecimal("0.00"),workAmount(listOf(changed),config))
        assertEquals("Não substituir",r.edit!!.note)
    }
    @Test fun ambiguityKeepsNotesAndBlocksAmountsUntilExplicitRelink() {
        val old=shift(); val config=withEdits(edit(old,Attendance.MISSED,note="Guardado"))
        val a=shift(start="08:30"); val b=shift(start="14:00",end="18:00")
        val r=resolveEdit(a,config,listOf(a,b))
        assertTrue(r.review); assertEquals("Guardado",r.candidates.single().note)
        val totals=workTotals(state(listOf(a,b),config),settings.month,Instant.parse("2032-06-01T00:00:00Z"))
        assertNull(totals.forecast); assertNull(totals.done)
        val relink=r.candidates.single().copy(stableId=a.stableId,originalStart=a.startLocalDateTime,originalEnd=a.endLocalDateTime)
        assertEquals(Attendance.MISSED,resolveEdit(a,withEdits(relink),listOf(a,b)).edit!!.attendance)
    }
    @Test fun changedPersonNeverInheritsAnotherPersonsNotes() {
        val s=shift(); val config=withEdits(edit(s,Attendance.MISSED))
        assertNull(resolveEdit(s,config.copy(name1="Pessoa diferente"),listOf(s)).edit)
        assertEquals(BigDecimal("72.00"),workAmount(listOf(s),config.copy(name1="Pessoa diferente")))
    }
    @Test fun newDistinctPeriodDoesNotLoseAnExistingMissedOverride() {
        val a=shift(); val b=shift(start="14:00",end="18:00",legend="A21")
        assertEquals(BigDecimal("64.00"),workAmount(listOf(a,b),withEdits(edit(a,Attendance.MISSED))))
    }
    @Test fun movedDateWithSameProvenanceRequiresReviewAndRetainsOriginalRecord() {
        val original=shift(); val e=edit(original,Attendance.MISSED,note="Não perder")
        val changed=shift(LocalDate.of(2032,5,10)); val config=withEdits(e)
        val result=resolveEdit(changed,config,listOf(changed))
        assertTrue(result.review); assertEquals(e,result.candidates.single()); assertEquals("source-1",editSource(e,config))
        assertNull(workAmount(listOf(changed),config)); assertEquals("Não perder",config.configuration().edits.single().note)
    }
    @Test fun disabledSourceIsExcludedFromNextShiftTotalsAndCalendarInput() {
        val s=shift(); val personal=PersonalState(places=PersonalState().places+(1 to PlacePreference(enabled=false)))
        val screen=state(listOf(s),settings.copy(personal=personal))
        assertTrue(sourceShifts(screen).isEmpty()); assertNull(nextShift(screen,Instant.parse("2032-05-07T06:00:00Z")))
        assertEquals(BigDecimal("0.00"),workTotals(screen,settings.month,Instant.now()).forecast)
        assertTrue(calendarInput(screen,s.localDate,null).candidates.isEmpty()); assertEquals(1,screen.snapshot!!.shifts.size)
    }
    @Test fun dateBasedRatesPreservePastAndWholeHistoryOptionReplacesAll() {
        val old=listOf(RatePoint(RATE_BEGIN,1600)); val changed=changeRate(old,2000,LocalDate.of(2032,5,7))
        assertEquals(1600,rateOn(changed,LocalDate.of(2032,5,6))); assertEquals(2000,rateOn(changed,LocalDate.of(2032,5,7)))
        assertEquals(3000,rateOn(changeRate(changed,3000,null),LocalDate.of(2020,1,1)))
    }
    @Test fun globalDefaultLocalOverrideAndDatedReturnToGeneral() {
        val config=PersonalState(globalRates=listOf(RatePoint(RATE_BEGIN,1600),RatePoint(LocalDate.of(2032,5,15),1800)),
            places=mapOf(1 to PlacePreference(rates=listOf(RatePoint(RATE_BEGIN,-1),RatePoint(LocalDate.of(2032,5,7),2200),RatePoint(LocalDate.of(2032,5,20),-1))),2 to PlacePreference()))
        assertEquals(1600,config.rate("source-1",LocalDate.of(2032,5,6)))
        assertEquals(2200,config.rate("source-1",LocalDate.of(2032,5,16)))
        assertEquals(1800,config.rate("source-1",LocalDate.of(2032,5,20)))
        assertEquals(1800,config.rate("source-2",LocalDate.of(2032,5,16)))
    }
    @Test fun varyingRateDailyAllocationsSumToMonthlyPerSourceAfterRounding() {
        val entries=(1..31).map { LocalDate.of(2032,5,it) }.filter(::openDay).flatMap { d -> listOf(shift(d,start="08:00",end="08:01"),shift(d,start="09:00",end="09:01",source="source-2")) }
        val p=PersonalState(globalRates=listOf(RatePoint(RATE_BEGIN,1),RatePoint(LocalDate.of(2032,5,15),23)),places=mapOf(1 to PlacePreference(),2 to PlacePreference(rates=listOf(RatePoint(RATE_BEGIN,37)))))
        val config=settings.copy(personal=p)
        val expected=entries.groupBy { it.sourceId }.values.sumOf { list -> list.sumOf { config.rateAt(it.sourceId,it.localDate) }.toBigDecimal().divide(BigDecimal(6000),2,RoundingMode.HALF_UP) }
        assertEquals(expected,workAmount(entries,config)); assertEquals(expected,workDaily(entries.reversed(),config).values.sumOf { it!! })
    }
    @Test fun nextShiftUsesLisbonCurrentTurnAndIgnoresMissedAndSelectedMonth() {
        val a=shift(); val b=shift(start="14:00",end="18:00",legend="A21")
        val before=Instant.parse("2032-05-07T07:00:00Z")
        val screen=state(listOf(a,b),settings.copy(month=YearMonth.of(2031,1)))
        assertEquals(a,nextShift(screen,before)); assertEquals("Daqui a 15 min",untilShift(a,before))
        assertEquals("Em curso",untilShift(a,Instant.parse("2032-05-07T08:00:00Z")))
        assertEquals(b,nextShift(state(listOf(a,b),withEdits(edit(a,Attendance.MISSED))),before))
        assertEquals(b,nextShift(state(listOf(a,b),withEdits(edit(a,Attendance.DONE))),before))
    }

    @Test fun upcomingShiftsUseNextShiftEligibilityAndExcludeAnIntervalAtItsEnd() {
        val first = shift(start = "08:00", end = "10:00")
        val missed = shift(start = "10:00", end = "12:00", legend = "A21")
        val second = shift(start = "12:00", end = "14:00", legend = "A22")
        val later = shift(date = LocalDate.of(2032, 5, 10))
        val screen = state(listOf(later, second, missed, first), withEdits(edit(missed, Attendance.MISSED)))
        val now = first.endLocalDateTime.atZone(LISBON).toInstant()
        assertEquals(listOf(second, later), upcomingShifts(sourceShifts(screen), screen.settings, now))
        assertEquals(second, nextShift(screen, now))
    }

    @Test fun workPeriodsIncludeAllShiftsOfTheDayAcrossPlacesAndLongBreaks() {
        val morning = shift(start = "08:00", end = "11:00")
        val afternoon = shift(start = "14:00", end = "18:00", source = "source-2")
        val night = shift(start = "23:00", end = "07:00", legend = "A21")
        val later = shift(date = LocalDate.of(2032, 5, 10))
        val shifts = listOf(night, later, afternoon, morning)
        assertEquals(listOf(listOf(morning, afternoon, night), listOf(later)), workPeriods(shifts, settings))
        val attendance = withEdits(edit(afternoon, Attendance.MISSED), edit(morning, Attendance.DONE))
        assertEquals(listOf(listOf(night), listOf(later)), workPeriods(shifts, attendance))
    }

    @Test fun workPeriodsJoinAdjacentDatesWithAtMostTwoHoursBetweenShifts() {
        val date = LocalDate.of(2032, 5, 31)
        val afternoon = shift(date, "16:00", "23:00")
        val night = shift(date.plusDays(1), "01:00", "08:00", source = "source-2")
        assertEquals(listOf(listOf(afternoon, night)), workPeriods(listOf(night, afternoon), settings))

        val overnight = shift(date, "22:00", "06:00")
        val morning = shift(date.plusDays(1), "08:00", "12:00")
        assertEquals(listOf(listOf(overnight, morning)), workPeriods(listOf(overnight, morning), settings))
        val touching = shift(date.plusDays(1), "06:00", "12:00")
        assertEquals(listOf(listOf(overnight, touching)), workPeriods(listOf(overnight, touching), settings))

        val late = shift(date.plusDays(1), "08:01", "12:00")
        val overlap = shift(date.plusDays(1), "05:59", "12:00")
        val anotherDay = shift(date.plusDays(2), "08:00", "12:00")
        for (separate in listOf(late, overlap, anotherDay)) {
            assertEquals(listOf(listOf(overnight), listOf(separate)), workPeriods(listOf(separate, overnight), settings))
        }
    }

    @Test fun mapsAcceptsOnlyHttpsGoogleMapLinks() {
        assertTrue(validMapsUrl("https://maps.app.goo.gl/exemplo")); assertTrue(validMapsUrl("https://www.google.com/maps/search/?api=1&query=Centro"))
        assertFalse(validMapsUrl("https://google.com.evil.invalid/maps")); assertFalse(validMapsUrl("javascript:alert(1)")); assertFalse(validMapsUrl("https://example.invalid"))
    }
    @Test fun selectedIntervalsOnlyAreWrittenAndChangedSelectionInvalidatesPlan() = runBlocking {
        val a=shift(); val b=shift(start="14:00",end="18:00",legend="A21")
        val input=calendarInput(state(listOf(a,b)),a.localDate,null); val gateway=FakeCalendarGateway(); val importer=CalendarImporter(gateway,MemoryCalendarLinks())
        val one=input.select(setOf(a.stableId)); val plan=importer.plan(one,testDestination())
        assertEquals(1,plan.adds); assertTrue(importer.execute(plan,{input.select(setOf(b.stableId))},AtomicBoolean(false)).stale)
        assertEquals(1,importer.execute(plan,{one},AtomicBoolean(false)).added); assertEquals(a.startLocalDateTime.atZone(LISBON).toInstant().toEpochMilli(),gateway.events.values.single().fields.start)
        assertEquals(0,importer.plan(input.select(emptySet()),testDestination()).adds)
    }
    @Test fun mapsAndGoogleColorUsePermittedPaletteAndKeepOriginOnUpdates() = runBlocking {
        val s=shift(); val target=testDestination(); val gateway=FakeCalendarGateway().apply { palette=listOf(CalendarColor("verde",0xFF008800.toInt())) }
        val importer=CalendarImporter(gateway,MemoryCalendarLinks())
        val place=PlacePreference(name="Centro Exemplo",address="Rua Exemplo, 10",mapsUrl="https://maps.app.goo.gl/exemplo",googleAccount=calendarAccount(target),googleColor="verde",googleArgb=0xFF008800.toInt())
        fun input(p:PlacePreference)=calendarInput(state(listOf(s),settings.copy(personal=PersonalState(places=mapOf(1 to p,2 to PlacePreference())))),s.localDate,null)
        val initial=input(place)
        assertEquals(1,importer.execute(importer.plan(initial,target),{initial},AtomicBoolean(false)).added)
        val event=gateway.events.values.single()
        assertEquals("Rua Exemplo, 10",event.fields.location); assertEquals("verde",event.fields.colorKey)
        assertTrue(event.fields.description.startsWith(ORIGIN_PREFIX)); assertTrue(event.fields.description.contains(place.mapsUrl))
        assertEquals(1,importer.plan(initial,target).keeps)
        val changed=input(place.copy(address="Rua Exemplo, 20",mapsUrl="https://maps.app.goo.gl/outro"))
        val plan=importer.plan(changed,target); assertEquals(1,plan.updates)
        assertEquals(1,importer.execute(plan,{changed},AtomicBoolean(false)).updated)
        assertEquals(1,importer.plan(changed,target).keeps); assertEquals(1,gateway.events.size)
        assertEquals(1,importer.plan(changed,testDestination(2)).reviews)
        gateway.palette=emptyList(); assertEquals(1,importer.plan(changed,target).reviews)
    }
}
