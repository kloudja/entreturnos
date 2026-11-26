package pt.escala.offline

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars as C
import android.provider.CalendarContract.Events as E
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import escala.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.time.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Test-only LOCAL fixture. It is never classified as Google or enabled in production UI. */
@RunWith(AndroidJUnit4::class)
class CalendarDeviceTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val resolver get() = context.contentResolver
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { r -> r.readText().trim() }
    }
    private fun syncUri(account: String) = C.CONTENT_URI.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(C.ACCOUNT_NAME, account).appendQueryParameter(C.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()
    @Before fun emulatorOnly() { assertEquals("1", shell("getprop ro.kernel.qemu")) }
    private fun capture(scenario: ActivityScenario<MainActivity>, name: String) {
        ui.waitForIdle(); ui.waitUntil(15000) { var focus = false; scenario.onActivity { focus = it.hasWindowFocus() }; focus }
        // SystemUI renders the theme's icon tint after the activity/Compose idle boundary.
        instrumentation.waitForIdleSync(); android.os.SystemClock.sleep(350)
        val image = instrumentation.uiAutomation.takeScreenshot() ?: error("NO_SCREENSHOT")
        File(context.filesDir, "device-qa").apply { mkdirs() }.resolve("$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
    private fun input(start: String = "08:17"): CalendarInput {
        val date = LocalDate.of(2032, 5, 31); val a = date.atTime(LocalTime.parse(start)); val b = date.atTime(12, 46)
        val shift = Shift("source-1", APP_PERSON_KEY, date, a, b, Duration.between(a, b).toMinutes(), null, null,
            "CONFIRMED", listOf(Evidence(1, "B4", "B3", "A20")), calendarHash("$a|$b"))
        return calendarInput(ScreenState(false, Settings("Pessoa Exemplo", "Pessoa Exemplo"),
            Snapshot(listOf(SourceData("source-1", ParseResult(listOf(shift), emptyList(), 1, 1), 1)))), date, null)
    }
    @Test fun realProviderLocalJournalReimportUpdateExternalEditAndCleanup() = runBlocking {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_CALENDAR)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.WRITE_CALENDAR)
        val account = "entreturnos-test-${UUID.randomUUID()}"
        var calendarId: Long? = null
        try {
            val uri = resolver.insert(syncUri(account), ContentValues().apply {
                put(C.ACCOUNT_NAME, account); put(C.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                put(C.NAME, account); put(C.CALENDAR_DISPLAY_NAME, "EntreTurnos · teste descartável")
                put(C.OWNER_ACCOUNT, account); put(C.CALENDAR_ACCESS_LEVEL, C.CAL_ACCESS_OWNER)
                put(C.CALENDAR_COLOR, 0x006A60); put(C.CALENDAR_TIME_ZONE, CALENDAR_ZONE); put(C.VISIBLE, 1); put(C.SYNC_EVENTS, 1)
            }) ?: error("NO_TEST_CALENDAR")
            calendarId = ContentUris.parseId(uri)
            val gateway = AndroidCalendarGateway(context)
            val target = gateway.calendars().single { it.id == calendarId }
            assertFalse(googleWritable(target))
            assertTrue(CalendarImporter(gateway, FileCalendarLinks(context.cacheDir.resolve("unused-calendar-store"))).destinations().none { it.id == calendarId })
            val directory = context.filesDir.resolve("calendar-test-${UUID.randomUUID()}").apply { mkdirs() }
            // Injection is confined to this harness and restricted to this exact LOCAL calendar identity.
            fun importer() = CalendarImporter(gateway, FileCalendarLinks(directory)) { it.identity == target.identity && it.type == CalendarContract.ACCOUNT_TYPE_LOCAL }
            val input = input()
            val plan = importer().plan(input, target)
            assertEquals(1, plan.adds); assertTrue(gateway.nearby(target.id, 0, Long.MAX_VALUE).isEmpty())
            assertTrue(importer().execute(plan, { input }, AtomicBoolean(true)).cancelled)
            assertEquals(1, importer().execute(plan, { input }, AtomicBoolean(false)).added)
            assertEquals(1, importer().plan(input, target).keeps)
            val changed = input("08:24")
            val update = importer().plan(changed, target); assertEquals(1, update.updates)
            assertEquals(1, importer().execute(update, { changed }, AtomicBoolean(false)).updated)
            val owned = gateway.nearby(target.id, 0, Long.MAX_VALUE).single()
            assertEquals(262, (owned.fields.end - owned.fields.start) / 60000)
            resolver.update(ContentUris.withAppendedId(E.CONTENT_URI, owned.id), ContentValues().apply { put(E.TITLE, "Editado no teste") }, null, null)
            assertEquals(1, importer().plan(changed, target).reviews)
            val report = JSONObject().put("completedAt", System.currentTimeMillis()).put("runtime", "Android Emulator")
                .put("provider", "LOCAL test only").put("googleSyncValidated", false).put("previewNoWrite", true)
                .put("cancelNoWrite", true).put("insert", true).put("restartNoOp", true).put("update", true).put("externalEditProtected", true)
            File(context.filesDir, "device-qa").apply { mkdirs() }.resolve("calendar-provider.json").writeText(report.toString(2))
        } finally {
            calendarId?.let { id ->
                // Cleanup only the exact randomly named LOCAL fixture created by this test.
                val count = resolver.delete(syncUri(account), "${C._ID}=? AND ${C.ACCOUNT_NAME}=? AND ${C.ACCOUNT_TYPE}=?",
                    arrayOf(id.toString(), account, CalendarContract.ACCOUNT_TYPE_LOCAL))
                assertEquals(1, count)
            }
        }
    }
    @Test fun realUiPreviewPermissionEmptyGoogleBackRecreationDarkLargeAndLandscape() {
        val font = shell("settings get system font_scale")
        val night = shell("cmd uimode night")
        val appearancePrefs = Preferences(context)
        val originalAppearance = runBlocking { appearancePrefs.appearance.first() }
        runBlocking { Preferences(context).demo(DemoScenario.TEST_BASELINE) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            lateinit var vm: ScheduleViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[ScheduleViewModel::class.java] }
            ui.waitUntil(20000) { !vm.state.value.loading && vm.state.value.settings.synthetic }
            ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("place-demo-1"))
            ui.onNodeWithTag("place-demo-1").performClick()
            ui.onNodeWithTag("place-details").performScrollToNode(hasTestTag("add-calendar-2032-05-07"))
            ui.onNodeWithTag("add-calendar-2032-05-07").performClick()
            ui.onNodeWithText("Todos os locais deste dia").assertDoesNotExist()
            ui.onNodeWithText("Local B").assertDoesNotExist()
            capture(scenario, "calendar-preview-light")
            scenario.recreate()
            ui.onNodeWithTag("calendar-list").assertExists()
            ui.onNodeWithTag("calendar-confirm").assertDoesNotExist()
            ui.onNodeWithTag("calendar-list").performScrollToNode(hasText("Não há um calendário Google", substring = true))
            capture(scenario, "calendar-empty-google")
            runBlocking { appearancePrefs.setAppearance(AppAppearance.SYSTEM) }
            shell("cmd uimode night yes"); shell("settings put system font_scale 1.5")
            ui.waitUntil(15000) { context.resources.configuration.fontScale >= 1.49f }
            ui.onNodeWithTag("calendar-list").performScrollToIndex(0)
            capture(scenario, "calendar-preview-dark-large")
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            ui.waitUntil(15000) { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
            ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-cancel"))
            ui.onNodeWithTag("calendar-cancel").assertIsDisplayed()
            capture(scenario, "calendar-landscape-large")
            ui.onNodeWithTag("calendar-cancel").performClick()
            ui.onNodeWithTag("place-details").assertExists()
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            ui.waitUntil(15000) { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT }
            ui.onNodeWithContentDescription("Voltar").performClick()
            ui.onNodeWithTag("nav-2").performClick()
            ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-month-view")); ui.onNodeWithTag("calendar-month-view").performClick()
            ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("add-calendar-2032-05-07"))
            ui.onNodeWithTag("add-calendar-2032-05-07").performClick()
            ui.onNodeWithText("Todos os locais deste dia").assertExists()
            ui.onNodeWithContentDescription("Voltar").performClick()
        } finally {
            runBlocking { appearancePrefs.setAppearance(originalAppearance) }
            shell("settings put system font_scale $font")
            shell("cmd uimode night ${if (night.contains("yes")) "yes" else if (night.contains("auto")) "auto" else "no"}")
            scenario.close()
        }
    }
    @Test fun syntheticGoogleSelectionConfirmationAndResultUi() {
        runBlocking { Preferences(context).demo(DemoScenario.TEST_BASELINE) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val destinations = listOf(
            CalendarDestination(901, "conta-a@example.invalid", "com.google", "Turnos", "test-a", "a", 700, true, true),
            CalendarDestination(902, "conta-b@example.invalid", "com.google", "Turnos", "test-b", "b", 700, true, true))
        val events = mutableMapOf<Long, CalendarEvent>()
        val gateway = object : CalendarGateway {
            override fun calendars() = destinations
            override fun event(id: Long) = events[id]
            override fun origin(description: String) = events.values.filter { it.fields.description == description }
            override fun nearby(calendarId: Long, from: Long, until: Long) = events.values.filter { it.calendarId == calendarId && it.fields.start < until && it.fields.end > from }
            override fun insert(target: CalendarDestination, fields: CalendarFields) = CalendarEvent(events.size.toLong() + 1, target.id, fields).also { events[it.id] = it }
            override fun update(target: CalendarDestination, before: CalendarEvent, fields: CalendarFields) = before.copy(fields = fields).also { check(events[it.id] == before); events[it.id] = it }
        }
        val vm = CalendarViewModel(context, CalendarImporter(gateway, FileCalendarLinks(context.cacheDir.resolve("fake-google-${UUID.randomUUID()}"))))
        val input = input()
        try {
            scenario.onActivity { activity ->
                vm.input(input)
                activity.setContent { EscalaTheme {
                    val state by vm.state.collectAsState()
                    Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
                        CalendarScreen(input, state, choose = vm::choose, confirm = vm::confirm, back = vm::leave)
                    }
                } }
                vm.destinations(true)
            }
            ui.waitUntil(15000) { vm.state.value.destinations.size == 2 }
            assertNull(vm.state.value.target); assertTrue(events.isEmpty())
            ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-destination-901"))
            capture(scenario, "calendar-fake-google-selection")
            ui.onNodeWithTag("calendar-destination-901").performClick()
            ui.waitUntil(15000) { vm.state.value.plan != null }
            ui.onNodeWithTag("calendar-destination-901").assertIsSelected()
            ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-confirm"))
            assertTrue(events.isEmpty()); capture(scenario, "calendar-fake-confirmation")
            ui.onNodeWithTag("calendar-confirm").performClick()
            ui.waitUntil(15000) { vm.state.value.result != null }
            assertEquals(1, events.size)
            ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-result"))
            capture(scenario, "calendar-fake-result")
            ui.onNodeWithTag("calendar-retry").performScrollTo().performClick()
            ui.waitUntil(15000) { vm.state.value.plan?.keeps == 1 }
            assertEquals(1, events.size)
            scenario.onActivity { vm.input(input("08:24")); vm.choose(destinations.first()) }
            ui.waitUntil(15000) { vm.state.value.plan?.updates == 1 }
            ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-confirm"))
            capture(scenario, "calendar-fake-update")
        } finally { scenario.close() }
    }
}
