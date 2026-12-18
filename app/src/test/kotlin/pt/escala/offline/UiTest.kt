package pt.escala.offline

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.math.BigDecimal

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val vm get() = ViewModelProvider(ui.activity)[ScheduleViewModel::class.java]
    @Before fun ready() {
        ui.runOnIdle { vm.demo(DemoScenario.TEST_BASELINE); vm.rates(1600,1600) }
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.snapshot != null && vm.state.value.settings.scenario == DemoScenario.TEST_BASELINE && vm.state.value.settings.name1=="Pessoa Exemplo" && vm.state.value.settings.name2=="Pessoa Exemplo" && vm.state.value.settings.rateAt("demo-1",java.time.LocalDate.of(2032,5,7)) == 1600L }
        ui.waitForIdle()
    }
    private fun screenshot(name: String) {
        ui.runOnIdle {
            val view = ui.activity.window.decorView
            val bitmap = android.graphics.Bitmap.createBitmap(view.width,view.height,android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            val file = File("build/screenshots/$name.png"); file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
        }
    }
    private fun settings() { ui.onNodeWithTag("nav-1").performClick() }
    private fun calendar() { ui.onNodeWithTag("nav-2").performClick(); ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("calendar-month-view")); ui.onNodeWithTag("calendar-month-view").performClick() }
    private fun placeSettings(id:Int) { settings(); ui.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("place-settings-$id")); ui.onNodeWithTag("place-settings-$id").performClick() }
    private fun openPlace(id:Int) { ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("place-demo-$id")); ui.onNodeWithTag("place-demo-$id").performClick() }
    private fun scenario(value: DemoScenario) {
        settings()
        ui.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("open-tests"))
        ui.onNodeWithTag("open-tests").performClick()
        ui.onNodeWithTag("testing-list").performScrollToNode(hasTestTag("scenario-${value.name}"))
        ui.onNodeWithTag("scenario-${value.name}").performClick()
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.scenario == value }
    }
    @Test fun identityCoverageAndCleanHomeMatchRequestedDesign() {
        ui.onNodeWithTag("app-name").assertTextEquals("EntreTurnos")
        ui.onNodeWithText("PESSOAL").assertDoesNotExist()
        ui.onNodeWithText("Ficheiros oficiais · consulta pessoal").assertDoesNotExist()
        ui.onNodeWithText("Ajustar preço por hora").assertDoesNotExist()
        ui.onNodeWithText("PRÓXIMOS TURNOS").assertExists()
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-coverage"))
        ui.onNodeWithTag("month-coverage").assertTextEquals("2 de 20 dias de funcionamento com turnos")
        ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("216.00")))
        ui.onNodeWithText("Os turnos deste mês").assertDoesNotExist()
        screenshot("11-entreturnos-mes")
    }
    @Test fun calendarDayEntriesScopePreviewAndBackWithoutWrite() {
        calendar()
        ui.onNodeWithTag("calendar-tab").performScrollToNode(hasTestTag("add-calendar-2032-05-07"))
        ui.onNodeWithTag("add-calendar-2032-05-07").performClick()
        ui.onNodeWithText("Todos os locais deste dia").assertExists()
        ui.onNodeWithTag("calendar-confirm").assertDoesNotExist()
        ui.onNodeWithContentDescription("Voltar").performClick()
        ui.onNodeWithTag("nav-0").performClick()
        openPlace(1)
        ui.onNodeWithTag("place-details").performScrollToNode(hasTestTag("add-calendar-2032-05-07"))
        ui.onNodeWithTag("add-calendar-2032-05-07").performClick()
        ui.onNodeWithText("Todos os locais deste dia").assertDoesNotExist()
        ui.onNodeWithText("Local B").assertDoesNotExist()
    }
    @Test fun placeOpensOnlyItsOwnDaysAndShowsDailyEarnings() {
        openPlace(1)
        ui.onNodeWithTag("place-hours").assertTextEquals("9 h 0 min")
        ui.onNodeWithTag("place-details").performScrollToNode(hasTestTag("day-amount-2032-05-07"))
        ui.onNodeWithTag("day-amount-2032-05-07").assertTextEquals(euros(BigDecimal("144.00")))
        ui.onNodeWithText("Local B").assertDoesNotExist()
        screenshot("12-local-dias")
        ui.onNodeWithContentDescription("Voltar").performClick()
        openPlace(2)
        ui.onNodeWithTag("place-hours").assertTextEquals("4 h 30 min")
    }
    @Test fun settingsHasConventionalRowsAndDataOutsideHome() {
        settings()
        ui.onNodeWithText("LOCAIS").assertIsDisplayed()
        ui.onNodeWithTag("place-settings-1").assertIsDisplayed()
        screenshot("13-definicoes")
        ui.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("open-data"))
        ui.onNodeWithTag("open-data").performClick()
        ui.onNodeWithText("Escalas consultadas").assertExists()
        ui.onNodeWithText("Os ficheiros de origem são sempre apenas de leitura.").assertExists()
    }
    @Test fun personalNoticesHideStructuralWorkbookDiagnostics() {
        settings()
        ui.onNodeWithTag("settings-list").performScrollToNode(hasTestTag("open-notices"))
        ui.onNodeWithTag("open-notices").performClick()
        ui.onNodeWithText("Não há informações adicionais sobre os seus turnos neste mês.").assertIsDisplayed()
        ui.onNodeWithText("INVALID_DAY",substring=true).assertDoesNotExist()
        scenario(DemoScenario.REJECTED_DATES)
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasText("Há um turno seu cuja data não conseguimos confirmar. Peça a confirmação ao responsável pela escala."))
        ui.onNodeWithText("Há um turno seu cuja data não conseguimos confirmar. Peça a confirmação ao responsável pela escala.").assertIsDisplayed()
    }
    @Test fun namesAndPricesRemainEditable() {
        placeSettings(1)
        ui.onNodeWithTag("edit-name-1").performClick()
        ui.onNodeWithTag("name-input").performTextReplacement("Pessoa Exemplo Silva")
        ui.onNodeWithText("Guardar").performClick()
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.name1 == "Pessoa Exemplo Silva" }
        Assert.assertEquals("Pessoa Exemplo",vm.state.value.settings.name2)
        ui.runOnIdle { vm.demo(DemoScenario.TEST_BASELINE) }
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.name1 == "Pessoa Exemplo" }
        ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("place-price-1"))
        ui.onNodeWithTag("place-price-1").performClick()
        ui.onNodeWithTag("rate-value").performTextReplacement("-1")
        ui.onNodeWithTag("save-rates").assertIsNotEnabled()
        ui.onNodeWithTag("rate-value").performTextReplacement("20,00")
        ui.onNodeWithTag("price-all").performClick()
        ui.onNodeWithTag("rates-editor").performScrollToNode(hasTestTag("save-rates"))
        ui.onNodeWithTag("save-rates").performClick()
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.rateAt("demo-1",java.time.LocalDate.of(2032,5,7)) == 2000L }
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("month-earnings"))
        ui.onNodeWithTag("month-earnings").assertTextEquals(euros(BigDecimal("252.00")))
    }
    @Test fun emptyAndReadErrorStillHaveExplicitRecovery() {
        scenario(DemoScenario.EMPTY)
        ui.onNodeWithText("Sem turnos para mostrar").performScrollTo().assertIsDisplayed()
        scenario(DemoScenario.READ_ERROR)
        ui.onNodeWithText("Teste: não foi possível ler os dados").assertIsDisplayed()
        ui.onNodeWithTag("month-earnings").assertDoesNotExist()
        ui.onNodeWithText("Voltar à minha escala").performClick()
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.scenario == DemoScenario.STANDARD }
        ui.onNodeWithTag("home-configure-sources").performClick()
        ui.onNodeWithTag("place-editor").assertIsDisplayed()
        ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("place-link"))
        ui.onNodeWithTag("place-link").performTextInput("http://example.sharepoint.com/file")
        ui.onNodeWithText("Use um link HTTPS do SharePoint ou OneDrive.").assertExists()
        ui.onNodeWithTag("place-editor").performScrollToNode(hasTestTag("save-place"))
        ui.onNodeWithTag("save-place").assertIsNotEnabled()
    }

    @Test fun workplaceEditorLetsTheUserCorrectTheNameAndConfirmThePause() {
        val state = ScreenState(
            loading = false,
            settings = Settings(name1 = "Pessoa Síntese"),
            sourceLinks = listOf("https://example.sharepoint.com/synthetic"),
        )
        var saved: WorkplaceDraft? = null
        ui.runOnUiThread {
            ui.activity.setContent {
                EscalaTheme(darkTheme = true) {
                    PlaceEditor(state, 1, {}, { saved = it }, {}, {}, {}, {}) {
                        listOf("Pessoa Exemplo Síntese", "Modelo Fictício")
                    }
                }
            }
        }
        val editor = ui.onNodeWithTag("place-editor")
        editor.performScrollToNode(hasTestTag("name-suggestion-0"))
        ui.onNodeWithTag("name-suggestion-0").performClick()
        editor.performScrollToNode(hasTestTag("pick-name-from-list"))
        ui.onNodeWithTag("pick-name-from-list").assertIsDisplayed()
        editor.performScrollToNode(hasTestTag("break-30"))
        ui.onNodeWithTag("break-30").performClick().assertIsSelected()
        editor.performScrollToNode(hasTestTag("save-place"))
        ui.onNodeWithTag("save-place").performClick()
        ui.runOnIdle {
            Assert.assertEquals("Pessoa Exemplo Síntese", saved?.exactName)
            Assert.assertEquals(30, saved?.preference?.unpaidBreakMinutes)
            Assert.assertEquals(state.sourceLinks.single(), saved?.link)
        }
    }

    @Test @Config(qualifiers = "w393dp-h852dp-night-xhdpi") fun darkThemeAndLargeTextKeepPlacesAccessible() {
        settings()
        ui.onNodeWithTag("open-appearance").performClick()
        ui.onNodeWithTag("appearance-LIGHT").assertIsSelected()
        ui.onNodeWithTag("appearance-DARK").performClick()
        ui.waitUntil(15000) { vm.appearance.value == AppAppearance.DARK }
        ui.runOnIdle { org.robolectric.RuntimeEnvironment.setFontScale(1.5f) }
        ui.activityRule.scenario.recreate()
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.snapshot != null && vm.appearance.value == AppAppearance.DARK }
        ui.onNodeWithTag("appearance-DARK").assertIsSelected()
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithTag("schedule-list").performScrollToNode(hasTestTag("place-demo-2"))
        ui.onNodeWithTag("place-demo-2").assertIsDisplayed()
        screenshot("14-escuro-texto-grande")
        ui.onNodeWithTag("place-demo-2").performClick()
        ui.onNodeWithTag("place-hours").assertTextEquals("4 h 30 min")
    }
    @Test fun monthAndYearValidationRemainFunctional() {
        ui.onNodeWithTag("choose-month").performClick()
        ui.onNodeWithTag("year-input").performTextReplacement("0")
        ui.onNodeWithText("Ver mês").assertIsNotEnabled()
        ui.onNodeWithTag("year-input").performTextReplacement("2033")
        ui.onNodeWithText("Ver mês").performClick()
        ui.waitUntil(15000) { !vm.state.value.loading && vm.state.value.settings.month.year == 2033 }
        ui.onNodeWithTag("choose-month").assertTextEquals("Maio 2033")
    }
}
