import XCTest

/// LIVE-01…03: what a person sees after the model has answered about a phrase of a book.
final class PhraseInContextFlowTests: XCTestCase {
    private let sentence = "Kot ma ważny powód: ten duży pies to jego najlepszy przyjaciel na świecie."

    /// Opens the book whose second sentence goes over two lines of a cue and over the next cue, and selects a word of it.
    @MainActor private func selectAWord(at place: CGVector = CGVector(dx: 100, dy: 13), _ arguments: String...) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--split-sentence-fixture",
                               "-reader.text-layout", "pages"] + arguments
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        let page = app.staticTexts.matching(NSPredicate(format: "value BEGINSWITH %@ OR label BEGINSWITH %@", "Pies śpi", "Pies śpi")).firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 10))
        page.waitUntilStill()
        page.coordinate(withNormalizedOffset: .zero).withOffset(place).tap()
        let selected = app.staticTexts["reader.selection.text"]
        XCTAssertTrue(selected.waitForExistence(timeout: 5))
        XCTAssertTrue(sentence.contains(selected.label) && selected.label != "śpi", "a word of the second sentence: \(selected.label)")
        return app
    }

    @MainActor private func attach(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name; shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor func testTheTranslationIsSeenOnTheHalfSheetWithItsWholeSentenceBelow() {
        let app = selectAWord("--selection-translation-fixture")
        app.buttons["reader.selection.explain"].tap()
        let translation = app.buttons["preview.copy-translation"], add = app.buttons["preview.add-to-dictionary"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        add.waitUntilStill()
        XCTAssertTrue(translation.waitForExistence(timeout: 5), "the translation is on the sheet without scrolling")
        attach(app, "Half sheet")
        XCTAssertGreaterThan(app.navigationBars["Translate in Context"].frame.minY, app.frame.height * 0.3, "the sheet is still half the screen")
        XCTAssertLessThanOrEqual(translation.frame.maxY, add.frame.minY)
        app.swipeUp()
        let source = app.staticTexts[sentence]
        for _ in 0..<4 where !source.exists { app.swipeUp() }
        attach(app, "Source sentence")
        XCTAssertTrue(source.exists, "the whole sentence, in one line")
    }

    /// Half a screen has no room for the phrase, its translation and the button at this size: the sheet opens whole.
    @MainActor func testTheTranslationIsSeenAtTheLargestTextSize() {
        let app = selectAWord(at: CGVector(dx: 60, dy: 130), "--selection-translation-fixture", "-UIPreferredContentSizeCategoryName",
                              "UICTContentSizeCategoryAccessibilityXXXL")
        let explain = app.buttons["reader.selection.explain"]
        for _ in 0..<4 where !explain.isHittable { app.swipeLeft() }
        explain.tap()
        let translation = app.staticTexts["Кот"], add = app.buttons["preview.add-to-dictionary"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        add.waitUntilStill()
        XCTAssertTrue(translation.waitForExistence(timeout: 5))
        attach(app, "Largest text")
        XCTAssertLessThanOrEqual(translation.frame.maxY, add.frame.minY)
    }

    @MainActor func testTheAnswerIsPlainTextOnTheScreenAndInTheNote() {
        let app = selectAWord("--sentence-question-fixture")
        let ask = app.buttons["reader.selection.ask"]
        XCTAssertTrue(ask.waitForExistence(timeout: 5))
        ask.tap()
        XCTAssertEqual(app.staticTexts["ask.sentence"].firstMatch.label, sentence)
        let chip = app.buttons["ask.chip.grammar"]
        XCTAssertTrue(chip.waitForExistence(timeout: 5))
        chip.waitUntilStill()
        chip.tap()
        let answer = app.staticTexts["ask.answer"]
        for _ in 0..<4 where !answer.waitForExistence(timeout: 1) { app.swipeUp() }
        let plain = "Здесь глагол стоит в прошедшем времени, потому что действие уже завершилось:\n• czytał — читал"
        XCTAssertEqual(answer.label, plain)
        // One text: two of them beside each other were two columns on a narrow screen.
        let footer = app.staticTexts.matching(identifier: "ask.footer")
        for _ in 0..<3 where !footer.firstMatch.exists { app.swipeUp() }
        XCTAssertEqual(footer.count, 1)
        XCTAssertEqual(footer.firstMatch.label, "Answered by the app server · 29 of 30 questions left today")
        let save = app.buttons["ask.save-answer"]
        for _ in 0..<4 where !(save.exists && save.isHittable) { app.swipeUp() }
        attach(app, "Answer")
        save.waitUntilStill()
        save.tap()
        XCTAssertTrue(app.buttons["Answer saved"].waitForExistence(timeout: 5))
        app.buttons["Close"].tap()
        app.navigationBars.buttons.firstMatch.tap()
        app.selectTab("Dictionary")
        let entry = app.buttons["dictionary.entry.\(sentence)"]
        XCTAssertTrue(entry.waitForExistence(timeout: 5))
        entry.tap()
        let note = app.descendants(matching: .any)["dictionary.note-editor"].firstMatch
        for _ in 0..<6 where !note.exists { app.swipeUp() }
        XCTAssertTrue((note.value as? String)?.hasSuffix("A: \(plain)") ?? false, "\(String(describing: note.value))")
    }

    /// The first three lines of a passage used to end before the phrase.
    @MainActor func testAFoldedPassageOfACardHasItsPhrase() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--long-context-fixture"]
        app.launch()
        app.selectTab("Dictionary")
        app.startRound()
        let passage = app.staticTexts["learn.source-context"], more = app.buttons["learn.context-more"]
        XCTAssertTrue(passage.waitForExistence(timeout: 5))
        attach(app, "Folded passage")
        XCTAssertTrue(more.exists)
        XCTAssertTrue(passage.label.hasPrefix("Przy bramie") && passage.label.hasSuffix("…") && passage.label.contains("dzień dobry"), passage.label)
        for _ in 0..<3 where !more.isHittable { app.swipeUp() }
        more.waitUntilStill()
        more.tap()
        XCTAssertTrue(more.waitForNonExistence(timeout: 5))
        XCTAssertTrue(passage.label.hasPrefix("W słoneczny poranek") && passage.label.hasSuffix("z Krakowa."), passage.label)
    }
}
