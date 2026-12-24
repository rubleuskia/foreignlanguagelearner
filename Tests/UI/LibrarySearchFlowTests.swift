import XCTest

/// R3-IOS1-07, R3-IOS1-08, R3-IOS2-01: one rule for the three searches. Case, diacritics, "ł" and spaces around the
/// query do not matter.
final class LibrarySearchFlowTests: XCTestCase {
    @MainActor private func launch(_ arguments: String...) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"] + arguments
        app.launch()
        app.waitForLibraryStartup()
        return app
    }

    @MainActor private func type(_ text: String, into field: XCUIElement) {
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        if let value = field.value as? String, !value.isEmpty, value != field.placeholderValue {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: value.count))
        }
        field.typeText(text)
        XCTAssertEqual(field.value as? String, text, "The keyboard leaves the query as typed")
    }

    @MainActor func testLibraryFindsPolishTitlesTypedWithoutPolishLetters() {
        let app = launch("--progressive-books-fixture", "--polish-titles-fixture")
        let field = app.textFields["library.search"]
        func row(_ title: String) -> XCUIElement {
            app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.' AND label BEGINSWITH %@", title)).firstMatch
        }
        for (query, title, other) in [("laka", "Łąka o świcie", "Lalka"), ("lalka ", "Lalka", "Łąka"), (" ksiezyc", "Żaba i księżyc", "Lalka")] {
            type(query, into: field)
            XCTAssertTrue(row(title).waitForExistence(timeout: 5), "“\(query)” finds \(title)")
            XCTAssertFalse(row(other).exists, "“\(query)” does not find \(other)")
        }
        type("  ", into: field)
        XCTAssertTrue(row("Lalka").waitForExistence(timeout: 5), "Spaces alone are not a query")
    }

    @MainActor func testCatalogFindsAnAuthorTypedWithoutPolishLetters() {
        let app = launch("--catalog-navigation-fixture")
        app.selectTab("Catalog")
        type("boleslaw ", into: app.searchFields.firstMatch)
        XCTAssertTrue(app.staticTexts["No books found"].waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Lalka'")).firstMatch.waitForExistence(timeout: 5))
    }

    @MainActor func testDictionaryFindsAPhraseTypedWithoutPolishLetters() {
        let app = launch("--learning-ux-fixture")
        app.selectTab("Dictionary")
        type("dzien ", into: app.searchFields.firstMatch)
        XCTAssertTrue(app.buttons["dictionary.entry.dzień dobry"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["dictionary.entry.do widzenia"].exists)
    }
}
