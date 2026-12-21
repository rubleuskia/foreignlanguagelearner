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
        let disabled = app.staticTexts["cloud.not-configured"]
        XCTAssertTrue(disabled.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Restore purchases"].exists)
        let mode = app.buttons["settings.provider-mode"]
        for _ in 0..<4 where !mode.isHittable { app.swipeUp() }
        XCTAssertTrue(mode.exists); mode.tap()
        app.buttons["Subscription"].firstMatch.tap()
        let description = app.staticTexts["settings.provider-description"]
        XCTAssertTrue(description.waitForExistence(timeout: 5))
        XCTAssertTrue(description.label.contains("24 hours"))
        mode.tap(); app.buttons["Google account"].firstMatch.tap()
        XCTAssertTrue(description.label.contains("Sign in with Google"))
        // The app holds no OpenAI key, model or prompt settings.
        for _ in 0..<4 { app.swipeUp() }
        XCTAssertFalse(app.secureTextFields["OpenAI API key"].exists)
        XCTAssertFalse(app.buttons["settings.reasoning-effort"].exists)
    }
}
