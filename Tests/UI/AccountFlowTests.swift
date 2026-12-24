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

        // Deleting the account removes its books from the device: the next sign-in opens an empty account.
        let delete = app.buttons["account.delete"]
        for _ in 0..<3 where !delete.isHittable { app.swipeUp() }
        delete.tap()
        let confirmDelete = app.buttons["account.delete.confirm"].firstMatch
        XCTAssertTrue(confirmDelete.waitForExistence(timeout: 5))
        let screen = XCTAttachment(screenshot: app.screenshot())
        screen.name = "delete-account"; screen.lifetime = .keepAlways
        add(screen)
        confirmDelete.tap()
        app.waitForLibraryStartup()
        openSettings(app)
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 10))
        app.buttons["account.google"].tap()
        app.waitForLibraryStartup()
        XCTAssertFalse(app.staticTexts["Text example"].firstMatch.waitForExistence(timeout: 3))
    }
}
