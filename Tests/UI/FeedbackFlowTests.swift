import XCTest

final class FeedbackFlowTests: XCTestCase {
    @MainActor private func openFeedback(_ arguments: [String]) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"] + arguments
        app.launch()
        XCTAssertTrue(app.buttons["library.settings"].waitForExistence(timeout: 10))
        app.buttons["library.settings"].tap()
        let row = app.buttons["settings.feedback"]
        for _ in 0..<6 where !(row.exists && row.isHittable) { app.swipeUp() }
        row.tap()
        return app
    }

    @MainActor func testThirdMessageClosesTheFormAndTheAnswerIsShown() {
        let app = openFeedback(["--feedback-fixture"])
        let field = app.descendants(matching: .any)["feedback.text"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["feedback.answer"].exists)
        XCTAssertFalse(app.buttons["feedback.send"].isEnabled)
        field.tap()
        field.typeText("Third message")
        app.buttons["feedback.send"].tap()
        XCTAssertTrue(app.staticTexts["feedback.limit"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Third message"].exists)
        XCTAssertFalse(app.buttons["feedback.send"].exists)
    }

    @MainActor func testGuestIsAskedToSignIn() {
        let app = openFeedback([])
        XCTAssertTrue(app.staticTexts["feedback.sign-in"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["feedback.send"].exists)
    }
}
