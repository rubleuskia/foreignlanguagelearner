import XCTest

/// R2-IOS1-03, IOS1-02, IOS2-06: Russian at the accessibility sizes. Beside a control, a count or a cover the text had
/// less width than one word ("Все / кни / ги"), so there these go under one another.
final class LargeTextLibraryFlowTests: XCTestCase {
    private static let sizes = ["UICTContentSizeCategoryAccessibilityM", "UICTContentSizeCategoryAccessibilityXXXL"]

    @MainActor private func launch(_ size: String?, _ fixtures: String...) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--test-russian-ui", "--reset-interface-language"] + fixtures
            + (size.map { ["-UIPreferredContentSizeCategoryName", $0] } ?? [])
        app.launch()
        app.waitForLibraryStartup()
        return app
    }

    @MainActor private func scroll(to element: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<8 where !element.exists || element.frame.midY > app.frame.height * 0.75 {
            app.swipeUp(velocity: .slow)
        }
        XCTAssertTrue(element.exists)
    }

    @MainActor func testShelfStacksAtAccessibilitySizes() {
        continueAfterFailure = false
        for size in Self.sizes {
            let app = launch(size, "--reading-vocabulary-fixture")
            let next = app.buttons["library.continue"]
            XCTAssertTrue(next.waitForExistence(timeout: 10))
            scroll(to: next, in: app)
            capture(app, "Large text \(size) — shelf")
            let sort = app.buttons["Недавние"].firstMatch
            scroll(to: sort, in: app)
            let heading = app.staticTexts["Все книги"].firstMatch
            XCTAssertTrue(heading.exists)
            XCTAssertLessThanOrEqual(heading.frame.maxY, sort.frame.minY + 1)
            capture(app, "Large text \(size) — section heading")
            let row = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.'")).firstMatch
            scroll(to: row, in: app)
            XCTAssertGreaterThan(row.frame.width, app.frame.width * 0.8, "The cover and the menu leave the row its width")
            app.swipeUp(velocity: .slow)
            capture(app, "Large text \(size) — book row")
            row.tap()
            XCTAssertTrue(app.navigationBars["О книге"].waitForExistence(timeout: 5))
            app.swipeUp(velocity: .slow)
            capture(app, "Large text \(size) — book statistics")
            app.swipeUp(velocity: .slow)
            capture(app, "Large text \(size) — book chapters")
            app.swipeUp()
            capture(app, "Large text \(size) — book chapters, end")
            app.terminate()
        }
    }

    /// R3-IOS2-06: "Новых слов: 3…" instead of 3 159. The row gave the text the height of one line.
    @MainActor func testTheNumberOfNewWordsIsShownWhole() {
        continueAfterFailure = false
        let app = launch(Self.sizes[1], "--reading-vocabulary-fixture", "--many-new-words-fixture")
        let count = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'library.vocabulary.'")).firstMatch
        let phrases = app.staticTexts["Фразы: 0"].firstMatch
        scroll(to: phrases, in: app)
        XCTAssertTrue(count.label.filter(\.isNumber) == "3159", count.label)
        capture(app, "Large text — number of new words")
        XCTAssertGreaterThan(count.frame.height, phrases.frame.height * 1.5, "The line does not fit the width, so it takes two")
    }

    @MainActor func testDictionaryStacksAtAccessibilitySizes() {
        continueAfterFailure = false
        for size in Self.sizes {
            let app = launch(size, "--learning-ux-fixture")
            app.selectTab("Словарь")
            let first = app.staticTexts["dictionary.stats.level.1"], second = app.staticTexts["dictionary.stats.level.2"]
            scroll(to: second, in: app)
            XCTAssertEqual(first.frame.maxX, second.frame.maxX, accuracy: 2)
            XCTAssertLessThanOrEqual(first.frame.maxY, second.frame.minY + 1)
            capture(app, "Large text \(size) — dictionary levels")
            let phrase = app.buttons["dictionary.entry.dzień dobry"]
            scroll(to: phrase, in: app)
            capture(app, "Large text \(size) — dictionary row")
            app.terminate()
        }
    }

    /// "Нет сохранённы…": the title of the empty dictionary was cut to one line.
    @MainActor func testEmptyDictionaryTitleIsNotCutAtAccessibilitySizes() {
        continueAfterFailure = false
        let app = launch("UICTContentSizeCategoryAccessibilityM")
        app.selectTab("Словарь")
        let title = app.staticTexts["Нет сохранённых фраз"], line = app.staticTexts["dictionary.count"]
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        capture(app, "Large text — empty dictionary")
        // The element holds the icon too: 5.1 counter lines high with one line of the title, 6.7 with both.
        XCTAssertGreaterThan(title.frame.height, line.frame.height * 5.9, "The title takes two lines")
    }

    @MainActor func testOrdinarySizeKeepsTheCompactShelfAndDictionary() {
        continueAfterFailure = false
        let app = launch(nil, "--learning-ux-fixture")
        let sort = app.buttons["Недавние"].firstMatch, heading = app.staticTexts["Все книги"].firstMatch
        scroll(to: sort, in: app)
        XCTAssertEqual(heading.frame.midY, sort.frame.midY, accuracy: 8)
        capture(app, "Ordinary text — shelf")
        app.selectTab("Словарь")
        let first = app.staticTexts["dictionary.stats.level.1"], fourth = app.staticTexts["dictionary.stats.level.4"]
        XCTAssertTrue(fourth.waitForExistence(timeout: 5))
        XCTAssertEqual(first.frame.midY, fourth.frame.midY, accuracy: 2)
        let phrase = app.buttons["dictionary.entry.dzień dobry"]
        XCTAssertLessThan(phrase.frame.height, 90, "Two short lines, so a screen holds about ten phrases")
        capture(app, "Ordinary text — dictionary")
    }

    /// R2-IOS1-05
    @MainActor func testBookFilesNameTheMissingTextInTheInterfaceLanguage() {
        continueAfterFailure = false
        let app = launch(nil, "--progressive-books-fixture")
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Audio example'")).firstMatch
        scroll(to: row, in: app)
        row.tap()
        let menu = app.buttons["book.resources"].firstMatch
        XCTAssertTrue(app.buttons["book.continue"].waitForExistence(timeout: 5))
        menu.tap()
        app.buttons["Файлы книги"].tap()
        XCTAssertTrue(app.navigationBars["Файлы книги"].waitForExistence(timeout: 5))
        capture(app, "Book files — Russian")
        func shown(_ text: String) -> Bool {
            app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@ OR value CONTAINS %@", text, text)).firstMatch.exists
        }
        XCTAssertTrue(shown("Не добавлено"))
        XCTAssertFalse(shown("Not added"))
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }
}
