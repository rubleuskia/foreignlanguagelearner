import XCTest

/// IOS2-06: at the largest text size a phrase has the whole width of the practice card and of its page. Beside its
/// buttons its words were broken by letters.
final class LargeTextPracticeFlowTests: XCTestCase {
    @MainActor private func launch(_ fixtures: String...) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--test-russian-ui", "--reset-interface-language",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] + fixtures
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

    /// R3-IOS2-08: beside each other the translation in context and its button were columns a few letters wide.
    @MainActor func testTranslationInContextAndItsButtonHaveTheWholeWidth() {
        let app = launch("--learning-context-fixture")
        app.startRound()
        let button = app.buttons["learn.use-context-translation"], translation = app.staticTexts["learn.context-translation"]
        for _ in 0..<12 where !(button.exists && button.isHittable) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(button.isHittable)
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "Translation in context"; shot.lifetime = .keepAlways
        add(shot)
        XCTAssertGreaterThanOrEqual(button.frame.minY, translation.frame.maxY)
        XCTAssertGreaterThan(button.frame.width, app.frame.width / 2)
        XCTAssertLessThan(button.frame.height, app.frame.height / 3)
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
