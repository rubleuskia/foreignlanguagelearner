import XCTest

/// IOS2-06: at the largest text size a phrase has the whole width of the practice card and of its page. Beside its
/// buttons its words were broken by letters.
final class LargeTextPracticeFlowTests: XCTestCase {
    @MainActor private func launch() -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--test-russian-ui",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        app.buttons["Словарь"].firstMatch.tap()
        return app
    }

    @MainActor func testPracticeCardStacksThePhraseAndItsButtons() {
        let app = launch()
        app.startRound()
        let translation = app.buttons["learn.translation"], edit = app.buttons["learn.edit"]
        XCTAssertTrue(translation.waitForExistence(timeout: 5))
        XCTAssertGreaterThanOrEqual(edit.frame.minY, translation.frame.maxY)
        XCTAssertGreaterThanOrEqual(app.buttons["learn.copy-original"].frame.minY, app.staticTexts["learn.original"].frame.maxY)
    }

    @MainActor func testPhrasePageStacksTheTranslationAndItsButtons() {
        let app = launch()
        let phrase = app.buttons["dictionary.entry.dzień dobry"]
        for _ in 0..<6 where !(phrase.exists && phrase.isHittable) { app.swipeUp() }
        phrase.tap()
        let translation = app.staticTexts["dictionary.detail-translation"], edit = app.buttons["dictionary.edit-translation"]
        XCTAssertTrue(translation.waitForExistence(timeout: 5))
        XCTAssertGreaterThanOrEqual(edit.frame.minY, translation.frame.maxY)
        XCTAssertGreaterThanOrEqual(app.buttons["dictionary.copy-translation"].frame.minY, edit.frame.maxY)
    }
}
