import XCTest

/// R4-IOS2-03: on a phone on its side the actions under the card lay over the phrase itself, and a new phrase could be
/// answered unseen. There they stand beside the card.
final class LandscapePracticeFlowTests: XCTestCase {
    override func tearDown() async throws { await MainActor.run { XCUIDevice.shared.orientation = .portrait } }

    @MainActor private func startRound(_ arguments: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"] + arguments
        app.launch()
        app.selectTab("Dictionary")
        app.startRound()
        XCUIDevice.shared.orientation = .landscapeLeft
        let window = app.windows.firstMatch
        let turned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in window.frame.width > window.frame.height }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [turned], timeout: 5), .completed)
        return app
    }

    @MainActor private func expectSeen(_ phrase: String, beside actions: [String], in app: XCUIApplication,
                                       file: StaticString = #filePath, line: UInt = #line) {
        let text = app.descendants(matching: .any)[phrase].firstMatch
        XCTAssertTrue(text.waitForExistence(timeout: 5), file: file, line: line)
        text.waitUntilStill()
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "Practice in landscape, \(actions[0])"; shot.lifetime = .keepAlways
        add(shot)
        let screen = app.windows.firstMatch.frame
        XCTAssertTrue(screen.contains(text.frame), "\(phrase) \(text.frame) of \(screen)", file: file, line: line)
        for action in actions {
            let button = app.buttons[action]
            XCTAssertTrue(button.isHittable, action, file: file, line: line)
            XCTAssertLessThanOrEqual(text.frame.maxX, button.frame.minX, "\(action) \(button.frame) covers \(text.frame)", file: file, line: line)
        }
    }

    @MainActor func testThePhraseIsSeenBesideItsActions() {
        let app = startRound()
        expectSeen("learn.original", beside: ["learn.preview-known", "learn.preview-learn"], in: app)
        app.buttons["learn.preview-learn"].tap()
        expectSeen("learn.translation", beside: ["learn.check"], in: app)
        app.buttons["learn.check"].tap()
        expectSeen("learn.original", beside: ["learn.wrong", "learn.right"], in: app)
    }

    /// At the largest text "Check" alone covered the phrase. The card keeps the whole width there and holds its actions.
    @MainActor func testActionsAreAPartOfTheCardAtTheLargestTextSize() {
        let app = startRound(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        let scrollTo = { (button: XCUIElement) in
            for _ in 0..<8 where !(button.exists && button.isHittable) { app.scrollViews.firstMatch.swipeUp(velocity: .slow) }
            button.waitUntilStill()
        }
        let shot = { (name: String) in
            let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            shot.name = name; shot.lifetime = .keepAlways
            self.add(shot)
        }
        let phrase = app.descendants(matching: .any)["learn.original"].firstMatch
        let translation = app.descendants(matching: .any)["learn.translation"].firstMatch
        XCTAssertTrue(phrase.waitForExistence(timeout: 5))
        shot("New phrase at the largest text")
        let learn = app.buttons["learn.preview-learn"]
        scrollTo(learn)
        shot("Actions of a new phrase at the largest text")
        learn.tap()
        let check = app.buttons["learn.check"]
        XCTAssertTrue(check.waitForExistence(timeout: 5))
        shot("Check at the largest text")
        XCTAssertLessThanOrEqual(translation.frame.maxY, check.frame.minY)
        scrollTo(check)
        check.tap()
        // The answer pushes them below the screen, where XCTest does not see them.
        XCTAssertTrue(check.waitForNonExistence(timeout: 5))
        shot("Answer at the largest text")
        let right = app.buttons["learn.right"]
        scrollTo(right)
        shot("Answers at the largest text")
        XCTAssertTrue(right.isHittable)
    }

    /// The offer to undo stands with the actions and leaves the next card whole.
    @MainActor func testUndoStaysOffTheNextCard() {
        let app = startRound(["--multilingual-fixture", "-source-language.active.v1", "en"])
        let check = app.buttons["learn.check"], learn = app.buttons["learn.preview-learn"]
        for _ in 0..<10 where !check.waitForExistence(timeout: 1) { learn.tap() }
        check.tap()
        app.buttons["learn.right"].tap()
        let undo = app.buttons["learn.undo"]
        XCTAssertTrue(undo.waitForExistence(timeout: 3))
        XCTAssertFalse(undo.frame.intersects(check.frame))
        XCTAssertLessThanOrEqual(app.descendants(matching: .any)["learn.translation"].firstMatch.frame.maxX, undo.frame.minX)
        undo.tap()
        XCTAssertTrue(undo.waitForNonExistence(timeout: 3))
    }
}
