import XCTest

final class ReadingVocabularyFlowTests: XCTestCase {
    @MainActor func testAutoTranslationPolishDialogueOpensExactlyOneSentence() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--punctuation-pages-fixture", "--auto-translation-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        XCTAssertTrue(app.staticTexts["reader.page-number"].waitForExistence(timeout: 10))
        app.readerOption("reader.parallel-text.tap").tap()
        let ready = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            !app.progressIndicators["Translating page…"].exists
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 10), .completed)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Polish dialogue — only yellow words have dotted markers"
        screenshot.lifetime = .keepAlways; add(screenshot)
        app.textViews["reader.transcript"].firstMatch.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: 36, dy: 37)).tap()
        XCTAssertTrue(app.staticTexts["reader.selection.sentence-translation"].waitForExistence(timeout: 5),
                      "A tap selects a word; the card has the translation of its sentence")
        app.buttons["reader.selection.explain"].tap()
        XCTAssertTrue(app.staticTexts["Leon począł biegać po pokoju i trząść rękoma."].waitForExistence(timeout: 5))
        let original = XCTAttachment(screenshot: app.screenshot())
        original.name = "Original — exactly one sentence"; original.lifetime = .keepAlways; add(original)
    }

    /// The free requests are used up: the page shows one line in place of its translations, with the way to Premium while it
    /// is on sale and without "Retry", and its pages can be turned.
    @MainActor func testUsedUpRequestsLeaveOneLineInPlaceOfTheTranslations() {
        continueAfterFailure = false
        for (fixture, onSale) in [("--premium-fixture", true), ("--book-limit-fixture", false)] {
            let app = XCUIApplication()
            app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture", "--trial-exhausted-fixture", fixture]
            app.launch()
            XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
            openReader(app)
            let number = app.staticTexts["reader.page-number"]
            XCTAssertTrue(number.waitForExistence(timeout: 10))
            let firstPage = number.label
            app.readerOption("reader.parallel-text.tap").tap()
            let line = app.staticTexts["reader.translation-limit"]
            XCTAssertTrue(line.waitForExistence(timeout: 10), fixture)
            XCTAssertEqual(line.label, "You have used all free contextual translation requests.")
            XCTAssertFalse(app.buttons["reader.retry-auto-translation"].exists, "Another attempt cannot help")
            let premium = app.buttons["reader.translation-limit.premium"]
            XCTAssertEqual(premium.waitForExistence(timeout: 3), onSale, fixture)
            let screenshot = XCTAttachment(screenshot: app.screenshot())
            screenshot.name = "Parallel text — the free requests are used up, \(onSale ? "Premium on sale" : "not on sale")"
            screenshot.lifetime = .keepAlways; add(screenshot)
            if onSale {
                premium.tap()
                XCTAssertTrue(app.staticTexts["premium.limit"].waitForExistence(timeout: 10))
                app.buttons["premium.done"].tap()
                XCTAssertTrue(line.waitForExistence(timeout: 5))
            }
            app.buttons["Next page"].tap()
            let changed = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in number.label != firstPage }, object: nil)
            XCTAssertEqual(XCTWaiter.wait(for: [changed], timeout: 5), .completed, "Nothing is pending: the page turns")
            app.terminate()
        }
    }

    /// Without an account no attempt succeeds: the page offers the sign-in, not "Retry".
    @MainActor func testParallelTextOffersTheSignInToAGuest() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture", "--signed-out-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        app.readerOption("reader.parallel-text.tap").tap()
        let signIn = app.buttons["reader.translation-setup.sign-in"]
        XCTAssertTrue(signIn.waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["reader.retry-auto-translation"].exists, "Another attempt cannot help")
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Parallel text — a guest is offered the sign-in"
        screenshot.lifetime = .keepAlways; add(screenshot)
        signIn.tap()
        XCTAssertTrue(app.staticTexts["Sign in to get translations with context"].waitForExistence(timeout: 5))
    }

    @MainActor func testAutoTranslationBlocksButtonsAndSwipeUntilDisabled() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture",
                               "--auto-translation-fixture", "--slow-auto-translation-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        let number = app.staticTexts["reader.page-number"]
        XCTAssertTrue(number.waitForExistence(timeout: 10))
        let firstPage = number.label
        let toggle = app.readerOption("reader.parallel-text.tap")
        XCTAssertTrue(toggle.exists)
        XCTAssertFalse(toggle.isSelected)
        toggle.tap()
        app.buttons["Next page"].tap()
        let alert = app.alerts["Translations in progress"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        XCTAssertEqual(number.label, firstPage)
        alert.buttons["OK"].tap()
        app.textViews["reader.transcript"].firstMatch.swipeLeft()
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        XCTAssertEqual(number.label, firstPage)
        alert.buttons["OK"].tap()
        let enabled = app.readerOption("reader.parallel-text.tap")
        XCTAssertTrue(enabled.isSelected)
        app.openReaderOption("reader.parallel-text.off").tap()
        app.buttons["Next page"].tap()
        let changed = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in number.label != firstPage }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [changed], timeout: 5), .completed)
    }

    @MainActor func testAutoTranslationOpensSavedSentenceAndAddsItToDictionary() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture", "--auto-translation-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        XCTAssertTrue(app.staticTexts["reader.page-number"].waitForExistence(timeout: 10))
        app.readerOption("reader.parallel-text.tap").tap()
        // Wait for the first saved anchor; tap through the text's normal hit-testing path.
        let text = app.textViews["reader.transcript"].firstMatch
        let point = text.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 36, dy: 37))
        let ready = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            text.value as? String != nil && !app.progressIndicators["Translating page…"].exists
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 10), .completed)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Auto translation page"; screenshot.lifetime = .keepAlways
        add(screenshot)
        point.tap()
        XCTAssertTrue(app.staticTexts["reader.selection.sentence-translation"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["reader.explanation.sentence"].exists, "A tap selects a word and explains nothing")
        // Long press selects as well and keeps the dock.
        app.buttons["reader.selection.close"].tap()
        point.press(forDuration: 0.8)
        XCTAssertTrue(app.buttons["reader.selection.explain"].waitForExistence(timeout: 5))
    }

    /// The precise translation of a whole sentence is the only one left: in the open card, in the closed one and on the page.
    @MainActor func testAPreciseTranslationOfAWholeSentenceReplacesTheOneOfThePage() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--selection-translation-fixture", "-reader.text-layout", "pages"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        XCTAssertTrue(app.staticTexts["reader.page-number"].waitForExistence(timeout: 10))
        app.readerOption("reader.parallel-text.under").tap()
        let page = app.readerPage(startingWith: "Kot i kot")
        XCTAssertTrue(page.waitForExistence(timeout: 10))
        page.waitUntilStill()
        let word = page.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 12, dy: 13))
        word.tap()
        let sentence = app.staticTexts["reader.selection.sentence-translation"], next = app.buttons["reader.selection.next-word"]
        XCTAssertTrue(sentence.waitForExistence(timeout: 5))
        XCTAssertEqual(sentence.label, "Кот и кот.")
        next.tap()
        XCTAssertTrue(app.staticTexts["Kot i"].waitForExistence(timeout: 5))
        next.tap()
        XCTAssertTrue(app.staticTexts["Kot i kot"].waitForExistence(timeout: 5))
        app.buttons["reader.selection.explain"].tap()
        XCTAssertTrue(app.buttons["reader.explanation.precise"].waitForExistence(timeout: 5))
        XCTAssertEqual(sentence.label, "Кот и кот.")
        app.buttons["reader.explanation.precise"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["reader.explanation.is-precise"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertEqual(sentence.label, "Котик")
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "Precise sentence"; shot.lifetime = .keepAlways; add(shot)
        app.buttons["reader.selection.close"].tap()
        page.waitUntilStill()
        let after = XCTAttachment(screenshot: app.screenshot())
        after.name = "Page after"; after.lifetime = .keepAlways; add(after)
        word.tap()
        XCTAssertTrue(sentence.waitForExistence(timeout: 5))
        XCTAssertEqual(sentence.label, "Котик", "another word of the sentence shows its new translation")
    }

    @MainActor func testTextLayoutSwitchKeepsReadingPlaceAndSavedChoice() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        func choose(_ title: String) {
            app.buttons["reader.options"].tap()
            app.buttons[title].firstMatch.tap()
        }
        if !app.staticTexts["reader.page-number"].waitForExistence(timeout: 3) { choose("Book pages") }
        XCTAssertTrue(app.staticTexts["reader.page-number"].waitForExistence(timeout: 10))
        app.buttons["Next page"].tap()
        let page = app.staticTexts["reader.page-number"].label
        choose("Vertical scrolling")
        XCTAssertTrue(app.textViews["reader.transcript"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["reader.page-number"].exists)
        choose("Book pages")
        XCTAssertTrue(app.staticTexts["reader.page-number"].waitForExistence(timeout: 10))
        XCTAssertEqual(app.staticTexts["reader.page-number"].label, page)
        choose("Vertical scrolling")
        app.navigationBars.buttons.firstMatch.tap()
        openReader(app)
        XCTAssertTrue(app.textViews["reader.transcript"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["reader.page-number"].exists)
        choose("Book pages")
    }

    @MainActor func testReaderTopBarIsOneRowWithReadingOptionsMenu() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        XCTAssertTrue(app.staticTexts["reader.page-number"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.segmentedControls["Reading mode"].exists)
        XCTAssertFalse(app.buttons["reader.vocabulary-details"].exists)
        // Reading options live in the "Aa" menu, not in a second row above the text.
        XCTAssertFalse(app.openReaderOption("reader.new-words").exists)
        XCTAssertFalse(app.openReaderOption("reader.parallel-text.tap").exists)
        let options = app.buttons["reader.options"]
        XCTAssertTrue(options.isHittable)
        XCTAssertLessThan(options.frame.maxY, app.textViews["reader.transcript"].firstMatch.frame.minY + 1)
        let toggle = app.readerOption("reader.new-words")
        let wasOn = toggle.isSelected
        XCTAssertTrue(app.openReaderOption("reader.parallel-text.tap").exists)
        XCTAssertTrue(app.buttons["Vertical scrolling"].exists)
        toggle.tap()
        XCTAssertNotEqual(app.readerOption("reader.new-words").isSelected, wasOn)
        app.openReaderOption("reader.new-words").tap()
        XCTAssertEqual(app.readerOption("reader.new-words").isSelected, wasOn)
        app.openReaderOption("reader.new-words").tap()
        app.readerOption("reader.new-words").tap() // leave the shared preference as it was
        XCTAssertFalse(app.openReaderOption("reader.new-words").exists)
    }

    @MainActor func testAudioAdvancesWholePhrasePagesAndFollowStaysAtBottom() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        let number = app.staticTexts["reader.page-number"]
        XCTAssertTrue(number.waitForExistence(timeout: 10))
        XCTAssertTrue(number.label.hasPrefix("1 /"))
        app.buttons["Play"].tap()
        let advanced = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            let current = Int(number.label.components(separatedBy: " / ")[0]) ?? 0
            return current > 1
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [advanced], timeout: 10), .completed)
        app.buttons["Pause"].tap()
        let audioPage = number.label
        app.buttons["Next page"].tap()
        let follow = app.buttons["Follow audio"]
        XCTAssertTrue(follow.waitForExistence(timeout: 5))
        XCTAssertGreaterThan(follow.frame.midY, app.textViews["reader.transcript"].frame.maxY)
        follow.tap()
        XCTAssertEqual(number.label, audioPage)
    }

    /// IOS2-01 and IOS2-08: a page turned by hand in a timed chapter is where the book reopens, and
    /// "Follow audio" is offered only while the page differs from the audio's.
    @MainActor func testManualPageIsRestoredAndFollowAudioHidesOnTheAudioPage() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture"]
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        let number = app.staticTexts["reader.page-number"]
        XCTAssertTrue(number.waitForExistence(timeout: 10))
        XCTAssertTrue(number.label.hasPrefix("1 /"), number.label)
        XCTAssertFalse(number.label.hasSuffix("/ 1"), "The fixture has several pages: \(number.label)")
        let follow = app.buttons["Follow audio"]
        XCTAssertFalse(follow.exists, "The first page is the audio's page")
        app.buttons["Next page"].tap()
        XCTAssertTrue(follow.waitForExistence(timeout: 3), "A page away from the audio offers Follow audio")
        app.buttons["Previous page"].tap()
        XCTAssertTrue(follow.waitForNonExistence(timeout: 3), "Back on the audio's page the button is gone")
        app.buttons["Next page"].tap()
        app.buttons["Next page"].tap()
        XCTAssertTrue(number.label.hasPrefix("3 /"), number.label)
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        openReader(app)
        XCTAssertTrue(number.waitForExistence(timeout: 10))
        let restored = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label BEGINSWITH '3 /'"), object: number)
        XCTAssertEqual(XCTWaiter.wait(for: [restored], timeout: 5), .completed, "The reader reopens on the page it left: \(number.label)")
        XCTAssertTrue(follow.waitForExistence(timeout: 3), "The audio is still on page 1, so following is offered")
    }

    @MainActor private func openReader(_ app: XCUIApplication) {
        if app.buttons["library.continue"].exists {
            app.buttons["library.continue"].tap()
        } else {
            if !app.buttons["book.continue"].exists { app.staticTexts["Reading vocabulary story"].firstMatch.tap() }
            let resume = app.buttons["book.continue"]
            XCTAssertTrue(resume.waitForExistence(timeout: 5))
            for _ in 0..<5 where !resume.isHittable { app.swipeUp() }
            resume.tap()
        }
    }

    @MainActor func testBackAndReopenPreservesBookChapterProgress() {
        verifyBackAndReopenPreservesProgress(legacy: false)
    }

    @MainActor func testBackAndReopenPreservesLegacyChapterProgress() {
        verifyBackAndReopenPreservesProgress(legacy: true)
    }

    @MainActor private func verifyBackAndReopenPreservesProgress(legacy: Bool) {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture"]
        if legacy { app.launchArguments.append("--legacy-reader-fixture") }
        app.launch()
        let story = app.staticTexts["Reading vocabulary story"].firstMatch
        XCTAssertTrue(story.waitForExistence(timeout: 10)); openReader(app)
        // A normalized slider drag is approximate and can land either side of ten seconds.
        // Use the exact transport action so this test measures persistence, not drag precision.
        let forward = app.buttons["Forward 10 seconds"]
        XCTAssertTrue(forward.waitForExistence(timeout: 10))
        forward.tap()
        XCTAssertTrue(app.staticTexts["0:10"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(story.waitForExistence(timeout: 5)); openReader(app)
        XCTAssertTrue(app.staticTexts["0:10"].waitForExistence(timeout: 5), "Back must preserve the saved chapter position")
        app.buttons["reader.choose-chapter"].tap()
        let chapter: XCUIElement
        if legacy {
            chapter = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "reader.chapter.")).firstMatch
        } else {
            chapter = app.buttons["reader.chapter.one"]
        }
        XCTAssertTrue(chapter.waitForExistence(timeout: 10), "Chapter list must finish opening before selection")
        chapter.tap()
        XCTAssertTrue(app.staticTexts["0:00"].waitForExistence(timeout: 5), "Explicit selection still restarts the chapter")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(story.waitForExistence(timeout: 5)); openReader(app)
        XCTAssertTrue(app.staticTexts["0:00"].waitForExistence(timeout: 5))
    }

    @MainActor func testNaturalTransitionMarksPreviousChapterReadAndManualSelectionRestarts() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--chapter-end-fixture"]
        app.launch()
        let story = app.staticTexts["Reading vocabulary story"].firstMatch
        XCTAssertTrue(story.waitForExistence(timeout: 10)); openReader(app)
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 10))
        app.buttons["Play"].tap()
        let picker = app.buttons["reader.choose-chapter"]
        expectation(for: NSPredicate(format: "label == %@", "Chapter two"), evaluatedWith: picker)
        waitForExpectations(timeout: 10)
        app.buttons["Pause"].tap()
        picker.tap()
        app.buttons["reader.chapter.one"].tap()
        app.buttons["reader.actions"].tap()
        let read = app.buttons["reader.complete-chapter"]
        expectation(for: NSPredicate(format: "enabled == false"), evaluatedWith: read)
        waitForExpectations(timeout: 10)
        XCTAssertEqual(read.label, "Read")
        app.textViews["reader.transcript"].coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.9)).tap()
        XCTAssertTrue(app.staticTexts["0:00"].exists, "Manual chapter choice restarts at zero")
        app.navigationBars.buttons.firstMatch.tap()
        let badge = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "library.vocabulary.")).firstMatch
        expectation(for: NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "New", "2"), evaluatedWith: badge)
        waitForExpectations(timeout: 10)
        openReader(app)
        picker.tap()
        app.buttons["reader.chapter.two"].tap()
        app.buttons["reader.actions"].tap()
        XCTAssertTrue(app.buttons["reader.complete-chapter"].isEnabled, "Manual selection must not complete the previous chapter")
    }

    @MainActor func testReselectingCurrentChapterScrollsToBeginning() throws {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--paused-scroll-fixture"]
        app.launch()
        let story = app.staticTexts["Reading vocabulary story"].firstMatch
        XCTAssertTrue(story.waitForExistence(timeout: 10)); openReader(app)
        let text = app.textViews["reader.transcript"]
        XCTAssertTrue(text.waitForExistence(timeout: 10))
        text.swipeLeft()
        XCTAssertTrue(app.buttons["Follow audio"].exists)
        app.buttons["reader.choose-chapter"].tap()
        app.buttons["reader.chapter.one"].tap()
        let number = app.staticTexts["reader.page-number"]
        XCTAssertTrue(number.waitForExistence(timeout: 10))
        XCTAssertTrue(number.label.hasPrefix("1 /"))
    }

    @MainActor func testManualSwipeWhilePausedWithNewWordHighlighting() throws {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--paused-scroll-fixture"]
        app.launch()
        let story = app.staticTexts["Reading vocabulary story"].firstMatch
        XCTAssertTrue(story.waitForExistence(timeout: 10)); openReader(app)
        let text = app.textViews["reader.transcript"]
        XCTAssertTrue(text.waitForExistence(timeout: 10))
        // The reader opens paused. Starting this 20-second fixture here makes
        // XCTest wait through continuous cue changes and enter the next chapter.
        XCTAssertTrue(app.buttons["Play"].exists)
        func offset() throws -> Int {
            let value = app.staticTexts["reader.page-number"].label
            return try XCTUnwrap(Int(value.components(separatedBy: " / ")[0]))
        }
        let initial = try offset()
        XCTAssertLessThanOrEqual(text.frame.width, app.frame.width + 1,
                                 "A book page must wrap within the screen width")
        text.swipeLeft()
        let first = try offset()
        XCTAssertEqual(text.frame.minX, 0, accuracy: 1, "The settled page must align with the viewport")
        XCTAssertEqual(first, initial + 1, "A horizontal swipe must advance one whole page")
        XCTAssertTrue(app.buttons["Follow audio"].exists)
        app.buttons["Next page"].tap()
        let second = try offset()
        XCTAssertEqual(second, first + 1)
        app.readerOption("reader.new-words").tap()
        XCTAssertEqual(try offset(), second)
        app.readerOption("reader.new-words").tap()
        XCTAssertEqual(try offset(), second, "Refreshing paint while paused must preserve the page")
        app.buttons["Previous page"].tap()
        XCTAssertEqual(try offset(), second - 1)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.lifetime = .keepAlways
        add(screenshot)
        app.buttons["Follow audio"].tap()
        XCTAssertEqual(try offset(), initial, "Follow audio must return to the current cue's page")
        XCTAssertTrue(app.buttons["Play"].exists, "Manual scrolling must leave playback paused")
    }

    @MainActor func testChapterListScrollsWhilePlaybackKeepsUpdating() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--chapter-scroll-fixture"]
        app.launch()
        let story = app.staticTexts["Reading vocabulary story"].firstMatch
        XCTAssertTrue(story.waitForExistence(timeout: 10)); openReader(app)
        let play = app.buttons["Play"]
        XCTAssertTrue(play.waitForExistence(timeout: 10)); play.tap()
        app.buttons["reader.choose-chapter"].tap()
        let list = app.collectionViews["reader.chapters-list"]
        XCTAssertTrue(list.waitForExistence(timeout: 5))
        let last = app.buttons["reader.chapter.chapter-100"]
        for _ in 0..<20 {
            if last.exists && last.isHittable { break }
            list.swipeUp()
        }
        XCTAssertTrue(last.isHittable, "Playback ticks must not reset chapter list scrolling")
        last.tap()
        let picker = app.buttons["reader.choose-chapter"]
        XCTAssertTrue(picker.waitForExistence(timeout: 5))
        XCTAssertEqual(picker.label, "Chapter 100")
    }

    @MainActor func testChapterConfirmationAndWholeBookCompletionUpdateCounts() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture"]
        app.launch()
        let story = app.staticTexts["Reading vocabulary story"].firstMatch
        XCTAssertTrue(story.waitForExistence(timeout: 10))
        let badge = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "library.vocabulary.")).firstMatch
        let initialCount = NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "New", "4")
        expectation(for: initialCount, evaluatedWith: badge)
        waitForExpectations(timeout: 10)
        openReader(app)
        app.buttons["reader.actions"].tap()
        let chapter = app.buttons["reader.complete-chapter"]
        XCTAssertTrue(chapter.waitForExistence(timeout: 10))
        chapter.tap()
        XCTAssertTrue(app.alerts["Mark chapter read?"].waitForExistence(timeout: 5))
        app.alerts.buttons["Cancel"].tap()
        app.navigationBars.buttons.firstMatch.tap()
        expectation(for: initialCount, evaluatedWith: badge)
        waitForExpectations(timeout: 10)
        openReader(app)
        app.buttons["reader.actions"].tap()
        XCTAssertTrue(chapter.isEnabled)
        chapter.tap()
        app.alerts.buttons["reader.confirm-completion"].firstMatch.tap()
        app.buttons["reader.actions"].tap()
        XCTAssertFalse(chapter.isEnabled)
        app.textViews["reader.transcript"].coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.9)).tap()
        app.navigationBars.buttons.firstMatch.tap()
        let twoNew = NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "New", "2")
        expectation(for: twoNew, evaluatedWith: badge)
        waitForExpectations(timeout: 10)
        openReader(app)
        app.buttons["reader.actions"].tap()
        app.buttons["reader.complete-book"].tap()
        XCTAssertTrue(app.alerts["Mark whole book read?"].waitForExistence(timeout: 5))
        app.alerts.buttons["reader.confirm-completion"].firstMatch.tap()
        app.buttons["reader.actions"].tap()
        XCTAssertFalse(app.buttons["reader.complete-book"].isEnabled)
        app.textViews["reader.transcript"].coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.9)).tap()
        let toggle = app.readerOption("reader.new-words")
        XCTAssertTrue(toggle.exists)
        toggle.tap()
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(story.waitForExistence(timeout: 5))
        // The featured card disappears on completion; query the remaining row
        // by its spoken count instead of retaining the removed card's element.
        let completedCount = NSPredicate(format: "label CONTAINS %@ AND NOT label CONTAINS %@", "Unique word forms: 4", "New")
        XCTAssertTrue(app.descendants(matching: .any).matching(completedCount).firstMatch.waitForExistence(timeout: 10))
    }
}
