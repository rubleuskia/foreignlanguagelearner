import XCTest
@testable import ForeignLanguageLearner

/// R2-IOS2-04 and R2-IOS2-05 at the pace of real fingers: the taps of a double or triple tap come down 0.1–0.35 s apart,
/// and a swiped card takes 0.24 s to leave.
@MainActor final class LearningCardInputTests: XCTestCase {
    private let card = UUID()

    /// One tap: the finger comes down, then the control acts.
    private func tap(_ input: LearningCardInput, at time: TimeInterval) -> Bool {
        input.touchBegan(at: time)
        return input.acceptsAction()
    }

    func testAnswerOfALeavingCardIsFinal() {
        let input = LearningCardInput()
        input.touchBegan(at: 10)
        XCTAssertTrue(input.beginDeparture(presentationID: card, right: true))
        XCTAssertFalse(tap(input, at: 10.6), "A tap on Wrong while the card flies away")
        XCTAssertFalse(input.beginDeparture(presentationID: card, right: false), "A second swipe")
        XCTAssertEqual(input.finishDeparture(at: 10.74), .init(presentationID: card, right: true))
        XCTAssertNil(input.finishDeparture(at: 10.75), "The answer is handed over once")
    }

    /// The main thread was busy: the tap made during the flight is delivered after the next card is in place.
    func testATapMadeDuringTheFlightDoesNotReachTheNextCard() {
        let input = LearningCardInput()
        input.touchBegan(at: 10)
        XCTAssertTrue(input.beginDeparture(presentationID: card, right: true))
        _ = input.finishDeparture(at: 10.9)
        XCTAssertFalse(tap(input, at: 10.6))
        XCTAssertTrue(tap(input, at: 11.1))
    }

    func testATapRightAfterTheCardLeftCounts() {
        let input = LearningCardInput()
        input.touchBegan(at: 10)
        XCTAssertTrue(input.beginDeparture(presentationID: card, right: false))
        _ = input.finishDeparture(at: 10.5)
        XCTAssertTrue(tap(input, at: 10.55), "The next card is in place, and this is the first tap on it")
    }

    func testAFastSeriesOfTapsActsOnce() {
        let input = LearningCardInput()
        let accepted = [10, 10.15, 10.35, 10.7, 11.05].filter { tap(input, at: $0) }
        XCTAssertEqual(accepted, [10], "Every tap prolongs the series")
        XCTAssertTrue(tap(input, at: 11.5), "A tap after a pause is a new action")
    }

    func testASwipeOnAJustRevealedCardDoesNotAnswerIt() {
        let input = LearningCardInput()
        XCTAssertTrue(tap(input, at: 10), "Check")
        input.touchBegan(at: 10.2)
        XCTAssertFalse(input.beginDeparture(presentationID: card, right: true))
        input.touchBegan(at: 10.8)
        XCTAssertTrue(input.beginDeparture(presentationID: card, right: true))
    }

    /// VoiceOver and Switch Control press controls without touches.
    func testActivationsWithoutATouchAlwaysCount() {
        let input = LearningCardInput()
        input.screenDidChange(at: 10)
        XCTAssertTrue(input.acceptsAction())
        XCTAssertTrue(input.acceptsAction())
    }
}
