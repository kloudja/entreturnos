package pt.escala.offline

import android.app.Application
import android.os.ParcelFileDescriptor.AutoCloseInputStream
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeGestureDeviceTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun verticalDiagonalAndCancelledDragsCrossHomeControlsWithoutActivatingThem() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val emulator = AutoCloseInputStream(automation.executeShellCommand("getprop ro.kernel.qemu"))
            .bufferedReader().use { it.readText().trim() }
        assertEquals("Run this fixture on a disposable emulator", "1", emulator)

        val prefs = Preferences(ApplicationProvider.getApplicationContext<Application>())
        val original = runBlocking { prefs.flow.first() }
        try {
            runBlocking {
                prefs.demo(DemoScenario.TEST_BASELINE)
                (1..2).forEach { id ->
                    val place = original.place("demo-$id")
                    if (!place.enabled) prefs.place(id, place.copy(enabled = true))
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                lateinit var vm: ScheduleViewModel
                activity.onActivity { vm = ViewModelProvider(it)[ScheduleViewModel::class.java] }
                ui.waitUntil(30_000) { !vm.state.value.loading && vm.state.value.syncFinishedAt > 0 }

                val list = ui.onNodeWithTag("schedule-list")
                val hero = ui.onNodeWithTag("next-shift")
                val initialHeroTop = hero.fetchSemanticsNode().boundsInRoot.top
                val initialSync = vm.state.value.syncFinishedAt
                ui.onNodeWithTag("sync-global").performTouchInput {
                    swipe(center, center - Offset(0f, 84.dp.toPx()), durationMillis = 550)
                }
                assertTrue("A slow drag from the refresh button must scroll home",
                    hero.fetchSemanticsNode().boundsInRoot.top < initialHeroTop)
                assertEquals(initialSync, vm.state.value.syncFinishedAt)

                list.performScrollToIndex(0)
                val heroAction = ui.onNodeWithTag("next-shift-calendar")
                heroAction.performTouchInput {
                    down(center)
                    moveTo(center - Offset(12.dp.toPx(), 28.dp.toPx()), delayMillis = 150)
                    cancel()
                }
                ui.onNodeWithTag("calendar-tab").assertDoesNotExist()
                val afterCancel = hero.fetchSemanticsNode().boundsInRoot.top
                heroAction.performTouchInput {
                    swipe(center, center - Offset(30.dp.toPx(), 92.dp.toPx()), durationMillis = 300)
                }
                assertTrue("A diagonal drag must continue to scroll after a cancelled gesture",
                    hero.fetchSemanticsNode().boundsInRoot.top < afterCancel)
                ui.onNodeWithTag("calendar-tab").assertDoesNotExist()

                val card = ui.onNodeWithTag("place-demo-1")
                list.performScrollToNode(hasTestTag("place-demo-1"))
                val cardTop = card.fetchSemanticsNode().boundsInRoot.top
                card.performTouchInput {
                    swipe(center, center + Offset(18.dp.toPx(), 94.dp.toPx()), durationMillis = 110)
                }
                ui.onNodeWithTag("place-details").assertDoesNotExist()
                assertTrue("A fast drag from a location card must move the list back",
                    !card.isDisplayed() || card.fetchSemanticsNode().boundsInRoot.top > cardTop)
                list.performScrollToNode(hasTestTag("place-demo-1"))
                card.performTouchInput { click(center) }
                ui.onNodeWithTag("place-details").assertIsDisplayed()
            }
        } finally {
            runBlocking {
                if (original.scenario != DemoScenario.CUSTOM) prefs.demo(original.scenario)
                prefs.month(original.month)
                if (original.name1.isNotBlank() && original.name2.isNotBlank()) prefs.names(original.name1, original.name2)
                (1..2).forEach { id ->
                    val place = original.place("demo-$id")
                    if (!place.enabled) prefs.place(id, place)
                }
            }
        }
    }
}
