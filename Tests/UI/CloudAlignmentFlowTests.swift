import XCTest

final class CloudAlignmentFlowTests: XCTestCase {
    /// Own files are synchronized only with Premium: its page opens before files are chosen, and a purchase lets the learner on.
    @MainActor func testChoosingFilesNeedsPremium() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--premium-fixture"]
        app.launch()
        let menu = app.buttons["library.add-menu"]
        XCTAssertTrue(menu.waitForExistence(timeout: 15)); menu.tap()
        app.buttons["library.cloud-alignment"].tap()
        let limit = app.descendants(matching: .any)["premium.limit"].firstMatch
        XCTAssertTrue(limit.waitForExistence(timeout: 10))
        XCTAssertEqual(app.staticTexts["premium.limit"].label, "Synchronizing your own audio and text is part of Premium.")
        app.buttons["premium.done"].tap()
        XCTAssertTrue(limit.waitForNonExistence(timeout: 5))
        app.buttons["alignment.audio"].tap()
        XCTAssertTrue(limit.waitForExistence(timeout: 5), "Files cannot be chosen without Premium")
        let yearly = app.buttons["premium.buy.yearly"]
        XCTAssertTrue(yearly.waitForExistence(timeout: 5))
        if !yearly.isHittable { app.swipeUp() }
        yearly.tap()
        XCTAssertTrue(app.descendants(matching: .any)["premium.active"].firstMatch.waitForExistence(timeout: 5))
        app.buttons["premium.done"].tap()
        XCTAssertTrue(app.navigationBars["Premium"].waitForNonExistence(timeout: 5))
        app.buttons["alignment.text"].tap()
        XCTAssertFalse(app.navigationBars["Premium"].waitForExistence(timeout: 3), "With Premium the files can be chosen")
    }

    /// Audio that is a prepared catalog book is not synchronized: the catalog has it, and its page opens from here.
    @MainActor func testAudioOfACatalogBookOpensThatBookInTheCatalog() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--catalog-navigation-fixture", "--recognized-audio-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        let page = app.navigationBars["Lalka"]
        func openFromTheSynchronization() {
            app.buttons["library.add-menu"].tap()
            app.buttons["library.cloud-alignment"].tap()
            let notice = app.staticTexts["alignment.catalogBook"]
            XCTAssertTrue(notice.waitForExistence(timeout: 10))
            XCTAssertEqual(notice.label, "This book is already in the catalog, with its audio and text synchronized.")
            XCTAssertTrue(app.buttons["alignment.audio"].label.contains("subtitle-import-example.wav"), "The chosen audio stays named")
            XCTAssertFalse(app.buttons["alignment.create"].exists, "The files of a catalog book are not synchronized")
            XCTAssertFalse(app.staticTexts["alignment.notice"].exists)
            if !page.exists {
                let screenshot = XCTAttachment(screenshot: app.screenshot())
                screenshot.name = "Audio of a catalog book"; screenshot.lifetime = .keepAlways; add(screenshot)
            }
            app.buttons["alignment.openCatalogBook"].tap()
            XCTAssertTrue(page.waitForExistence(timeout: 10), "The page of the book in the catalog")
            XCTAssertTrue(app.staticTexts["catalog.status"].exists)
            XCTAssertFalse(app.buttons["alignment.audio"].exists, "The synchronization screen has closed")
        }
        // The catalog has not been opened yet.
        openFromTheSynchronization()
        // It is open on its list now, and the page of the book comes over it.
        page.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["catalog.requests"].waitForExistence(timeout: 5))
        app.selectTab("Library")
        openFromTheSynchronization()
    }

    @MainActor func testWizardValidatesAndRestoresDraftAfterRelaunch() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        func openWizard() {
            app.launch()
            let menu = app.buttons["library.add-menu"]
            XCTAssertTrue(menu.waitForExistence(timeout: 15)); menu.tap()
            app.buttons["library.cloud-alignment"].tap()
            XCTAssertTrue(app.textFields["alignment.title"].waitForExistence(timeout: 10))
        }
        openWizard()
        XCTAssertTrue(app.buttons["alignment.audio"].exists)
        XCTAssertTrue(app.buttons["alignment.text"].exists)
        XCTAssertTrue(app.staticTexts["alignment.notice"].exists, "Uploading own files is explained before the button")
        XCTAssertFalse(app.buttons["alignment.create"].isEnabled)
        let field = app.textFields["alignment.title"]
        field.tap()
        if let previous = field.value as? String, previous != "Book title" {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: previous.count))
        }
        field.typeText("Alignment draft persistence")
        app.buttons["Done"].tap()
        app.buttons["library.add-menu"].tap()
        XCTAssertTrue(app.buttons["library.cloud-alignment"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["library.youtube"].exists, "Adding YouTube videos is withdrawn")
        app.buttons["library.cloud-alignment"].tap()
        XCTAssertEqual(app.textFields["alignment.title"].value as? String, "Alignment draft persistence")
        app.terminate()
        openWizard()
        XCTAssertEqual(app.textFields["alignment.title"].value as? String, "Alignment draft persistence")
        XCTAssertFalse(app.buttons["alignment.create"].isEnabled)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Cloud alignment wizard"; screenshot.lifetime = .keepAlways; add(screenshot)
    }
}
