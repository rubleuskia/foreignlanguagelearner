import XCTest

final class CloudSettingsFlowTests: XCTestCase {
    @MainActor func testSettingsOfferTheAccountAndNoServiceChoice() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        XCTAssertTrue(app.buttons["library.settings"].waitForExistence(timeout: 10))
        app.buttons["library.settings"].tap()
        // A fresh launch is the guest; both sign-ins are offered.
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["account.google"].exists)
        XCTAssertTrue(app.buttons["account.apple"].firstMatch.exists)
        // There is no translation service choice: requests go through the signed-in account.
        let description = app.staticTexts["settings.provider-description"]
        for _ in 0..<4 where !description.exists { app.swipeUp() }
        XCTAssertTrue(description.waitForExistence(timeout: 5))
        XCTAssertTrue(description.label.contains("Sign in at the top of Settings"))
        XCTAssertFalse(app.buttons["settings.provider-mode"].exists)
        // The app holds no OpenAI key, model or prompt settings.
        for _ in 0..<4 { app.swipeUp() }
        XCTAssertFalse(app.secureTextFields["OpenAI API key"].exists)
        XCTAssertFalse(app.buttons["settings.reasoning-effort"].exists)
    }
}
