import XCTest

final class InterfaceLanguageFlowTests: XCTestCase {
    @MainActor func testRussianDefaultAndEnglishSwitchAcrossTabs() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--test-russian-ui", "--reset-interface-language", "--learning-ux-fixture"]
        app.launch()
        XCTAssertTrue(app.tabBars.buttons["Библиотека"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.navigationBars["Библиотека"].exists)
        // A second tab built in Russian: its title must follow the language too, not only tabs opened later.
        app.tabBars.buttons["Словарь"].tap()
        XCTAssertTrue(app.navigationBars["Словарь"].waitForExistence(timeout: 5))
        app.tabBars.buttons["Библиотека"].tap()
        app.openSettings()
        let picker = app.buttons["settings.interface-language"]
        // Short drags without inertia: the sign-in button has to stay on the screen with the picker. A swipe scrolls it away,
        // and iOS 27 then removes its row.
        for _ in 0..<5 where !(picker.exists && picker.isHittable) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45)),
                       withVelocity: .slow, thenHoldForDuration: 0.3)
        }
        let signIn = app.buttons["account.google"]
        XCTAssertEqual(signIn.label, "Войти через Google")
        picker.tap()
        app.buttons["English"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 5))
        XCTAssertEqual(signIn.label, "Sign in with Google")
        picker.tap()
        app.buttons["Polski"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Ustawienia"].waitForExistence(timeout: 5))
        XCTAssertEqual(signIn.label, "Zaloguj się przez Google")
        XCTAssertTrue(app.tabBars.buttons["Biblioteka"].exists)
        picker.tap()
        app.buttons["English"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 5))
        let licenses = app.buttons["settings.licenses"]
        for _ in 0..<5 where !licenses.isHittable { app.swipeUp() }
        licenses.tap()
        XCTAssertTrue(app.staticTexts["licenses.zipfoundation"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 5))
        app.selectTab("Library")
        XCTAssertTrue(app.navigationBars["Library"].waitForExistence(timeout: 5))
        app.tabBars.buttons["Catalog"].tap()
        XCTAssertTrue(app.navigationBars["Catalog"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.tabBars.buttons["Practice"].exists)
        app.tabBars.buttons["Dictionary"].tap()
        XCTAssertTrue(app.navigationBars["Dictionary"].waitForExistence(timeout: 5))
        app.buttons["dictionary.repeat"].tap()
        XCTAssertTrue(app.buttons["learn.start"].waitForExistence(timeout: 5))
    }

    /// R3-IOS2-02: "Do powtórki…" hid the number of phrases to repeat, while "Wszystkie" beside it had room to spare.
    @MainActor func testPolishDictionaryFilterShowsEveryTitleWhole() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--test-russian-ui", "-interface.language.v1", "pl", "--learning-ux-fixture"]
        app.launch()
        app.selectTab("Słownik")
        let filter = app.segmentedControls["dictionary.filter"]
        XCTAssertTrue(filter.waitForExistence(timeout: 5))
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "Polish dictionary filter"; shot.lifetime = .keepAlways
        add(shot)
        let font = UIFont.systemFont(ofSize: 13, weight: .semibold)
        for segment in filter.buttons.allElementsBoundByIndex {
            let text = (segment.label as NSString).size(withAttributes: [.font: font]).width
            XCTAssertGreaterThan(segment.frame.width, text + 10, "\(segment.label) and the margins of its segment")
        }
    }
}
