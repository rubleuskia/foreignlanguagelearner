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
