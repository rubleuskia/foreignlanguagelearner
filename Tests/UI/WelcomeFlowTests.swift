import XCTest

final class WelcomeFlowTests: XCTestCase {
    @MainActor private func launch(_ arguments: String...) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--welcome-fixture"] + arguments
        app.launch()
        return app
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name; attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor func testFirstLaunchOffersBothAccountsAndTheGuest() {
        let app = launch()
        let guest = app.buttons["welcome.guest"], google = app.buttons["account.google"], apple = app.buttons["account.apple"]
        XCTAssertTrue(guest.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["welcome.guest-note"].isHittable)
        XCTAssertEqual(google.frame.width, apple.frame.width, accuracy: 1)
        XCTAssertEqual(google.frame.height, apple.frame.height, accuracy: 1)
        XCTAssertFalse(app.tabBars.firstMatch.exists)
        capture(app, "First launch")
        guest.tap()
        app.waitForLibraryStartup()
        XCTAssertFalse(guest.exists)
    }

    @MainActor func testSigningInOpensTheAccountAndSigningOutTheLibraryOfTheGuest() {
        let app = launch("--account-fixture")
        let google = app.buttons["account.google"]
        XCTAssertTrue(google.waitForExistence(timeout: 10))
        google.tap()
        app.waitForLibraryStartup()
        app.buttons["library.settings"].tap()
        let signOut = app.buttons["Sign out"].firstMatch
        XCTAssertTrue(signOut.waitForExistence(timeout: 10))
        for _ in 0..<3 where !signOut.isHittable { app.swipeUp() }
        signOut.tap()
        // The question has a button of the same name; the one that asked is covered meanwhile.
        XCTAssertTrue(app.staticTexts["Sign out?"].waitForExistence(timeout: 5))
        app.buttons.matching(NSPredicate(format: "label == 'Sign out'")).allElementsBoundByIndex.first(where: \.isHittable)?.tap()
        app.waitForLibraryStartup()
        XCTAssertFalse(app.buttons["welcome.guest"].exists)
    }

    @MainActor func testTheLargestTextScrollsToTheGuest() {
        let app = launch("--test-russian-ui", "--reset-interface-language",
                         "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL")
        let guest = app.buttons["welcome.guest"]
        XCTAssertTrue(guest.waitForExistence(timeout: 10))
        capture(app, "First launch — the largest text")
        for _ in 0..<4 where !guest.isHittable { app.swipeUp() }
        capture(app, "First launch — the largest text, scrolled")
        XCTAssertTrue(guest.isHittable)
    }
}
