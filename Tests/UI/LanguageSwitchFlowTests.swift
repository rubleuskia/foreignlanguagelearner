import XCTest

/// R2-IOS1-02: after a language change every visited tab and every screen left open in it is in the new language.
final class LanguageSwitchFlowTests: XCTestCase {
    /// The learner's own text in the fixtures: Russian translations stay Russian in any interface language.
    private static let content = ["добрый день", "до свидания", "здравствуйте", "Русский"]

    @MainActor func testVisitedTabsAndOpenScreensFollowTheLanguage() throws {
        continueAfterFailure = true
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--test-russian-ui", "--reset-interface-language", "--learning-ux-fixture",
                               "--catalog-navigation-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        // Leave a screen open in the catalog and in the dictionary, and visit the activity.
        app.selectTab("Каталог")
        let requests = app.buttons["catalog.requests"]
        XCTAssertTrue(requests.waitForExistence(timeout: 10))
        requests.tap()
        XCTAssertTrue(app.buttons["catalog.request.antek"].waitForExistence(timeout: 5))
        app.selectTab("Словарь")
        let phrase = app.buttons["dictionary.entry.dzień dobry"]
        XCTAssertTrue(phrase.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Новые"].exists)
        app.selectTab("Активность")
        XCTAssertTrue(app.segmentedControls.buttons["День"].waitForExistence(timeout: 10))

        choose("English", in: app, library: "Библиотека")
        app.selectTab("Activity")
        XCTAssertTrue(app.segmentedControls.buttons["Day"].waitForExistence(timeout: 5))
        try assertNoRussian(app, "Activity")
        app.selectTab("Dictionary")
        XCTAssertTrue(app.staticTexts["New"].firstMatch.waitForExistence(timeout: 5))
        try assertNoRussian(app, "Dictionary")
        app.selectTab("Catalog")
        try assertNoRussian(app, "Import requests")
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["catalog.requests"].waitForExistence(timeout: 5))
        try assertNoRussian(app, "Catalog")

        // The other direction with a phrase page open.
        app.selectTab("Dictionary")
        phrase.tap()
        XCTAssertTrue(app.navigationBars.buttons["Dictionary"].waitForExistence(timeout: 5))
        choose("Русский", in: app, library: "Library")
        app.selectTab("Словарь")
        XCTAssertTrue(app.navigationBars.buttons["Словарь"].waitForExistence(timeout: 5))
        choose("English", in: app, library: "Библиотека")
        app.selectTab("Dictionary")
        try assertNoRussian(app, "Phrase page")
    }

    @MainActor private func choose(_ language: String, in app: XCUIApplication, library: String) {
        app.selectTab(library)
        app.buttons["library.settings"].tap()
        let picker = app.buttons["settings.interface-language"]
        XCTAssertTrue(picker.waitForExistence(timeout: 5))
        picker.tap()
        app.buttons[language].firstMatch.tap()
        XCTAssertTrue(picker.waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["library.settings"].waitForExistence(timeout: 5))
    }

    @MainActor private func assertNoRussian(_ app: XCUIApplication, _ screen: String,
                                            file: StaticString = #filePath, line: UInt = #line) throws {
        func texts(_ element: any XCUIElementSnapshot) -> [String] {
            [element.label, element.title, element.value as? String ?? "", element.placeholderValue ?? ""]
                + element.children.flatMap(texts)
        }
        let russian = Set(try texts(app.snapshot())).filter { text in
            let own = Self.content.reduce(text) { $0.replacingOccurrences(of: $1, with: "") }
            return own.range(of: "[А-Яа-яЁё]", options: .regularExpression) != nil
        }
        XCTAssertEqual(russian.sorted(), [], "\(screen) keeps the previous language", file: file, line: line)
    }
}
