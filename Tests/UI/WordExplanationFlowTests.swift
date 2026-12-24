import XCTest

final class WordExplanationFlowTests: XCTestCase {
    @MainActor
    func testInlineExplanationExpandsAndCollapsesWithoutLosingTranslation() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--learning-context-fixture",
                               "--word-explanation-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        app.startRound()
        app.buttons["learn.preview-learn"].tap()
        XCTAssertFalse(app.buttons["word-explanation.toggle.0"].exists)
        app.buttons["learn.check"].tap()
        let word = app.buttons["word-explanation.toggle.0"]
        XCTAssertTrue(word.waitForExistence(timeout: 5))
        if !word.isHittable { app.swipeUp() }
        XCTAssertFalse(app.staticTexts["In simple words"].exists)
        word.tap()
        XCTAssertTrue(app.staticTexts["In simple words"].waitForExistence(timeout: 5))
        if !app.staticTexts["Example sentences"].isHittable { app.swipeUp() }
        XCTAssertTrue(app.staticTexts["Example sentences"].exists)
        XCTAssertTrue(app.staticTexts["miłego dnia"].exists)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "Inline word explanation"
        attachment.lifetime = .keepAlways
        add(attachment)
        if !word.isHittable { app.swipeDown() }
        word.tap()
        XCTAssertFalse(app.staticTexts["In simple words"].exists)
        word.waitUntilStill()
        word.tap()
        XCTAssertTrue(app.staticTexts["In simple words"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["learn.translation"].label, "добрый день")
    }

    /// R3-IOS2-09: the explanation itself is Russian, the headings are the interface's.
    @MainActor
    func testHeadingsFollowTheInterfaceLanguage() {
        continueAfterFailure = false
        for (language, tab, headings) in [("ru", "Словарь", ["Простыми словами", "Здесь", "Примеры предложений"]),
                                          ("pl", "Słownik", ["Prostymi słowami", "Tutaj", "Przykładowe zdania"])] {
            let app = XCUIApplication()
            app.launchArguments = ["--uitesting", "--test-russian-ui", "-interface.language.v1", language,
                                   "--learning-ux-fixture", "--learning-context-fixture", "--word-explanation-fixture"]
            app.launch()
            app.buttons[tab].firstMatch.tap()
            app.startRound()
            let word = app.buttons["word-explanation.toggle.0"]
            for _ in 0..<6 where !(word.exists && word.isHittable) { app.swipeUp() }
            word.tap()
            for heading in headings {
                XCTAssertTrue(app.staticTexts[heading].waitForExistence(timeout: 5), "\(language): \(heading)")
            }
            app.terminate()
        }
    }
}
