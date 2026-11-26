package pt.escala.offline

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import escala.ParseResult
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="w393dp-h852dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FeatureUiTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val vm get()=ViewModelProvider(ui.activity)[ScheduleViewModel::class.java]
    @Before fun ready() {
        ui.runOnIdle { vm.demo(DemoScenario.TEST_BASELINE); vm.rates(1600,1600) }
        ui.waitUntil(20000) { !vm.state.value.loading && vm.state.value.settings.synthetic && vm.state.value.settings.name1=="Pessoa Exemplo" && vm.state.value.settings.name2=="Pessoa Exemplo" && vm.state.value.snapshot!=null && vm.state.value.settings.rateAt("demo-1",LocalDate.of(2032,5,7))==1600L }
    }
    @Test fun shiftStatusExtraMinutesAndPrivateNotesPersistAcrossRefreshAndRecreation() {
        val s=sourceShifts(vm.state.value).filter { it.localDate==LocalDate.of(2032,5,7) }.minBy { it.startLocalDateTime }
        try {
            ui.onNodeWithTag("nav-2").performClick(); ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-month-view")); ui.onNodeWithTag("calendar-month-view").performClick()
            ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("shift-${s.stableId}")); ui.onNodeWithTag("shift-${s.stableId}").performClick()
            ui.onNodeWithTag("attendance-MISSED").performScrollTo().performClick()
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("shift-note")); ui.onNodeWithTag("shift-note").performTextReplacement("Nota privada de teste")
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("save-shift")); ui.onNodeWithTag("save-shift").performClick()
            ui.waitUntil(20000) { !vm.state.value.loading && resolveEdit(s,vm.state.value.settings,sourceShifts(vm.state.value)).edit?.attendance==Attendance.MISSED }
            ui.onNodeWithTag("nav-0").performClick(); ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
            ui.onNodeWithTag("month-earnings").assertTextEquals(euros(java.math.BigDecimal("144.00")))
            ui.runOnIdle { vm.refresh() }
            ui.activityRule.scenario.recreate(); ui.waitUntil(20000) { !vm.state.value.loading }
            assertEquals("Nota privada de teste",resolveEdit(s,vm.state.value.settings,sourceShifts(vm.state.value)).edit!!.note)
            assertEquals(Attendance.MISSED,resolveEdit(s,vm.state.value.settings,sourceShifts(vm.state.value)).edit!!.attendance)
            ui.onNodeWithTag("nav-2").performClick(); ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-month-view")); ui.onNodeWithTag("calendar-month-view").performClick()
            ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("shift-${s.stableId}")); ui.onNodeWithTag("shift-${s.stableId}").performClick()
            ui.onNodeWithTag("attendance-AUTO").performScrollTo().performClick()
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("add-extra")); ui.onNodeWithTag("add-extra").performClick()
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("confirm-extra")); ui.onNodeWithTag("confirm-extra").performClick()
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("save-shift")); ui.onNodeWithTag("save-shift").performClick()
            ui.waitUntil(20000) { !vm.state.value.loading && resolveEdit(s,vm.state.value.settings,sourceShifts(vm.state.value)).edit?.extraMinutes==60L }
            ui.onNodeWithTag("nav-0").performClick(); ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
            ui.onNodeWithTag("month-earnings").assertTextEquals(euros(java.math.BigDecimal("232.00")))
        } finally {
            ui.runOnIdle { resolveEdit(s,vm.state.value.settings,sourceShifts(vm.state.value)).edit?.let { vm.editShift(s,it.copy(attendance=Attendance.AUTO,extras=emptyList(),note="")) } }
            ui.waitUntil(20000) { !vm.state.value.loading && resolveEdit(s,vm.state.value.settings,sourceShifts(vm.state.value)).edit?.let { it.attendance==Attendance.AUTO && it.extraMinutes==0L && it.note.isEmpty() }!=false }
        }
    }
    @Test fun calendarSelectionStartsWithBothAndCanDeselectOneBeforePermission() {
        ui.onNodeWithTag("nav-2").performClick(); ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-month-view")); ui.onNodeWithTag("calendar-month-view").performClick()
        ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("add-calendar-2032-05-07")); ui.onNodeWithTag("add-calendar-2032-05-07").performClick()
        val calendarVm=ViewModelProvider(ui.activity)[CalendarViewModel::class.java]
        ui.waitUntil(10000) { calendarVm.state.value.selectedIds.size==2 }
        val id=calendarVm.state.value.selectedIds.first()
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-select-$id")); ui.onNodeWithTag("calendar-select-$id").assertIsOn().performClick().assertIsOff()
        ui.runOnIdle { assertEquals(1,calendarVm.state.value.selectedIds.size) }
        ui.onNodeWithTag("calendar-confirm").assertDoesNotExist()
    }
    @Test fun monthStartsMondayAndShowsTodayAndNationalHolidayWithoutPersonalGoogleEvents() {
        val settings=Settings("Pessoa Exemplo","Pessoa Exemplo",YearMonth.of(2032,5),DemoScenario.TEST_BASELINE)
        val state=ScreenState(false,settings,Snapshot(emptyList()))
        ui.runOnUiThread { ui.activity.setContent { EscalaTheme { CalendarTab(state,Instant.parse("2032-05-27T10:00:00Z"),{}, {}, {}, {_,_->}) } } }
        ui.onNodeWithTag("date-2032-05-24").assertExists(); ui.onNodeWithTag("date-2032-05-30").assertExists()
        ui.onNodeWithTag("date-2032-05-27").assertIsSelected()
        ui.onNodeWithTag("calendar-tab").performScrollToNode(hasText("Feriado · Corpo de Deus"))
        ui.onNodeWithText("Centro de saúde encerrado").assertExists()
    }
    @Test fun openingNextShiftInCalendarPreservesHomeReportingMonth() {
        val original = YearMonth.of(2032, 6)
        val state = vm.state.value.let { it.copy(settings = it.settings.copy(month = original)) }
        var changedMonth: YearMonth? = null
        ui.runOnUiThread {
            ui.activity.setContent {
                EscalaTheme {
                    EscalaUi(
                        state, { changedMonth = it }, { _, _ -> }, {}, {}, { _, _ -> },
                        now = Instant.parse("2032-05-01T10:00:00Z")
                    )
                }
            }
        }
        ui.onNodeWithTag("next-shift-calendar").performClick()
        ui.onNodeWithTag("calendar-tab").performScrollToIndex(0)
        ui.onNodeWithTag("date-2032-05-07").assertIsSelected()
        ui.onNodeWithTag("calendar-open-agenda").performClick()
        ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-selected-day"))
        ui.onNodeWithTag("add-calendar-2032-05-07").assertExists()
        ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-month-view"))
        ui.onNodeWithTag("calendar-month-view").performClick().assertIsSelected()
        ui.onNodeWithTag("nav-0").performClick()
        val upcoming = sourceShifts(state).first { it.localDate == LocalDate.of(2032, 5, 10) }
        val target = "upcoming-${upcoming.stableId}"
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag(target))
        ui.onNodeWithTag(target).performClick()
        ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-selected-day"))
        ui.onNodeWithTag("add-calendar-2032-05-10").assertExists()
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasText("Junho 2032"))
        ui.onNodeWithText("Junho 2032").assertIsDisplayed()
        ui.runOnIdle { assertNull(changedMonth) }
    }
    @Test fun homeShowsAllShiftsThroughBreaksAndOpensEachCalendarDate() {
        val date = LocalDate.of(2032, 5, 6)
        val followingDate = date.plusDays(1)
        val morning = testShift(date, "08:00", "12:00", source = "demo-1")
        val afternoon = testShift(date, "13:00", "23:00", source = "demo-2")
        val night = testShift(followingDate, "01:00", "07:00", source = "demo-2")
        val later = testShift(followingDate.plusDays(3), "08:00", "12:00", source = "demo-1")
        val shifts = listOf(morning, afternoon, night, later).map { it.copy(workedMinutes = it.elapsedMinutes) }
        val snapshot = Snapshot(shifts.groupBy { it.sourceId }.map { (id, entries) ->
            SourceData(id, ParseResult(entries, emptyList(), 1, 1), 1)
        })
        val settings = Settings(month = YearMonth.from(date), scenario = DemoScenario.TEST_BASELINE)
        val state = ScreenState(false, settings, snapshot)
        val now = mutableStateOf(date.atTime(7, 0).atZone(LISBON).toInstant())
        var opened: LocalDate? = null
        ui.runOnUiThread {
            ui.activity.setContent {
                EscalaTheme { HomeScreen(state, now.value, {}, {}, {}, {}, {}, openDate = { opened = it }) }
            }
        }

        val inCard = hasAnyAncestor(hasTestTag("next-shift"))
        ui.onNode(inCard and hasText("PRÓXIMOS TURNOS")).assertIsDisplayed()
        ui.onNode(inCard and hasText("08:00 – 12:00")).assertIsDisplayed()
        ui.onNode(inCard and hasText("13:00 – 23:00")).assertIsDisplayed()
        ui.onNode(inCard and hasText("01:00 – 07:00")).assertIsDisplayed()
        ui.onNode(inCard and hasText(hours(20 * 60L))).assertExists()
        ui.onNode(inCard and hasText(euros(java.math.BigDecimal("320.00")))).assertExists()

        ui.runOnIdle { now.value = date.atTime(12, 30).atZone(LISBON).toInstant() }
        ui.onNode(inCard and hasText("ENTRE TURNOS")).assertIsDisplayed()
        ui.onNodeWithTag("next-shift-countdown").assertTextEquals("Daqui a 30 min")
        ui.onNode(inCard and hasText("08:00 – 12:00")).assertIsDisplayed()

        val firstAction = "next-shift-calendar"
        val secondAction = "next-shift-calendar-$followingDate"
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag(firstAction))
        ui.onNodeWithTag(firstAction).performClick()
        ui.runOnIdle { assertEquals(date, opened) }
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag(secondAction))
        ui.onNodeWithTag(secondAction).performClick()
        ui.runOnIdle { assertEquals(followingDate, opened) }

        ui.runOnIdle { now.value = night.endLocalDateTime.atZone(LISBON).toInstant() }
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("next-shift"))
        ui.onNode(inCard and hasText("PRÓXIMO TURNO")).assertIsDisplayed()
        ui.onNode(inCard and hasText("Segunda-feira, 10 de maio")).assertIsDisplayed()
        ui.onNode(inCard and hasText("01:00 – 07:00")).assertDoesNotExist()
    }

    @Test fun agendaTodayShowsASelectedDayAndWeeklyArrowsCrossTheYear() {
        val december = YearMonth.of(2026, 12)
        val month = mutableStateOf(december)
        val state = ScreenState(false, Settings(month = december), Snapshot(emptyList()))
        ui.runOnUiThread {
            ui.activity.setContent {
                EscalaTheme {
                    CalendarTab(state, Instant.parse("2026-12-28T10:00:00Z"), { month.value = it }, {}, {}, { _, _ -> }, month = month.value)
                }
            }
        }
        ui.onNodeWithTag("calendar-month-view").performClick()
        ui.onNodeWithTag("calendar-today").performClick()
        ui.onNodeWithTag("calendar-week-view").assertIsSelected()
        ui.onNodeWithTag("date-2026-12-28").assertIsSelected()
        ui.onNodeWithTag("calendar-next-week").performClick()
        ui.onNodeWithTag("date-2027-01-04").assertIsSelected()
        ui.onNodeWithTag("calendar-previous-week").performClick()
        ui.onNodeWithTag("date-2026-12-28").assertIsSelected()
    }
    @Test fun calendarDistinguishesAnOvernightConflictFromOtherMultipleShifts() {
        val thursday = LocalDate.of(2032, 5, 6)
        val friday = thursday.plusDays(1)
        val monday = LocalDate.of(2032, 5, 10)
        val first = testShift(thursday, "22:00", "05:00", source = "demo-1")
        val conflict = testShift(friday, "04:30", "06:00", source = "demo-2")
        val morning = testShift(monday, "08:00", "12:00", source = "demo-1")
        val afternoon = testShift(monday, "12:00", "16:00", source = "demo-1")
        val snapshot = Snapshot(listOf(first, conflict, morning, afternoon).groupBy { it.sourceId }.map { (id, shifts) ->
            SourceData(id, ParseResult(shifts, emptyList(), 1, 1), 1)
        })
        val settings = Settings(month = YearMonth.from(thursday), scenario = DemoScenario.TEST_BASELINE)
        ui.runOnUiThread {
            ui.activity.setContent {
                EscalaTheme {
                    CalendarTab(ScreenState(false, settings, snapshot), Instant.parse("2032-05-07T10:00:00Z"), {}, {}, {}, { _, _ -> })
                }
            }
        }
        ui.onNodeWithTag("date-$friday").assertIsSelected()
            .assert(hasContentDescription("conflito de horários", substring = true))
        ui.onNodeWithTag("date-$monday").assert(hasContentDescription("2 turnos", substring = true))
            .assert(!hasContentDescription("conflito de horários", substring = true))
        ui.onNodeWithTag("calendar-tab").performScrollToNode(hasText("Conflito de horários"))
        ui.onNodeWithText("Conflito de horários").assertIsDisplayed()
    }
    @Test fun invalidMapsLinkBlocksSaveAndDisablingAndPalettePersistPrivately() {
        val original=vm.state.value.settings.place("demo-1")
        try {
            ui.onNodeWithTag("nav-1").performClick(); ui.onNodeWithTag("place-settings-1").performClick()
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("place-maps")); ui.onNodeWithTag("place-maps").performTextReplacement("https://evil.invalid")
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("save-place")); ui.onNodeWithTag("save-place").assertIsNotEnabled()
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("place-maps")); ui.onNodeWithTag("place-maps").performTextReplacement("https://maps.app.goo.gl/teste")
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("palette-3")); ui.onNodeWithTag("palette-3").performClick()
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("place-enabled")); ui.onNodeWithTag("place-enabled").performClick()
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("save-place")); ui.onNodeWithTag("save-place").performClick()
            ui.waitUntil(20000) { !vm.state.value.loading && !vm.state.value.settings.enabled("demo-1") }
            assertEquals(3,vm.state.value.settings.place("demo-1").palette)
            ui.onNodeWithTag("nav-0").performClick(); ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
            ui.onNodeWithTag("month-earnings").assertTextEquals(euros(java.math.BigDecimal("72.00")))
            assertTrue(vm.state.value.snapshot!!.sources.none { it.id=="demo-1" })
        } finally { ui.runOnIdle { vm.place(1,original) }; ui.waitUntil(20000) { !vm.state.value.loading && vm.state.value.settings.enabled("demo-1") } }
    }
    @Test fun futurePriceRuleDoesNotChangeTheDisplayedRuleForTheSelectedMonth() {
        val settings=Settings(month=YearMonth.of(2032,5),personal=PersonalState(places=mapOf(1 to PlacePreference(rates=listOf(RatePoint(RATE_BEGIN,2000),RatePoint(LocalDate.of(2032,6,1),-1))),2 to PlacePreference())))
        ui.runOnUiThread { ui.activity.setContent { EscalaTheme { PriceEditor(settings,1,{}, {_,_,_->}) } } }
        ui.onNodeWithTag("inherit-price").assertIsOff()
        ui.onNodeWithTag("rate-value").assertTextContains("20,00")
    }
}
