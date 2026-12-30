import XCTest

final class SelectionAudioFlowTests: XCTestCase {
    @MainActor func testSelectionHandleTurnsPageAndSendsWholePhraseToDictionary() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture",
                               "--slow-selection-translation-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        let text = app.textViews["reader.transcript"]
        XCTAssertTrue(text.waitForExistence(timeout: 10))
        text.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.06)).press(forDuration: 0.7)
        let end = app.descendants(matching: .any)["reader.selection.end"].firstMatch
        XCTAssertTrue(end.waitForExistence(timeout: 5))
        let number = app.staticTexts["reader.page-number"]
        let first = number.label
        let edge = text.coordinate(withNormalizedOffset: CGVector(dx: 0.99, dy: 0.45))
        end.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.1, thenDragTo: edge, withVelocity: .slow, thenHoldForDuration: 1.25)
        XCTAssertNotEqual(number.label, first, "Dragging a selection handle to the edge must turn the page")
        let next = number.label
        let start = app.descendants(matching: .any)["reader.selection.start"].firstMatch
        start.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.1,
                   thenDragTo: text.coordinate(withNormalizedOffset: CGVector(dx: 0.01, dy: 0.35)),
                   withVelocity: .slow, thenHoldForDuration: 1.25)
        XCTAssertNotEqual(number.label, next, "The start handle must also cross back to the previous page")
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Selection retained across page boundaries"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let selected = app.staticTexts["reader.selection.text"]
        XCTAssertTrue(selected.waitForExistence(timeout: 5), "The dock shows the selected phrase")
        let explain = app.buttons["reader.selection.explain"]
        XCTAssertTrue(explain.waitForExistence(timeout: 5))
        XCTAssertTrue(selected.label.contains("Kot i pies czytają książkę"), "The full selected source must reach the card")
        XCTAssertGreaterThan(selected.label.count, 100)
        explain.tap()
        let unavailable = app.staticTexts["Context is unavailable"]
        XCTAssertTrue(unavailable.waitForExistence(timeout: 5), "More than the context of one request")
        XCTAssertTrue(unavailable.isHittable, "The card goes to the explanation past a long phrase")
        XCTAssertTrue(app.buttons["reader.selection.listen"].isHittable, "Audio stays over the text")
        XCTAssertTrue(app.buttons["reader.selection.add"].isHittable, "Add is pinned at the bottom of the card")
    }

    /// Tap selects, neighbouring taps build a phrase, and Add saves at once
    /// with an undo toast, even though contextual translation is not set up.
    @MainActor func testTapBuildsPhraseAndAddSavesWithUndoWithoutTranslationSetup() {
        continueAfterFailure = false
        let app = XCUIApplication()
        // The consent an earlier test gave stays on the simulator; this argument hides it.
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture", "-contextAnalysis.cloudEnabled", "NO"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        let text = app.textViews["reader.transcript"]
        XCTAssertTrue(text.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["reader.page-number"].waitForExistence(timeout: 10))
        let page = app.readerPage(startingWith: "Kot i pies")
        XCTAssertTrue(page.waitForExistence(timeout: 10))
        // Centres of "pies" and "czytają" on the first line.
        let origin = page.coordinate(withNormalizedOffset: .zero)
        let pies = origin.withOffset(CGVector(dx: 66, dy: 13))
        let czytaja = origin.withOffset(CGVector(dx: 127, dy: 13))
        pies.tap()
        let selected = app.staticTexts["reader.selection.text"]
        XCTAssertTrue(selected.waitForExistence(timeout: 5), "A short tap selects a word")
        XCTAssertEqual(selected.label, "pies")
        XCTAssertFalse(app.staticTexts["reader.explanation.sentence"].exists, "Selecting explains nothing")
        czytaja.tap()
        XCTAssertTrue(app.staticTexts["pies czytają"].waitForExistence(timeout: 5), "A neighbouring tap extends the phrase")
        pies.tap()
        XCTAssertTrue(app.staticTexts["czytają"].waitForExistence(timeout: 5), "Tapping the first word shrinks the phrase")
        pies.tap()
        XCTAssertTrue(app.staticTexts["pies czytają"].waitForExistence(timeout: 5))
        let dock = XCTAttachment(screenshot: app.screenshot())
        dock.name = "Selection dock"; dock.lifetime = .keepAlways; add(dock)
        app.buttons["reader.selection.add"].tap()
        let toast = app.descendants(matching: .any)["reader.toast"]
        XCTAssertTrue(toast.waitForExistence(timeout: 5), "Add saves at once and confirms with a toast")
        XCTAssertTrue(app.staticTexts["Sign in to your account to use contextual translation."].waitForExistence(timeout: 5))
        XCTAssertEqual(app.alerts.count, 0, "No blocking error")
        XCTAssertTrue(app.buttons["reader.toast.settings"].exists)
        let saved = XCTAttachment(screenshot: app.screenshot())
        saved.name = "Added toast"; saved.lifetime = .keepAlways; add(saved)
        app.buttons["reader.toast.undo"].tap()
        XCTAssertFalse(toast.exists)
        pies.tap()
        czytaja.tap()
        XCTAssertTrue(app.staticTexts["pies czytają"].waitForExistence(timeout: 5))
        let addButton = app.buttons["reader.selection.add"]
        XCTAssertEqual(addButton.label, "Add to Dictionary", "Undo removed the entry")
        addButton.tap()
        XCTAssertTrue(toast.waitForExistence(timeout: 5))
        pies.tap()
        czytaja.tap()
        XCTAssertTrue(app.staticTexts["pies czytają"].waitForExistence(timeout: 5))
        XCTAssertEqual(addButton.label, "In Dictionary")
        app.buttons["reader.selection.close"].tap()
        XCTAssertFalse(selected.waitForExistence(timeout: 2))
        XCTAssertTrue(app.buttons["Play"].isHittable, "Closing the dock returns the player")
    }

    @MainActor func testTapBetweenParagraphsSelectsNothing() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        let text = app.textViews["reader.transcript"]
        XCTAssertTrue(text.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["reader.page-number"].waitForExistence(timeout: 10))
        let blank = text.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95))
        blank.tap()
        blank.press(forDuration: 0.8)
        XCTAssertFalse(app.staticTexts["reader.selection.text"].waitForExistence(timeout: 2))
        XCTAssertFalse(app.descendants(matching: .any)["reader.selection.start"].exists)
    }

    @MainActor func testPlayWhileDictionaryTranslationIsLoading() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture",
                               "--slow-selection-translation-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        let transcript = app.textViews["reader.transcript"]
        XCTAssertTrue(transcript.waitForExistence(timeout: 10))
        // Selection needs a press on a glyph: margins and gaps select nothing.
        let line = app.readerPage(startingWith: "Kot i kot")
        XCTAssertTrue(line.waitForExistence(timeout: 10))
        line.coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.5)).press(forDuration: 1)
        let explain = app.buttons["reader.selection.explain"]
        XCTAssertTrue(explain.waitForExistence(timeout: 5))
        explain.tap()
        XCTAssertTrue(app.staticTexts["Translating phrase…"].waitForExistence(timeout: 5))
        let play = app.buttons["reader.selection.listen"]
        XCTAssertTrue(play.waitForExistence(timeout: 5))
        play.tap()
        XCTAssertTrue(play.label.hasPrefix("Pause"))
        XCTAssertTrue(app.staticTexts["Translating phrase…"].exists)
        // Translation must finish even when audio starts first; Add then saves it.
        XCTAssertTrue(app.staticTexts["Кот"].waitForExistence(timeout: 25))
        let save = app.buttons["reader.selection.add"]
        XCTAssertTrue(save.isHittable)
        save.tap()
        XCTAssertTrue(save.wait(for: \.label, toEqual: "In Dictionary", timeout: 5))
        XCTAssertTrue(app.staticTexts["reader.explanation.sentence"].exists, "The explanation being read stays open")
        app.buttons["reader.selection.close"].tap()
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 5))
        app.buttons["Play"].tap()
        XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
    }
}
