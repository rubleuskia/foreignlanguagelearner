import XCTest

final class WordAudioTimingFlowTests: XCTestCase {
    @MainActor func testExistingBookOffersPhraseAudioUpdatePicker() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture"]
        app.launch()
        let story = app.staticTexts["Reading vocabulary story"].firstMatch
        XCTAssertTrue(story.waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        let resources = app.buttons["book.resources"]
        XCTAssertTrue(resources.waitForExistence(timeout: 10))
        resources.tap()
        let update = app.buttons["reader.update-phrase-audio"]
        XCTAssertTrue(update.waitForExistence(timeout: 10))
        XCTAssertTrue(update.isHittable)
        update.tap()
        // The system picker's own controls are not used: see assertFileImporterPresented.
        app.assertFileImporterPresented(covering: resources, closedMenuItem: update)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Update phrase audio — book archive picker"
        screenshot.lifetime = .keepAlways
        add(screenshot)
    }
}
