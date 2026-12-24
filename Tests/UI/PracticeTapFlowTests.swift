import XCTest

/// Fast fingers: the taps of one series are sent by the system at a finger's pace, not one by one after each animation.
final class PracticeTapFlowTests: XCTestCase {
    private let tenPhrases = ["--multilingual-fixture", "-source-language.active.v1", "en"]

    /// Shows the answer of the round's first card.
    @MainActor private func openFirstAnswer(_ arguments: [String]) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"] + arguments
        app.launch()
        app.buttons["Dictionary"].tap()
        app.startRound()
        for _ in 0..<10 where app.buttons["learn.preview-learn"].exists { app.buttons["learn.preview-learn"].tap() }
        XCTAssertTrue(app.buttons["learn.check"].waitForExistence(timeout: 5))
        app.buttons["learn.check"].tap()
        XCTAssertTrue(app.buttons["learn.right"].waitForExistence(timeout: 5))
        return app
    }

    /// R3-PAR-01: a double tap on a new phrase used to answer the next one too, which nobody had seen.
    @MainActor func testDoubleTapOnANewPhraseAnswersOnlyThatPhrase() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"] + tenPhrases
        app.launch()
        app.buttons["Dictionary"].tap()
        app.startRound()
        let progress = app.staticTexts["learn.preview-progress"]
        XCTAssertEqual(progress.label, "new 1 of 10")
        for (identifier, next) in [("learn.preview-known", "new 2 of 10"), ("learn.preview-learn", "new 3 of 10")] {
            app.buttons[identifier].tap(withNumberOfTaps: 5, numberOfTouches: 1)
            // Long enough for a second answer to be saved and drawn.
            XCTAssertFalse(progress.wait(for: \.label, toNotEqual: next, timeout: 1.5), "\(identifier): \(progress.label)")
        }
        app.buttons["learn.preview-learn"].tap()
        XCTAssertTrue(progress.wait(for: \.label, toEqual: "new 4 of 10", timeout: 3), "A single tap still answers")
    }

    /// R2-IOS2-05: the second tap of a double tap used to land on "Undo", which appeared in the same place.
    @MainActor func testDoubleTapOnRightKeepsTheAnswer() {
        let app = openFirstAnswer(tenPhrases)
        let progress = app.descendants(matching: .any)["learn.completed"].firstMatch
        let place = app.buttons["learn.right"].frame
        app.buttons["learn.right"].coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.95)).doubleTap()
        let undo = app.buttons["learn.undo"]
        // Asked at once: the offer lasts three seconds.
        XCTAssertTrue(undo.exists)
        XCTAssertFalse(undo.frame.intersects(place), "A slower second tap at the same place finds Undo: \(undo.frame), \(place)")
        XCTAssertTrue(app.buttons["learn.check"].exists, "The next card is a question")
        XCTAssertTrue(progress.label.hasPrefix("1 of"), progress.label)
    }

    /// R3-AND2-01: "Check" gives way to the answers; the second tap of a double tap must not choose one unseen.
    @MainActor func testDoubleTapOnCheckOnlyShowsTheAnswer() {
        continueAfterFailure = false
        for side in [0.15, 0.85] {
            let app = XCUIApplication()
            app.launchArguments = ["--uitesting", "--learning-ux-fixture"] + tenPhrases
            app.launch()
            app.buttons["Dictionary"].tap()
            app.startRound()
            let progress = app.staticTexts["learn.preview-progress"]
            for _ in 0..<10 where progress.exists { app.buttons["learn.preview-learn"].tap() }
            let check = app.buttons["learn.check"]
            XCTAssertTrue(check.waitForExistence(timeout: 5))
            check.coordinate(withNormalizedOffset: CGVector(dx: side, dy: 0.5)).doubleTap()
            XCTAssertTrue(app.buttons["learn.right"].waitForExistence(timeout: 3))
            XCTAssertFalse(app.buttons["learn.undo"].waitForExistence(timeout: 1), "Nothing is answered yet")
            XCTAssertTrue(app.buttons["learn.right"].exists)
        }
    }

    /// The last answer of a round is replaced by "Done": the same double tap must not close the results unseen.
    @MainActor func testDoubleTapOnTheLastAnswerLeavesTheResultsOpen() {
        let app = openFirstAnswer([])
        app.buttons["learn.right"].doubleTap()
        XCTAssertTrue(app.staticTexts["Round complete"].waitForExistence(timeout: 3), "The answer stays and the results are shown")
    }

    /// R2-IOS2-04: a fast series of taps on "Right" is one answer. XCUITest sends the taps closer together than a person
    /// does; the pace at which the next card used to be revealed and answered is covered by `LearningCardInputTests`.
    @MainActor func testFastTapsOnRightAnswerOneCard() {
        let app = openFirstAnswer(tenPhrases)
        let progress = app.descendants(matching: .any)["learn.completed"].firstMatch
        XCTAssertTrue(progress.label.hasPrefix("0 of"), progress.label)
        let place = app.buttons["learn.right"].frame
        app.buttons["learn.right"].tap(withNumberOfTaps: 3, numberOfTouches: 1)
        XCTAssertTrue(app.buttons["learn.check"].waitForExistence(timeout: 3), "The next card is still a question")
        XCTAssertTrue(progress.label.hasPrefix("1 of"), progress.label)
        app.buttons["learn.check"].tap()
        XCTAssertTrue(app.buttons["learn.right"].waitForExistence(timeout: 3))
        XCTAssertEqual(app.buttons["learn.right"].frame.midY, place.midY, accuracy: 1, "Undo does not move the answers")
    }
}
