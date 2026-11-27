import XCTest

final class EntreTurnosProofUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func attachScreenshot(_ name: String) {
        let screenshot = XCUIScreen.main.screenshot()
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func element(_ app: XCUIApplication, id: String, fallbackLabel: String? = nil) -> XCUIElement {
        let byId = app.descendants(matching: .any)[id].firstMatch
        if byId.exists {
            return byId
        }
        if let label = fallbackLabel {
            let byLabel = app.descendants(matching: .any)[label].firstMatch
            if byLabel.exists {
                return byLabel
            }
        }
        return byId
    }

    private func waitForElement(_ app: XCUIApplication, id: String, fallbackLabel: String? = nil, timeout: TimeInterval = 20) -> XCUIElement {
        let byId = app.descendants(matching: .any)[id].firstMatch
        if byId.waitForExistence(timeout: timeout) {
            return byId
        }
        if let label = fallbackLabel {
            let predicate = NSPredicate(format: "label CONTAINS[c] %@", label)
            let byLabel = app.descendants(matching: .any).matching(predicate).firstMatch
            if byLabel.waitForExistence(timeout: 5) {
                return byLabel
            }
        }
        XCTFail("Expected element '\(id)' (fallback '\(fallbackLabel ?? "-")') was not found.\nHierarchy:\n\(app.debugDescription)")
        return byId
    }

    func testSyntheticImportCancelConfirmAndColdRestartPersistence() throws {
        // 1. Fresh launch with reset storage
        let app = XCUIApplication()
        app.launchArguments = ["--reset-proof-storage"]
        app.launch()

        let loadSynthetic = waitForElement(app, id: "btn_load_synthetic", fallbackLabel: "Abrir escala sintética (KMP-01)")
        let pickFile = waitForElement(app, id: "btn_pick_file", fallbackLabel: "Selecionar ficheiro XLSX")
        XCTAssertTrue(pickFile.exists)
        attachScreenshot("01-ios-import-initial")

        // 2. Stage synthetic schedule -> preview -> cancel writes nothing
        loadSynthetic.tap()
        _ = waitForElement(app, id: "preview_title", fallbackLabel: "Pré-visualização da escala")
        attachScreenshot("02-ios-preview")

        let cancelBtn = waitForElement(app, id: "btn_cancel_preview", fallbackLabel: "Cancelar")
        cancelBtn.tap()

        let scheduleTab = waitForElement(app, id: "tab_schedule", fallbackLabel: "Escala")
        scheduleTab.tap()
        _ = waitForElement(app, id: "schedule_empty", fallbackLabel: "Nenhuma escala confirmada")

        // 3. Return to Import -> stage again -> confirm persistence
        let importTab = waitForElement(app, id: "tab_import", fallbackLabel: "Importar")
        importTab.tap()
        waitForElement(app, id: "btn_load_synthetic", fallbackLabel: "Abrir escala sintética (KMP-01)").tap()
        _ = waitForElement(app, id: "preview_title", fallbackLabel: "Pré-visualização da escala")
        let confirmBtn = waitForElement(app, id: "btn_confirm_import", fallbackLabel: "Confirmar")
        confirmBtn.tap()

        let summaryBeforeRestart = waitForElement(
            app,
            id: "confirmed_summary",
            fallbackLabel: "6 turnos · 1530 min decorridos · 1515 min trabalhados · 3 avisos"
        )
        XCTAssertTrue(summaryBeforeRestart.exists)
        let digestBefore = element(app, id: "confirmed_digest").label
        attachScreenshot("03-ios-confirmed")

        // 4. Terminate and relaunch WITHOUT reset -> confirm persisted schedule restored after restart
        app.terminate()
        let relaunched = XCUIApplication()
        relaunched.launchArguments = []
        relaunched.launch()

        let restoredBanner = waitForElement(
            relaunched,
            id: "persistence_badge",
            fallbackLabel: "Restaurado após reinício"
        )
        XCTAssertTrue(restoredBanner.exists)

        let summaryAfterRestart = waitForElement(
            relaunched,
            id: "confirmed_summary",
            fallbackLabel: "6 turnos · 1530 min decorridos · 1515 min trabalhados · 3 avisos"
        )
        XCTAssertTrue(summaryAfterRestart.exists)
        let digestAfter = element(relaunched, id: "confirmed_digest").label
        if !digestBefore.isEmpty {
            XCTAssertEqual(digestBefore, digestAfter)
            XCTAssertTrue(digestAfter.contains("2a3f01eb2e10"), "Expected canonical digest 2a3f01eb2e10 matching Android/JVM oracle, got: \(digestAfter)")
        }
        attachScreenshot("04-ios-restarted-persisted")
    }
}
