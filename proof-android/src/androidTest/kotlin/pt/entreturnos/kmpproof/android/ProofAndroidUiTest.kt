package pt.entreturnos.kmpproof.android

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProofAndroidUiTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun syntheticImportCancelConfirmAndColdRestartPersistenceWorkOnAndroid() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cleanIntent = Intent(context, ProofMainActivity::class.java).apply {
            putExtra(ProofMainActivity.EXTRA_RESET_STORAGE, true)
        }

        ActivityScenario.launch<ProofMainActivity>(cleanIntent).use {
            composeRule.onNodeWithText("EntreTurnos · Prova KMP-01").assertIsDisplayed()
            composeRule.onNodeWithTag("btn_pick_file").assertIsDisplayed()
            composeRule.onNodeWithTag("btn_load_synthetic").performClick()

            // Preview staged -> cancel writes nothing
            composeRule.onNodeWithTag("preview_title").assertIsDisplayed()
            composeRule.onNodeWithTag("btn_cancel_preview").performClick()
            composeRule.onNodeWithTag("tab_schedule").performClick()
            composeRule.onNodeWithTag("schedule_empty").assertIsDisplayed()

            // Stage again -> confirm persists locally
            composeRule.onNodeWithTag("tab_import").performClick()
            composeRule.onNodeWithTag("btn_load_synthetic").performClick()
            composeRule.onNodeWithTag("preview_title").assertIsDisplayed()
            composeRule.onNodeWithTag("btn_confirm_import").performClick()

            composeRule.onNodeWithText("Guardado localmente").assertIsDisplayed()
            composeRule.onNodeWithText("6 turnos · 1530 min decorridos · 1515 min trabalhados · 3 avisos").assertIsDisplayed()
        }

        // Cold restart without reset -> must restore from local disk
        val relaunchIntent = Intent(context, ProofMainActivity::class.java)
        ActivityScenario.launch<ProofMainActivity>(relaunchIntent).use {
            composeRule.onNodeWithText("Restaurado após reinício").assertIsDisplayed()
            composeRule.onNodeWithText("6 turnos · 1530 min decorridos · 1515 min trabalhados · 3 avisos").assertIsDisplayed()
        }
    }
}
