import XCTest

final class CloudSettingsFlowTests: XCTestCase {
    @MainActor func testUnconfiguredBuildCannotPurchaseAndProviderModeIsExplicit() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        XCTAssertTrue(app.buttons["library.settings"].waitForExistence(timeout: 10))
        app.buttons["library.settings"].tap()
        // A fresh launch is the guest; Google sign-in is configured in project.yml.
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["account.google"].exists)
        // The subscription account section (Apple sign-in, purchases) is not shown in Settings.
        XCTAssertFalse(app.staticTexts["cloud.not-configured"].exists)
        XCTAssertFalse(app.buttons["Restore purchases"].exists)
        // There is no translation service choice: requests go through the signed-in account.
        let description = app.staticTexts["settings.provider-description"]
        for _ in 0..<4 where !description.exists { app.swipeUp() }
        XCTAssertTrue(description.waitForExistence(timeout: 5))
        XCTAssertTrue(description.label.contains("Sign in with Google"))
        XCTAssertFalse(app.buttons["settings.provider-mode"].exists)
        // The app holds no OpenAI key, model or prompt settings.
        for _ in 0..<4 { app.swipeUp() }
        XCTAssertFalse(app.secureTextFields["OpenAI API key"].exists)
        XCTAssertFalse(app.buttons["settings.reasoning-effort"].exists)
    }
}
