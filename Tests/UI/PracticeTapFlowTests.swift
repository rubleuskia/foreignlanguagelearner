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
