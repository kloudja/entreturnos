package pt.escala.offline

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.math.BigDecimal

/** Executes in Android, with screenshots/reports kept in the app's private directory. */
@RunWith(AndroidJUnit4::class)
@androidx.test.filters.SdkSuppress(minSdkVersion = 30)
class DeviceTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var vm: ScheduleViewModel

    private fun launch(mode: DemoScenario) {
        runBlocking { Preferences(context).demo(mode); Preferences(context).rates(1600, 1600) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { vm = ViewModelProvider(it)[ScheduleViewModel::class.java] }
        ui.waitUntil(60_000) { !vm.state.value.loading }
    }
    private fun capture(name: String) {
        ui.waitForIdle()
        ui.waitUntil(15_000) {
            var focused = false
            scenario.onActivity { focused = it.hasWindowFocus() }
            focused
        }
        // SystemUI applies icon tint asynchronously after the Compose window is ready.
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(350)
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: error("SCREENSHOT_UNAVAILABLE")
        File(context.filesDir, "device-qa").apply { mkdirs() }.resolve("$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
    private fun dataPage() {
        ui.onNodeWithTag("nav-1").performClick()
        ui.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("open-data"))
        ui.onNodeWithTag("open-data").performClick()
        ui.onNodeWithTag("data-list").performScrollToNode(hasTestTag("fetch-latest"))
    }
    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText().trim() }
    }
    @Before fun disposableEmulatorOnly() { assertEquals("These tests change local preferences; use a disposable emulator", "1", shell("getprop ro.kernel.qemu")) }
    @After fun close() { if (::scenario.isInitialized) scenario.close() }

    private fun waitForInternet() {
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
            val deadline = android.os.SystemClock.uptimeMillis() + 60_000
            while (android.os.SystemClock.uptimeMillis() < deadline) {
                val network = connectivity.activeNetwork
                if (network != null && connectivity.getNetworkCapabilities(network)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) return
                android.os.SystemClock.sleep(250)
            }
            error("EMULATOR_INTERNET_NOT_READY")
        } finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
    }
    private fun closeKeyboard() {
        scenario.onActivity {
            it.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(it.window.decorView.windowToken, 0)
        }
        ui.waitUntil(15_000) {
            var visible = false
            scenario.onActivity { visible = it.window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
            !visible
        }
    }

    @Test fun syntheticUiKeyboardPricesPlacesAndRecreation() {
        launch(DemoScenario.TEST_BASELINE)
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
        ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("216.00")))
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-coverage"))
        ui.onNodeWithTag("month-coverage").assertTextEquals("2 de 20 dias de funcionamento com turnos")
        capture("synthetic-month")
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("place-demo-1"))
        ui.onNodeWithTag("place-demo-1").performClick()
        ui.onNodeWithTag("place-hours").assertTextEquals("9 h 0 min")
        capture("synthetic-place")
        ui.onNodeWithContentDescription("Voltar").performClick()
        ui.onNodeWithTag("nav-1").performClick()
        ui.onNodeWithTag("place-settings-1").performClick()
        ui.onNodeWithTag("edit-name-1").performClick()
        ui.onNodeWithTag("name-input").performClick().performTextReplacement("Pessoa Exemplo Silva")
        capture("synthetic-editing")
        closeKeyboard()
        ui.onNodeWithText("Guardar").performScrollTo().performClick()
        ui.waitUntil(15_000) { !vm.state.value.loading && vm.state.value.settings.name1 == "Pessoa Exemplo Silva" }
        assertEquals("Pessoa Exemplo", vm.state.value.settings.name2)
        ui.runOnIdle { vm.demo(DemoScenario.TEST_BASELINE) }
        ui.waitUntil(15_000) { !vm.state.value.loading && vm.state.value.settings.name1 == "Pessoa Exemplo" }
        ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("place-price-1"))
        ui.onNodeWithTag("place-price-1").performClick()
        ui.onNodeWithTag("rate-value").performTextReplacement("-1")
        closeKeyboard()
        ui.onNodeWithTag("rates-editor").performScrollToNode(hasTestTag("save-rates"))
        ui.onNodeWithTag("save-rates").assertIsNotEnabled()
        ui.onNodeWithTag("rates-editor").performScrollToNode(hasTestTag("rate-value"))
        ui.onNodeWithTag("rate-value").performTextReplacement("20,00")
        closeKeyboard()
        ui.onNodeWithTag("price-all").performClick()
        closeKeyboard()
        ui.onNodeWithTag("rates-editor").performScrollToNode(hasTestTag("save-rates"))
        capture("synthetic-rates-form")
        ui.onNodeWithTag("save-rates").performClick()
        ui.waitUntil(15_000) { !vm.state.value.loading && vm.state.value.settings.rateAt("demo-1",java.time.LocalDate.of(2032,5,7)) == 2000L }
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
        ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("252.00")))
        val saved = vm.state.value.settings
        assertEquals("Pessoa Exemplo", saved.name1)
        assertEquals("Pessoa Exemplo", saved.name2)
        assertEquals(1600L, saved.rate2Cents)
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasContentDescription("Mês seguinte"))
        ui.onNodeWithContentDescription("Mês seguinte").performClick()
        ui.waitUntil(15_000) { !vm.state.value.loading && vm.state.value.settings.month == saved.month.plusMonths(1) }
        ui.onNodeWithTag("month-earnings").assertDoesNotExist()
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasText("Sem turnos para mostrar"))
        ui.onNodeWithText("Sem turnos para mostrar").assertIsDisplayed()
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasContentDescription("Mês anterior"))
        ui.onNodeWithContentDescription("Mês anterior").performClick()
        ui.waitUntil(15_000) { !vm.state.value.loading && vm.state.value.settings.month == saved.month }
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
        ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("252.00")))
        assertEquals(saved, runBlocking { Preferences(context).flow.first() })
        val before = vm
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        ui.waitUntil(15_000) { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        scenario.onActivity { assertSame(before, ViewModelProvider(it)[ScheduleViewModel::class.java]) }
        capture("synthetic-landscape")
        scenario.recreate()
        scenario.onActivity { vm = ViewModelProvider(it)[ScheduleViewModel::class.java] }
        ui.waitUntil(15_000) { !vm.state.value.loading }
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
        ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("252.00")))
        assertEquals(saved, vm.state.value.settings)
        val originalFont = shell("settings get system font_scale").takeIf { it.toFloatOrNull() != null } ?: "1.0"
        val originalNight = shell("cmd uimode night").substringAfter(':').trim().takeIf { it in setOf("yes", "no", "auto") } ?: "no"
        val appearancePrefs = Preferences(context)
        val originalAppearance = runBlocking { appearancePrefs.appearance.first() }
        try {
            runBlocking { appearancePrefs.setAppearance(AppAppearance.SYSTEM) }
            shell("settings put system font_scale 1.5")
            shell("cmd uimode night yes")
            scenario.recreate()
            scenario.onActivity { vm = ViewModelProvider(it)[ScheduleViewModel::class.java] }
            ui.waitUntil(15_000) { !vm.state.value.loading }
            ui.waitUntil(15_000) {
                val config = context.resources.configuration
                config.fontScale >= 1.49f && config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
            }
            ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
            ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("252.00")))
            ui.onNodeWithTag("month-earnings").performScrollTo().assertIsDisplayed()
            capture("synthetic-dark-large-text")
        } finally {
            runBlocking { appearancePrefs.setAppearance(originalAppearance) }
            shell("settings put system font_scale $originalFont")
            shell("cmd uimode night $originalNight")
        }
    }

    @Test fun personalOpeningManualDownloadOfflinePreservationAndRecovery() {
        Assume.assumeTrue(BuildConfig.PERSONAL_DATA)
        // Network changes are explicitly restricted to a disposable emulator.
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("allowEmulatorNetworkToggle") == "true")
        assertEquals("1", shell("getprop ro.kernel.qemu"))
        val originalAirplane = shell("settings get global airplane_mode_on")
        try {
            shell("cmd connectivity airplane-mode disable")
            shell("svc wifi enable")
            waitForInternet()
            val openedAt = System.currentTimeMillis()
            launch(DemoScenario.STANDARD)
            ui.waitUntil(90_000) { !vm.state.value.refreshing && vm.state.value.snapshot?.sources?.all { it.confirmedAt != null && it.confirmedAt >= openedAt } == true }
            assertNull(vm.state.value.error)
            val first = vm.state.value.snapshot!!
            assertEquals(2, first.sources.size)
            assertTrue(first.shifts.isNotEmpty())
            assertTrue(first.shifts.all { it.workedMinutes != null })
            val settings = vm.state.value.settings
            val selected = first.shifts.filter { java.time.YearMonth.from(it.localDate) == settings.month }
            ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
            ui.onNodeWithTag("month-earnings").assertTextEquals(euros(workAmount(selected.filter { openDay(it.localDate) }, settings)!!))
            capture("personal-month")
            dataPage()
            val manualAt = System.currentTimeMillis()
            ui.onNodeWithTag("fetch-latest").performClick()
            ui.waitUntil(90_000) { !vm.state.value.refreshing && vm.state.value.snapshot?.sources?.all { it.confirmedAt != null && it.confirmedAt >= manualAt } == true }
            val online = vm.state.value.snapshot!!
            val attempts = online.sources.map { it.attemptedAt }
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            ui.waitUntil(15_000) { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
            scenario.onActivity { vm = ViewModelProvider(it)[ScheduleViewModel::class.java] }
            ui.waitForIdle()
            assertEquals(attempts, vm.state.value.snapshot!!.sources.map { it.attemptedAt })
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            ui.waitUntil(15_000) { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT }
            capture("personal-online-data")

            shell("cmd connectivity airplane-mode enable")
            shell("svc wifi disable")
            val failedAt = System.currentTimeMillis()
            ui.onNodeWithTag("fetch-latest").performClick()
            ui.waitUntil(90_000) { !vm.state.value.refreshing && vm.state.value.snapshot?.sources?.all { it.attemptedAt != null && it.attemptedAt >= failedAt && it.fetchError != null } == true }
            val offline = vm.state.value.snapshot!!
            assertEquals(online.shifts, offline.shifts)
            assertEquals(online.sources.map { it.confirmedAt }, offline.sources.map { it.confirmedAt })
            assertEquals(online.sources.map { it.downloadedAt }, offline.sources.map { it.downloadedAt })
            assertEquals(settings.name1, vm.state.value.settings.name1)
            assertEquals(settings.rate1Cents, vm.state.value.settings.rate1Cents)
            capture("personal-offline-data")
            ui.onNodeWithTag("nav-0").performClick()
            ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
            ui.onNodeWithTag("month-earnings").assertTextEquals(euros(workAmount(selected.filter { openDay(it.localDate) }, settings)!!))
            capture("personal-offline-month")

            shell("cmd connectivity airplane-mode disable")
            shell("svc wifi enable")
            waitForInternet()
            dataPage()
            val recoveredAt = System.currentTimeMillis()
            ui.onNodeWithTag("fetch-latest").performClick()
            ui.waitUntil(90_000) { !vm.state.value.refreshing && vm.state.value.snapshot?.sources?.all { it.confirmedAt != null && it.confirmedAt >= recoveredAt && it.fetchError == null } == true }
            capture("personal-recovered-data")
            val report = JSONObject().put("completedAt", System.currentTimeMillis()).put("sdk", android.os.Build.VERSION.SDK_INT).put("runtime", "Android Emulator")
                .put("opening", true).put("manual", true).put("rotationNoNewRequest", true)
                .put("offlineCachePreserved", true).put("recovered", true)
            File(context.filesDir, "device-qa/result.json").writeText(report.toString(2))
        } finally {
            shell("cmd connectivity airplane-mode ${if (originalAirplane == "1") "enable" else "disable"}")
            shell("svc wifi enable")
        }
    }
}
