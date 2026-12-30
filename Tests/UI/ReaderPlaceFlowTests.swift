import XCTest

/// Where the reader opens, and when it offers to return to the audio.
final class ReaderPlaceFlowTests: XCTestCase {
    private let largest = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]

    override func tearDown() async throws { await MainActor.run { XCUIDevice.shared.orientation = .portrait } }

    @MainActor private func launch(_ arguments: [String], vertical: Bool = false) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        // The argument domain wins over the saved layout, so a test never inherits or leaves one.
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture",
                               "-reader.text-layout", vertical ? "vertical" : "pages"] + arguments
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        XCTAssertTrue(app.textViews["reader.transcript"].firstMatch.waitForExistence(timeout: 10))
        return app
    }

    @MainActor private func leaveAndReopen(_ app: XCUIApplication) {
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        XCTAssertTrue(app.textViews["reader.transcript"].firstMatch.waitForExistence(timeout: 10))
    }

    @MainActor private func expectPage(_ page: Int, in app: XCUIApplication, _ reason: String,
                                       file: StaticString = #filePath, line: UInt = #line) {
        let number = app.staticTexts["reader.page-number"]
        XCTAssertTrue(number.waitForExistence(timeout: 10), file: file, line: line)
        let shown = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label BEGINSWITH %@", "\(page) /"), object: number)
        XCTAssertEqual(XCTWaiter.wait(for: [shown], timeout: 5), .completed, "\(reason): \(number.label)", file: file, line: line)
    }

    /// R2-IOS2-01: a chapter chosen in the list starts at its first page, also the next time the book opens.
    @MainActor func testChosenChapterReopensAtItsBeginning() {
        // The narrator is silent at 0:00, as in Mały Książę: no phrase is active to pull the text to page 1.
        let app = launch(["--cue-gaps-fixture"])
        app.buttons["Next page"].tap()
        app.buttons["Next page"].tap()
        expectPage(3, in: app, "Turned by hand")
        app.buttons["reader.choose-chapter"].tap()
        app.buttons["reader.chapter.one"].tap()
        expectPage(1, in: app, "The chosen chapter starts at its beginning")
        leaveAndReopen(app)
        expectPage(1, in: app, "The page left before the choice does not come back")
        XCTAssertFalse(app.buttons["Follow audio"].exists)
    }

    /// The same with another chapter that has a page of its own from an earlier visit.
    @MainActor func testChapterVisitedEarlierRestartsWhenChosenAgain() {
        let app = launch(["--chapter-scroll-fixture", "--cue-gaps-fixture"])
        app.buttons["Next page"].tap()
        app.buttons["Next page"].tap()
        for chapter in ["chapter-2", "chapter-1"] {
            app.buttons["reader.choose-chapter"].tap()
            app.buttons["reader.chapter.\(chapter)"].tap()
            expectPage(1, in: app, chapter)
        }
        leaveAndReopen(app)
        expectPage(1, in: app, "Chapter 1 was chosen again after page 3")
    }

    /// The number of the page request that translated the first sentence on the screen.
    @MainActor private func expectRequest(_ number: Int, in app: XCUIApplication, _ reason: String,
                                          file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(app.activityIndicators["Translating page…"].waitForNonExistence(timeout: 10), file: file, line: line)
        app.textViews["reader.transcript"].firstMatch.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 36, dy: 37)).tap()
        let sentence = app.buttons["reader.selection.sentence"]
        XCTAssertTrue(sentence.waitForExistence(timeout: 5), file: file, line: line)
        sentence.tap()
        let translation = app.staticTexts["preview.translation"]
        XCTAssertTrue(translation.waitForExistence(timeout: 5), file: file, line: line)
        XCTAssertEqual(translation.label, "Запрос \(number)", reason, file: file, line: line)
        app.buttons["Close"].tap()
        app.buttons["reader.selection.close"].tap()
    }

    /// The text of the chapter left goes back to its audio for a moment nobody sees; that page must not be paid for.
    @MainActor func testAnotherChapterPaysOnlyForThePageItOpensAt() {
        let app = launch(["--chapter-texts-fixture", "--auto-translation-fixture"])
        app.buttons["Next page"].tap()
        app.buttons["Next page"].tap()
        expectPage(3, in: app, "Turned by hand, away from the audio at 0:00")
        app.readerOption("reader.parallel-text.tap").tap()
        expectRequest(1, in: app, "Page 3")
        app.buttons["reader.choose-chapter"].tap()
        app.buttons["reader.chapter.two"].tap()
        expectPage(1, in: app, "The chosen chapter")
        expectRequest(2, in: app, "The first page of chapter one was not on the screen")
    }

    /// A phone on its side shows two columns and upright the translation under the sentence, whichever was chosen. The page the
    /// learner reads stays open, and its translation no longer lies over a sentence as long as the page.
    @MainActor func testTurningThePhoneChangesBetweenTwoColumnsAndTheTranslationBelow() {
        let app = launch(["--chapter-texts-fixture", "--long-sentences-fixture", "--auto-translation-fixture"])
        app.readerOption("reader.parallel-text.under").tap()
        app.buttons["Next page"].tap()
        expectPage(2, in: app, "Turned by hand")
        let window = app.windows.firstMatch
        for (turn, drawn, other) in [(UIDeviceOrientation.landscapeLeft, "columns", "under"), (.portrait, "under", "columns")] {
            XCUIDevice.shared.orientation = turn
            let turned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
                (window.frame.width > window.frame.height) == turn.isLandscape }, object: nil)
            XCTAssertEqual(XCTWaiter.wait(for: [turned], timeout: 5), .completed)
            expectPage(2, in: app, "The place is kept")
            RunLoop.current.run(until: Date().addingTimeInterval(1))
            capture(app, "Parallel text, \(drawn)")
            let row = app.readerOption("reader.parallel-text.\(drawn)")
            XCTAssertTrue(row.isSelected, "\(drawn) is checked")
            XCTAssertFalse(app.openReaderOption("reader.parallel-text.\(other)").isEnabled)
            capture(app, "Menu, \(drawn)")
            row.tap()
        }
    }

    /// Translations are seen at once; "Audio first" hides the ones the narrator has not reached, on the page that is open.
    @MainActor func testAudioFirstActsOnTheOpenPage() {
        let app = launch(["--chapter-texts-fixture", "--auto-translation-fixture"])
        app.readerOption("reader.parallel-text.under").tap()
        // The narrator is at the start; a page ahead of him has nothing to show with "Audio first".
        app.buttons["Next page"].tap()
        app.buttons["Next page"].tap()
        app.buttons["Next page"].tap()
        let text = app.textViews["reader.transcript"].firstMatch
        /// The page once two pictures in a row are the same: the menu has gone and the layout is done.
        func settled() -> Data {
            var last = text.screenshot().pngRepresentation
            for _ in 0..<10 {
                RunLoop.current.run(until: Date().addingTimeInterval(0.5))
                let next = text.screenshot().pngRepresentation
                if next == last { break }
                last = next
            }
            return last
        }
        let shown = settled()
        capture(app, "Audio first off, the default")
        app.readerOption("reader.parallel-text.audio-first").tap()
        let hidden = settled()
        capture(app, "Audio first on")
        XCTAssertNotEqual(hidden, shown, "The translations ahead of the audio are hidden at once")
        app.readerOption("reader.parallel-text.audio-first").tap()
        XCTAssertEqual(settled(), shown, "Switched off again, it shows them again")
    }

    /// The same when the audio is moved: the text goes to the new place, not first to the one the audio leaves.
    @MainActor func testMovingTheAudioPaysOnlyForThePageItReaches() {
        let app = launch(["--chapter-texts-fixture", "--auto-translation-fixture"])
        app.buttons["Next page"].tap()
        expectPage(2, in: app, "Turned by hand, away from the audio at 0:00")
        app.readerOption("reader.parallel-text.tap").tap()
        expectRequest(1, in: app, "Page 2")
        app.buttons["Forward 10 seconds"].tap()
        XCTAssertTrue(app.staticTexts["0:10"].waitForExistence(timeout: 5))
        // How much text a page holds depends on the phone, so the page of 0:10 has no fixed number.
        let page = app.staticTexts["reader.page-number"]
        let moved = XCTNSPredicateExpectation(predicate: NSPredicate(format: "NOT label BEGINSWITH '1 /' AND NOT label BEGINSWITH '2 /'"), object: page)
        XCTAssertEqual(XCTWaiter.wait(for: [moved], timeout: 5), .completed, page.label)
        expectRequest(2, in: app, "Page 1, which the audio left, was not on the screen")
    }

    /// IOS2-01: scrolling text reopens at the place the person left, not at the audio.
    @MainActor func testVerticalTextReopensWhereItWasLeft() {
        let app = launch([], vertical: true)
        let text = app.textViews["reader.transcript"].firstMatch
        app.buttons["Forward 10 seconds"].tap()
        XCTAssertTrue(app.staticTexts["0:10"].waitForExistence(timeout: 5))
        text.swipeUp()
        text.swipeUp()
        let follow = app.buttons["Follow audio"]
        XCTAssertTrue(follow.waitForExistence(timeout: 3))
        leaveAndReopen(app)
        XCTAssertTrue(follow.waitForExistence(timeout: 3), "The text was left away from the audio, so it does not follow")
        follow.tap()
        XCTAssertTrue(follow.waitForNonExistence(timeout: 3))
        leaveAndReopen(app)
        XCTAssertFalse(follow.waitForExistence(timeout: 2), "Following again forgets the place left before")
    }

    /// R2-IOS2-02: between phrases the audio still has a page, so the offer neither disappears nor flickers.
    @MainActor func testFollowAudioKnowsTheAudioPageBetweenPhrases() {
        let app = launch(["--cue-gaps-fixture"])
        let follow = app.buttons["Follow audio"]
        XCTAssertFalse(follow.exists, "0:00, before the first phrase, is page 1")
        app.buttons["Next page"].tap()
        XCTAssertTrue(follow.waitForExistence(timeout: 3), "Away from the audio at 0:00")
        app.buttons["Previous page"].tap()
        XCTAssertTrue(follow.waitForNonExistence(timeout: 3), "Page 1 is where the audio starts")
        // 0:10 is a pause after the fifth phrase.
        app.buttons["Forward 10 seconds"].tap()
        XCTAssertTrue(app.staticTexts["0:10"].waitForExistence(timeout: 5))
        let number = app.staticTexts["reader.page-number"]
        let moved = XCTNSPredicateExpectation(predicate: NSPredicate(format: "NOT label BEGINSWITH '1 /'"), object: number)
        XCTAssertEqual(XCTWaiter.wait(for: [moved], timeout: 5), .completed, "The text follows the audio into the pause")
        let audioPage = number.label
        app.buttons["Previous page"].tap()
        XCTAssertTrue(follow.waitForExistence(timeout: 3))
        leaveAndReopen(app)
        XCTAssertTrue(follow.waitForExistence(timeout: 3), "Offered on reopening while the audio stands in a pause")
        follow.tap()
        let returned = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", audioPage), object: number)
        XCTAssertEqual(XCTWaiter.wait(for: [returned], timeout: 5), .completed, "Follow audio turns to the phrase just spoken")
        XCTAssertTrue(follow.waitForNonExistence(timeout: 3))
    }

    /// R2-IOS2-02: the selection dock lies over the offer, so VoiceOver must not find the offer under it.
    @MainActor func testFollowAudioIsNotOfferedUnderTheSelectionDock() {
        let app = launch([])
        let follow = app.buttons["Follow audio"], close = app.buttons["reader.selection.close"]
        app.buttons["Next page"].tap()
        XCTAssertTrue(follow.waitForExistence(timeout: 3))
        app.textViews["reader.transcript"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.1)).tap()
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        XCTAssertTrue(follow.waitForNonExistence(timeout: 3))
        close.tap()
        XCTAssertTrue(follow.waitForExistence(timeout: 3), "Back with the player")
    }

    /// R3-IOS2-03: scrolling text offers the way back only when the phrase of the audio is not on the screen, as book pages do.
    @MainActor func testVerticalTextDoesNotOfferToFollowAudioThatIsOnTheScreen() {
        let app = launch(["--cue-gaps-fixture"], vertical: true)
        let text = app.textViews["reader.transcript"].firstMatch
        let follow = app.buttons["Follow audio"], close = app.buttons["reader.selection.close"]
        // At 0:00 the narrator has not started; the first phrase, the place of the audio, is at the top.
        text.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.1)).tap()
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        close.tap()
        XCTAssertTrue(close.waitForNonExistence(timeout: 3))
        XCTAssertFalse(follow.waitForExistence(timeout: 1.5), "The selection is gone and the text has not moved")
        text.swipeUp()
        text.swipeUp()
        XCTAssertTrue(follow.waitForExistence(timeout: 3), "The phrase of the audio is above the screen")
        text.swipeDown()
        text.swipeDown()
        text.swipeDown()
        XCTAssertTrue(follow.waitForNonExistence(timeout: 3), "It is on the screen again")
    }

    /// The narrator goes on and the text stands still: the offer appears when his phrase leaves the screen.
    @MainActor func testVerticalTextOffersToFollowAudioThatWentOnWithoutIt() {
        let app = launch([], vertical: true)
        let follow = app.buttons["Follow audio"], text = app.textViews["reader.transcript"].firstMatch
        app.buttons["Play"].tap()
        // A short drag stops following and leaves the phrase of the audio on the screen.
        text.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6))
            .press(forDuration: 0.05, thenDragTo: text.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)))
        XCTAssertTrue(follow.waitForExistence(timeout: 15))
    }

    /// R3-IOS2-04: the actions kept their height in a dock no taller than the player, so their rows lay on one another.
    @MainActor func testSelectionDockIsWholeAtTheLargestTextSize() {
        for vertical in [false, true] {
            let app = launch(largest + ["--test-russian-ui", "--reset-interface-language"], vertical: vertical)
            app.textViews["reader.transcript"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.1)).tap()
            expectWholeDock(in: app)
            app.terminate()
        }
    }

    /// On a phone on its side the player at that size left no room for a page (the book stayed a spinner), and the dock
    /// covered nearly all of the text.
    @MainActor func testSelectionDockLeavesTheTextOnTheScreenInLandscapeAtTheLargestTextSize() {
        for vertical in [true, false] {
            let app = launch(largest + ["--test-russian-ui", "--reset-interface-language"], vertical: vertical)
            XCUIDevice.shared.orientation = .landscapeLeft
            let window = app.windows.firstMatch
            let turned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in window.frame.width > window.frame.height }, object: nil)
            XCTAssertEqual(XCTWaiter.wait(for: [turned], timeout: 5), .completed)
            let text = app.textViews["reader.transcript"].firstMatch
            let shown = text.waitForExistence(timeout: 5)
            capture(app, "Largest text in landscape")
            XCTAssertTrue(shown, "The player leaves room for the text, vertical: \(vertical)")
            text.waitUntilStill()
            text.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 60, dy: 45)).tap()
            expectWholeDock(in: app)
            let room = app.descendants(matching: .any)["reader.selection.dock"].firstMatch.frame.minY - app.navigationBars.firstMatch.frame.maxY
            // A line of this text takes 84 pt with its spacing.
            XCTAssertGreaterThan(room, 100, "The selected line is whole, vertical: \(vertical)")
            XCUIDevice.shared.orientation = .portrait
            app.terminate()
        }
    }

    @MainActor private func expectWholeDock(in app: XCUIApplication) {
        let dock = app.descendants(matching: .any)["reader.selection.dock"].firstMatch
        XCTAssertTrue(dock.waitForExistence(timeout: 5))
        let actions = ["add", "explain", "listen", "ask", "copy"].map { app.buttons["reader.selection.\($0)"] }
        XCTAssertTrue(actions[2].waitForExistence(timeout: 5))
        dock.waitUntilStill()
        capture(app, "Selection dock")
        for (index, action) in actions.enumerated() {
            XCTAssertTrue(dock.frame.insetBy(dx: -1, dy: -1).contains(action.frame), "\(action.identifier) \(action.frame) leaves \(dock.frame)")
            for other in actions[(index + 1)...] {
                XCTAssertFalse(action.frame.insetBy(dx: 1, dy: 1).intersects(other.frame),
                               "\(action.identifier) \(action.frame), \(other.identifier) \(other.frame)")
            }
        }
        XCTAssertGreaterThan(dock.frame.minY, app.navigationBars.firstMatch.frame.maxY, "The dock leaves the text on the screen")
    }

    /// R3-IOS2-02: the caption of the dock is a sentence and a half in Polish; one line cut it off ("…uchwyt, ab…"). Where the
    /// device has no quick translation the caption is the note that says so, otherwise the hint about extending the selection.
    @MainActor func testPolishSelectionHintIsShownWhole() {
        let app = launch(["--test-russian-ui", "-interface.language.v1", "pl"])
        app.textViews["reader.transcript"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.1)).tap()
        let title = app.staticTexts["reader.selection.text"]
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        let note = app.staticTexts["reader.selection.no-translation"]
        let caption = note.waitForExistence(timeout: 3) ? note : app.staticTexts["Stuknij sąsiednie słowo lub przeciągnij uchwyt, aby rozszerzyć."]
        XCTAssertTrue(caption.waitForExistence(timeout: 5))
        capture(app, "Polish selection dock")
        // The caption is smaller than the headline above it, so only two of its lines are clearly taller.
        XCTAssertGreaterThan(caption.frame.height, title.frame.height * 1.3, "The caption takes two lines")
    }

    /// R3-IOS2-07: two columns need 600 pt, which a phone has only on its side.
    @MainActor func testTwoColumnsAreOfferedOnlyWhereTheyFit() {
        let app = launch(["--auto-translation-fixture"])
        _ = app.readerOption("reader.layout.pages")
        XCTAssertTrue(app.staticTexts["Text layout"].exists, "Each group of the menu has its name")
        XCTAssertTrue(app.staticTexts["Parallel text"].exists)
        capture(app, "Names of the groups")
        app.openReaderOption("reader.layout.pages").tap()
        let columns = app.readerOption("reader.parallel-text.columns")
        XCTAssertTrue(columns.exists)
        capture(app, "Two columns on a phone")
        XCTAssertFalse(columns.isEnabled, "402 pt is too narrow for two columns")
        XCTAssertTrue(app.openReaderOption("reader.parallel-text.under").isEnabled)
        app.openReaderOption("reader.parallel-text.under").tap()
        XCUIDevice.shared.orientation = .landscapeLeft
        let window = app.windows.firstMatch
        let turned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in window.frame.width > window.frame.height }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [turned], timeout: 5), .completed)
        let pages = app.readerOption("reader.layout.pages")
        XCTAssertTrue(pages.waitForExistence(timeout: 3))
        // The menu is taller than the screen now and builds its rows as they come into view.
        let row = pages.frame, origin = app.coordinate(withNormalizedOffset: .zero)
        let from = origin.withOffset(CGVector(dx: row.midX, dy: row.midY)), to = origin.withOffset(CGVector(dx: row.midX, dy: row.midY - 150))
        for _ in 0..<4 where !columns.exists { from.press(forDuration: 0.05, thenDragTo: to) }
        capture(app, "Two columns on a phone on its side")
        XCTAssertTrue(columns.isEnabled)
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// R2-IOS2-03: at the largest text size the offer has room of its own next to the page controls.
    @MainActor func testPageControlsStayUsableAtTheLargestTextSize() {
        let app = launch(largest)
        let next = app.buttons["Next page"], previous = app.buttons["Previous page"], follow = app.buttons["Follow audio"]
        next.tap()
        expectPage(2, in: app, "First turn")
        XCTAssertTrue(follow.waitForExistence(timeout: 3))
        XCTAssertFalse(follow.frame.intersects(next.frame), "\(follow.frame) covers \(next.frame)")
        XCTAssertFalse(follow.frame.intersects(previous.frame), "\(follow.frame) covers \(previous.frame)")
        next.tap()
        expectPage(3, in: app, "The second tap turns the page too")
        follow.tap()
        expectPage(1, in: app, "Follow audio")
    }

    /// R2-IOS2-07: "selected" belongs to the current chapter; a read chapter's checkmark must not claim it.
    @MainActor func testOnlyTheCurrentChapterIsSelected() {
        let app = launch(["--chapter-scroll-fixture"])
        app.buttons["reader.actions"].tap()
        app.buttons["reader.complete-chapter"].tap()
        app.alerts.buttons["reader.confirm-completion"].firstMatch.tap()
        app.buttons["reader.choose-chapter"].tap()
        app.buttons["reader.chapter.chapter-2"].tap()
        app.buttons["reader.choose-chapter"].tap()
        let read = app.buttons["reader.chapter.chapter-1"], current = app.buttons["reader.chapter.chapter-2"]
        XCTAssertTrue(read.waitForExistence(timeout: 5))
        XCTAssertTrue(read.label.contains("Read"), read.label)
        XCTAssertFalse(read.isSelected)
        XCTAssertTrue(current.isSelected)
    }
}
