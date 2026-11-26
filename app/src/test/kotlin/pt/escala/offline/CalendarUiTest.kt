package pt.escala.offline

import android.app.Application
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.*
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val input = testInput(testShift(), testShift(start = "14:00", end = "18:00", legend = "A21"))
    private val gateway = FakeCalendarGateway()
    private val store = MemoryCalendarLinks()
    private lateinit var vm: CalendarViewModel
    @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
    private val main = newSingleThreadContext("calendar-ui-test")
    @OptIn(ExperimentalCoroutinesApi::class)
    @Before fun dispatcher() { Dispatchers.setMain(main) }
    @OptIn(ExperimentalCoroutinesApi::class)
    @After fun closeDispatcher() { if (::vm.isInitialized) vm.viewModelScope.cancel(); Dispatchers.resetMain(); main.close() }
    private fun fakeScreen() {
        ui.runOnIdle {
            vm = CalendarViewModel(ui.activity.application, CalendarImporter(gateway, store))
            vm.input(input)
            ui.activity.setContent { EscalaTheme {
                val state by vm.state.collectAsState()
                CalendarScreen(input, state, choose = vm::choose, confirm = vm::confirm, back = vm::leave)
            } }
            vm.destinations(true)
        }
        try { ui.waitUntil(15000) { vm.state.value.destinations.size == 2 } }
        catch (e: Throwable) { throw AssertionError("Fake state: ${vm.state.value}", e) }
    }
    private fun select() {
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-destination-1"))
        ui.onNodeWithTag("calendar-destination-1").performClick()
        ui.waitUntil(15000) { vm.state.value.plan != null }
    }
    @Test fun explicitSelectionPreviewAndCancelDoNotWrite() {
        fakeScreen(); assertNull(vm.state.value.target); assertEquals(0, gateway.writes)
        select()
        ui.onNodeWithTag("calendar-destination-1").assertIsSelected()
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-counts"))
        ui.onNodeWithTag("calendar-counts").assertTextEquals("2 novos · 0 já adicionados · 0 alterações · 0 para revisão")
        assertEquals(0, gateway.writes)
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-cancel"))
        ui.onNodeWithTag("calendar-cancel").performClick()
        assertEquals(0, gateway.writes); assertNull(vm.state.value.plan)
    }
    @Test fun finalConfirmationAndRepeatedTapWriteExactlyOnceAndReportResult() {
        fakeScreen(); select()
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-confirm"))
        ui.onNodeWithTag("calendar-confirm").assertIsEnabled().performClick()
        ui.runOnIdle { vm.confirm() }
        ui.waitUntil(15000) { vm.state.value.result != null }
        assertEquals(2, gateway.writes)
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-result"))
        ui.onNodeWithTag("calendar-result").assertTextContains("2 adicionados", substring = true)
        ui.onNodeWithTag("calendar-retry").performScrollTo().performClick()
        ui.waitUntil(15000) { vm.state.value.plan != null }
        assertEquals(2, vm.state.value.plan!!.keeps); assertEquals(2, gateway.writes)
        ui.onNodeWithTag("calendar-confirm").assertDoesNotExist()
    }
    @Test fun changedSourceClearsPlanAndRestoredViewModelHasNoWriteAuthorization() {
        fakeScreen(); select()
        ui.runOnIdle { vm.input(input.copy(revision = "new")) }
        assertNull(vm.state.value.plan)
        ui.runOnIdle {
            val restored = CalendarViewModel(ui.activity.application, CalendarImporter(gateway, store))
            restored.input(input); restored.confirm()
            assertNull(restored.state.value.plan)
        }
        assertEquals(0, gateway.writes)
    }
    @Test fun revisionsKeepDestinationLoadingAndCheckedIntervalsInSync() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val delayedGateway = object : CalendarGateway by gateway {
            override fun calendars(): List<CalendarDestination> {
                entered.countDown()
                check(release.await(15, TimeUnit.SECONDS))
                return gateway.calendars()
            }
        }
        val revised = input.copy(candidates = input.candidates.takeLast(1), revision = "revised")
        val remaining = revised.candidates.single().id
        try {
            ui.runOnIdle {
                vm = CalendarViewModel(ui.activity.application, CalendarImporter(delayedGateway, store))
                vm.destinations(true)
            }
            assertTrue(entered.await(15, TimeUnit.SECONDS))
            ui.runOnIdle {
                vm.input(input)
                vm.input(revised)
                assertTrue(vm.state.value.loading)
                vm.toggle(remaining)
                assertEquals(setOf(remaining), vm.state.value.selectedIds)
            }
        } finally {
            release.countDown()
        }
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.destinations.isNotEmpty() }
        ui.runOnIdle { vm.choose(testDestination()) }
        ui.waitUntil(15000) { vm.state.value.plan != null }
        assertEquals(listOf(remaining), vm.state.value.plan!!.rows.map { it.candidate.id })
        assertEquals(0, gateway.writes)
    }
    @Test fun revisionDuringConfirmationLeavesAConsistentRetrySelection() {
        val pause = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val delayedGateway = object : CalendarGateway by gateway {
            override fun calendars(): List<CalendarDestination> {
                if (pause.getAndSet(false)) {
                    entered.countDown()
                    check(release.await(15, TimeUnit.SECONDS))
                }
                return gateway.calendars()
            }
        }
        ui.runOnIdle {
            vm = CalendarViewModel(ui.activity.application, CalendarImporter(delayedGateway, store))
            vm.input(input)
            vm.destinations(true)
        }
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.destinations.isNotEmpty() }
        ui.runOnIdle { vm.choose(testDestination()) }
        ui.waitUntil(15000) { vm.state.value.plan != null }
        val revised = input.copy(candidates = input.candidates.takeLast(1), revision = "revised-during-write")
        val remaining = revised.candidates.single().id
        try {
            ui.runOnIdle { pause.set(true); vm.confirm() }
            assertTrue(entered.await(15, TimeUnit.SECONDS))
            ui.runOnIdle { vm.input(revised) }
        } finally {
            release.countDown()
        }
        ui.waitUntil(15000) { vm.state.value.result != null }
        assertTrue(vm.state.value.result!!.stale)
        assertEquals(0, gateway.writes)
        assertEquals(setOf(remaining), vm.state.value.selectedIds)
        ui.runOnIdle { vm.choose(testDestination()) }
        ui.waitUntil(15000) { vm.state.value.plan != null }
        assertEquals(listOf(remaining), vm.state.value.plan!!.rows.map { it.candidate.id })
    }
    @Test fun permissionRevokedBeforeConfirmNeverWrites() {
        fakeScreen(); select(); gateway.reject = true
        ui.runOnIdle { vm.confirm() }
        ui.waitUntil(15000) { vm.state.value.result != null }
        assertTrue(vm.state.value.result!!.stale); assertEquals(0, gateway.writes)
    }
    @Test fun deniedEmptyAndBusyStatesHaveUsefulControlsAndNoAutomaticRequest() {
        var asks = 0
        ui.runOnUiThread { ui.activity.setContent { EscalaTheme { CalendarScreen(input, CalendarUiState(), denied = true, allow = { asks++ }) } } }
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-permission"))
        assertEquals(0, asks)
        ui.onNodeWithTag("calendar-permission").performClick(); assertEquals(1, asks)
        ui.runOnUiThread { ui.activity.setContent { EscalaTheme { CalendarScreen(input, CalendarUiState(permission = true)) } } }
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasText("Não há um calendário Google", substring = true))
        ui.onNodeWithText("Atualizar lista").assertIsDisplayed()
        ui.runOnUiThread { ui.activity.setContent { EscalaTheme { CalendarScreen(input, CalendarUiState(permission = true, busy = true, destinations = gateway.targets)) } } }
        ui.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-destination-1"))
        ui.onNodeWithTag("calendar-destination-1").assertIsNotEnabled()
    }
    @Test fun privateFileJournalSurvivesRestartAndCorruptionFailsClosed() = runBlocking {
        val directory = File(ui.activity.cacheDir, "calendar-unit-${System.nanoTime()}").apply { mkdirs() }
        val first = CalendarImporter(gateway, FileCalendarLinks(directory))
        first.execute(first.plan(input, testDestination()), { input }, AtomicBoolean(false))
        assertEquals(2, CalendarImporter(gateway, FileCalendarLinks(directory)).plan(input, testDestination()).keeps)
        File(directory, "calendar-links-v1.json").writeText("invalid")
        assertTrue(runCatching { first.plan(input, testDestination()) }.isFailure)
        assertEquals(2, gateway.writes)
    }
    @Test fun adapterRechecksReadAndWritePermissionsBeforeEveryOperation() {
        val app = ui.activity.application
        val shadow = org.robolectric.Shadows.shadowOf(app)
        val read = android.Manifest.permission.READ_CALENDAR; val write = android.Manifest.permission.WRITE_CALENDAR
        shadow.denyPermissions(read, write)
        val adapter = AndroidCalendarGateway(app)
        assertTrue(runCatching { adapter.calendars() }.exceptionOrNull() is SecurityException)
        shadow.grantPermissions(read)
        assertFalse(calendarPermissions(app))
        shadow.grantPermissions(write)
        assertTrue(calendarPermissions(app))
        shadow.denyPermissions(read)
        assertTrue(runCatching { adapter.event(1) }.exceptionOrNull() is SecurityException)
        assertTrue(runCatching { adapter.insert(testDestination(), input.candidates.first().fields!!) }.exceptionOrNull() is SecurityException)
        assertEquals(0, gateway.writes)
    }
}
