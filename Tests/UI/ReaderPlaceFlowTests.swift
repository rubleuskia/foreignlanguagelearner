import XCTest

/// Where the reader opens, and when it offers to return to the audio.
final class ReaderPlaceFlowTests: XCTestCase {
    private let largest = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]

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
