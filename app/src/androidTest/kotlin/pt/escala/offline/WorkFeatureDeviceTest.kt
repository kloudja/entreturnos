package pt.escala.offline

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.time.*
import java.math.BigDecimal
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class WorkFeatureDeviceTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var scenario:ActivityScenario<MainActivity>
    private lateinit var vm:ScheduleViewModel
    private fun capture(name:String) {
        ui.waitForIdle(); ui.waitUntil(15000) { var focused=false; scenario.onActivity { focused=it.hasWindowFocus() }; focused }
        val bitmap=instrumentation.uiAutomation.takeScreenshot() ?: error("SCREENSHOT_UNAVAILABLE")
        File(context.filesDir,"device-qa").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
    }
    @Test fun dashboardMonthAgendaNotesExtraClosureAndLocalSettingsSurviveRefresh() {
        val qemu=instrumentation.uiAutomation.executeShellCommand("getprop ro.kernel.qemu").use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { r -> r.readText().trim() } }
        assertEquals("1",qemu)
        runBlocking { Preferences(context).demo(DemoScenario.TEST_BASELINE); Preferences(context).rates(1600,1600) }
        scenario=ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { vm=ViewModelProvider(it)[ScheduleViewModel::class.java] }
        ui.waitUntil(30000) { !vm.state.value.loading && vm.state.value.settings.synthetic }
        val shift=sourceShifts(vm.state.value).filter { it.localDate==LocalDate.of(2032,5,7) }.minBy { it.startLocalDateTime }
        val originalPlace=vm.state.value.settings.place("demo-1")
        try {
            ui.onNodeWithText("PRÓXIMO TURNO").assertExists(); capture("revision-dashboard-top")
            ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-coverage"))
            ui.onNodeWithTag("month-coverage").assertTextEquals("2 de 20 dias de funcionamento com turnos")
            ui.onNodeWithTag("done-earnings").assertTextEquals(euros(BigDecimal.ZERO))
            capture("revision-dashboard-summary")
            ui.onNodeWithTag("nav-2").performClick(); ui.onNodeWithTag("date-2032-05-07").assertIsSelected()
            ui.onNodeWithTag("calendar-today").performClick()
            val today=LocalDate.now(LISBON)
            ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.month==YearMonth.from(today) }
            ui.onNodeWithTag("date-$today").assertIsSelected(); capture("revision-calendar-today")
            scenario.onActivity { vm.month(YearMonth.of(2032,5)) }
            ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.month==YearMonth.of(2032,5) }
            ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-month-view")); ui.onNodeWithTag("calendar-month-view").performClick(); capture("revision-calendar-month")
            ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("shift-${shift.stableId}")); ui.onNodeWithTag("shift-${shift.stableId}").performClick()
            ui.onNodeWithTag("attendance-MISSED").performScrollTo().performClick()
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("shift-note")); ui.onNodeWithTag("shift-note").performTextReplacement("Nota privada de teste Android")
            capture("revision-shift-note")
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("save-shift")); ui.onNodeWithTag("save-shift").performClick()
            ui.waitUntil(20000) { !vm.state.value.loading && resolveEdit(shift,vm.state.value.settings,sourceShifts(vm.state.value)).edit?.attendance==Attendance.MISSED }
            ui.onNodeWithTag("nav-0").performClick(); ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
            ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("144.00")))
            ui.onNodeWithTag("schedule-list").performScrollToIndex(0)
            ui.onNodeWithTag("sync-global").performClick()
            ui.waitUntil(10000) { vm.state.value.syncFeedback=="Dados de teste relidos" && !vm.state.value.loading }
            scenario.recreate(); scenario.onActivity { vm=ViewModelProvider(it)[ScheduleViewModel::class.java] }
            ui.waitUntil(15000) { !vm.state.value.loading }
            assertEquals("Nota privada de teste Android",resolveEdit(shift,vm.state.value.settings,sourceShifts(vm.state.value)).edit!!.note)
            ui.onNodeWithTag("nav-2").performClick(); ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-month-view")); ui.onNodeWithTag("calendar-month-view").performClick()
            ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("shift-${shift.stableId}")); ui.onNodeWithTag("shift-${shift.stableId}").performClick()
            ui.onNodeWithTag("attendance-AUTO").performScrollTo().performClick()
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("add-extra")); ui.onNodeWithTag("add-extra").performClick()
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("confirm-extra")); capture("revision-extra-period")
            ui.onNodeWithTag("confirm-extra").performClick()
            ui.onNodeWithTag("shift-editor").performScrollToNode(hasTestTag("save-shift")); ui.onNodeWithTag("save-shift").performClick()
            ui.waitUntil(15000) { !vm.state.value.loading && resolveEdit(shift,vm.state.value.settings,sourceShifts(vm.state.value)).edit?.extraMinutes==60L }
            ui.onNodeWithTag("nav-0").performClick(); ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
            ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("232.00")))
            ui.onNodeWithTag("nav-1").performClick(); ui.onNodeWithTag("place-settings-1").performClick()
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("place-address")); ui.onNodeWithTag("place-address").performTextReplacement("Rua de Exemplo, 10")
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("place-maps")); ui.onNodeWithTag("place-maps").performTextReplacement("https://maps.app.goo.gl/exemplo")
            capture("revision-place-location")
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("palette-3")); ui.onNodeWithTag("palette-3").performClick(); capture("revision-place-palette")
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("save-place")); ui.onNodeWithTag("save-place").performClick()
            ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.place("demo-1").palette==3 }
            ui.onNodeWithTag("place-settings-1").performClick(); ui.onNodeWithTag("place-enabled").performClick()
            ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("save-place")); ui.onNodeWithTag("save-place").performClick()
            ui.waitUntil(15000) { !vm.state.value.loading && !vm.state.value.settings.enabled("demo-1") }
            ui.onNodeWithTag("nav-0").performClick(); ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings")); ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("72.00")))
            File(context.filesDir,"device-qa/work-features.json").writeText(JSONObject().put("version",BuildConfig.VERSION_NAME).put("runtime","Android Emulator")
                .put("forecastAndDone",true).put("monthAgendaToday",true).put("missedZero",true).put("notesAfterRecreationRefresh",true)
                .put("extraMinutes",true).put("placeAddressPaletteDisabled",true).put("googleSyncValidated",false).toString(2))
        } finally {
            runBlocking {
                resolveEdit(shift,vm.state.value.settings,sourceShifts(vm.state.value)).edit?.let { Preferences(context).shiftEdit(shift,vm.state.value.settings,it.copy(attendance=Attendance.AUTO,extras=emptyList(),note="")) }
                Preferences(context).place(1,originalPlace); Preferences(context).rates(2000,1600); Preferences(context).month(YearMonth.of(2032,5))
            }
            scenario.close()
        }
    }
}
