import XCTest

extension XCUIApplication {
    /// Opens the round sheet from the dictionary and starts a round with the default size.
    @MainActor func startRound(includeResting: Bool = false) {
        let repeatRow = buttons["dictionary.repeat"]
        XCTAssertTrue(repeatRow.waitForExistence(timeout: 5))
        repeatRow.tap()
        let start = buttons["learn.start"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        if includeResting {
            switches["learn.ignore-cooldown"].coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        }
        if !start.isHittable { swipeUp() }
        start.waitUntilStill()
        start.tap()
        waitForSettledCard()
    }

    /// The round slides up over the dictionary; a tap on a button that is still moving is lost.
    @MainActor private func waitForSettledCard() {
        let action = buttons.matching(NSPredicate(format: "identifier IN {'learn.preview-learn', 'learn.check'}")).firstMatch
        XCTAssertTrue(action.waitForExistence(timeout: 5))
        var previous = CGRect.null
        let settled = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            let frame = action.frame
            defer { previous = frame }
            return frame == previous
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [settled], timeout: 10), .completed, "The round's first card stops moving")
    }

    /// Answers "Right" to the only card of a round. A tap on a card still arriving is lost, and one right after "Check" is taken
    /// by the app for the second tap of a double tap.
    @MainActor func answerTheOnlyCard() {
        XCTAssertTrue(buttons["learn.check"].waitForExistence(timeout: 5))
        waitForSettledCard()
        buttons["learn.check"].tap()
        let right = buttons["learn.right"]
        XCTAssertTrue(right.waitForExistence(timeout: 5))
        right.waitUntilStill()
        right.tap()
    }

    /// The app drops a touch that comes down less than 0.4 s after the one before (`LearningCardInput.seriesInterval`): a person
    /// has not seen the card yet. XCTest sends two gestures in a row 0.37–0.43 s apart, so the second one needs a pause.
    @MainActor func pauseBetweenTouches() { RunLoop.current.run(until: Date().addingTimeInterval(0.5)) }

    /// Preview actions that live in the "•••" menu of a new phrase.
    @MainActor func previewMenuAction(_ identifier: String) {
        let more = buttons["learn.preview-more"]
        XCTAssertTrue(more.waitForExistence(timeout: 5))
        more.tap()
        let action = buttons[identifier]
        XCTAssertTrue(action.waitForExistence(timeout: 5))
        action.tap()
    }

    /// The selected dictionary filter segment: 0 all, 1 learning, 2 ready, 3 learnt.
    @MainActor func dictionaryFilter(_ index: Int) {
        segmentedControls["dictionary.filter"].buttons.element(boundBy: index).tap()
    }
}

extension XCUIElement {
    /// Whether the property takes another value within the timeout.
    @MainActor
    func wait<Value: Equatable>(for keyPath: KeyPath<XCUIElement, Value>, toNotEqual value: Value, timeout: TimeInterval) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            if self[keyPath: keyPath] != value { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        } while Date() < deadline
        return false
    }

    /// Waits until the element stops moving. XCTest does not always wait for a SwiftUI layout animation, and a tap aimed at a
    /// moving button lands where the button was.
    @MainActor
    func waitUntilStill(timeout: TimeInterval = 5) {
        let deadline = Date().addingTimeInterval(timeout)
        var last = frame
        while Date() < deadline {
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
            let current = frame
            if current == last { return }
            last = current
        }
        XCTFail("\(self) is still moving after \(timeout) s")
    }
}
