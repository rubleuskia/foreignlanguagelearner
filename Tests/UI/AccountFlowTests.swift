import XCTest

/// Uses a DEBUG fixture identity and an on-disk store under a throwaway root (`--account-fixture`).
final class AccountFlowTests: XCTestCase {
    @MainActor private func openSettings(_ app: XCUIApplication) {
        app.waitForLibraryStartup()
        let settings = app.buttons["library.settings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()
    }

    @MainActor func testGuestDataMovesOnceIntoGoogleAccountAndSignOutIsolatesIt() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--account-fixture", "--progressive-books-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        XCTAssertTrue(app.staticTexts["Text example"].firstMatch.waitForExistence(timeout: 20))

        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 10))
        app.buttons["account.google"].tap()
        let move = app.buttons["Move to account"]
        XCTAssertTrue(move.waitForExistence(timeout: 10), "The guest transfer was not offered")
        move.tap()

        // The app reopens on the account's store with the moved book.
        app.waitForLibraryStartup()
        XCTAssertTrue(app.staticTexts["Text example"].firstMatch.waitForExistence(timeout: 20))
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.signed-in"].waitForExistence(timeout: 10),
                      "Still signed out after moving guest data")

        let signOut = app.buttons["Sign out"].firstMatch
        for _ in 0..<3 where !signOut.isHittable { app.swipeUp() }
        signOut.tap()
        let confirm = app.sheets.buttons["Sign out"].firstMatch.exists ? app.sheets.buttons["Sign out"].firstMatch
            : app.buttons.matching(identifier: "Sign out").element(boundBy: 1)
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        app.waitForLibraryStartup()
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 10))

        // Signing in again returns to the account without asking about guest data a second time.
        app.buttons["account.google"].tap()
        XCTAssertFalse(app.buttons["Move to account"].waitForExistence(timeout: 3))
        app.waitForLibraryStartup()
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.signed-in"].waitForExistence(timeout: 10))

        // Deleting the account asks first and then opens the guest.
        let delete = app.buttons["account.delete"]
        for _ in 0..<3 where !delete.isHittable { app.swipeUp() }
        delete.tap()
        let confirmDelete = app.buttons["account.delete.confirm"].firstMatch
        XCTAssertTrue(confirmDelete.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["account.delete.subscription"].firstMatch.exists)
        let screen = XCTAttachment(screenshot: app.screenshot())
        screen.name = "delete-account"; screen.lifetime = .keepAlways
        add(screen)
        confirmDelete.tap()
        app.waitForLibraryStartup()
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 10))
    }

    /// Apple's sign-in opens its own account. Deleting it tells how to unlink the Apple Account, which the app cannot do itself.
    @MainActor func testAppleAccountIsDeletedWithTheUnlinkingHint() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--account-fixture"]
        app.launch()
        openSettings(app)
        let apple = app.buttons["account.apple"].firstMatch
        XCTAssertTrue(apple.waitForExistence(timeout: 10))
        let screen = XCTAttachment(screenshot: app.screenshot())
        screen.name = "sign-in-buttons"; screen.lifetime = .keepAlways
        add(screen)
        apple.tap()
        app.waitForLibraryStartup()
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.signed-in"].waitForExistence(timeout: 10))
        let delete = app.buttons["account.delete"]
        for _ in 0..<3 where !delete.isHittable { app.swipeUp() }
        delete.tap()
        let confirm = app.buttons["account.delete.confirm"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        app.waitForLibraryStartup()
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label BEGINSWITH 'The account is deleted.'")).firstMatch.waitForExistence(timeout: 5))
    }

    /// LIVE-04: the text about the server asked a signed-in person to sign in.
    @MainActor func testTranslationSettingsAskOnlyAGuestToSignIn() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--account-fixture"]
        app.launch()
        openSettings(app)
        let description = app.staticTexts["settings.provider-description"]
        for _ in 0..<5 where !(description.exists && description.isHittable) { app.swipeUp() }
        XCTAssertTrue(description.label.contains("Sign in at the top of Settings"), description.label)
        signIn(app, "account.google")
        for _ in 0..<5 where !(description.exists && description.isHittable) { app.swipeUp() }
        XCTAssertEqual(description.label, "Selected text and bounded context are sent through our backend to OpenAI.")
    }

    /// Each account has its own consent to cloud analysis: off at first, kept for its owner, deleted with the account.
    @MainActor func testConsentToCloudAnalysisIsNotSharedBetweenAccounts() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--account-fixture", "--progressive-books-fixture"]
        app.launch()

        openSettings(app)
        setConsent(app, on: true)
        signIn(app, "account.google", movingGuest: true)
        assertConsent(app, isOn: false, "The guest's consent moved into the account")
        setConsent(app, on: true)
        signOut(app)

        signIn(app, "account.apple")
        assertConsent(app, isOn: false, "The next account inherited the consent")
        signOut(app)

        signIn(app, "account.google")
        assertConsent(app, isOn: true, "A returning learner lost the consent")
        scrollToTop(app)
        let delete = app.buttons["account.delete"]
        for _ in 0..<3 where !delete.isHittable { app.swipeUp() }
        delete.tap()
        let confirm = app.buttons["account.delete.confirm"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        openSettings(app)
        signIn(app, "account.google")
        assertConsent(app, isOn: false, "The consent outlived the deleted account")
    }

    @MainActor private func scrollToTop(_ app: XCUIApplication) {
        for _ in 0..<3 { app.swipeDown() }
    }

    @MainActor private func consentSwitch(_ app: XCUIApplication) -> XCUIElement {
        let consent = app.switches["settings.cloud-analysis"].firstMatch
        for _ in 0..<5 where !(consent.exists && consent.isHittable) { app.swipeUp() }
        XCTAssertTrue(consent.waitForExistence(timeout: 5))
        return consent
    }

    @MainActor private func assertConsent(_ app: XCUIApplication, isOn: Bool, _ message: String) {
        XCTAssertEqual(consentSwitch(app).value as? String, isOn ? "1" : "0", message)
    }

    @MainActor private func setConsent(_ app: XCUIApplication, on: Bool) {
        let consent = consentSwitch(app)
        consent.waitUntilStill()
        consent.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        let expected = NSPredicate(format: "value == %@", on ? "1" : "0")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: expected, object: consent)], timeout: 5), .completed)
    }

    /// Starts and ends on the Settings screen.
    @MainActor private func signIn(_ app: XCUIApplication, _ button: String, movingGuest: Bool = false) {
        scrollToTop(app)
        let signIn = app.buttons[button].firstMatch
        XCTAssertTrue(signIn.waitForExistence(timeout: 10))
        signIn.tap()
        if movingGuest {
            let move = app.buttons["Move to account"]
            XCTAssertTrue(move.waitForExistence(timeout: 10))
            move.tap()
        }
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.signed-in"].waitForExistence(timeout: 10))
    }

    /// Starts and ends on the Settings screen.
    @MainActor private func signOut(_ app: XCUIApplication) {
        scrollToTop(app)
        let signOut = app.buttons["Sign out"].firstMatch
        for _ in 0..<3 where !signOut.isHittable { app.swipeUp() }
        signOut.tap()
        let confirm = app.sheets.buttons["Sign out"].firstMatch.exists ? app.sheets.buttons["Sign out"].firstMatch
            : app.buttons.matching(identifier: "Sign out").element(boundBy: 1)
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 10))
    }
}
