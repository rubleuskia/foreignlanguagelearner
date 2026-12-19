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
        start.tap()
    }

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
