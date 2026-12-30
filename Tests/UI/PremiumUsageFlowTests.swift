import XCTest

/// The Premium page shows what the account has used, with the numbers the backend gave, and leads to the books kept in the cloud.
final class PremiumUsageFlowTests: XCTestCase {
    @MainActor private func openPremium(_ arguments: [String]) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"] + arguments
        app.launch()
        app.openSettings()
        let premium = app.buttons["settings.premium"]
        for _ in 0..<5 where !(premium.exists && premium.isHittable) { app.swipeUp() }
        premium.waitUntilStill()
        premium.tap()
        XCTAssertTrue(app.navigationBars["Premium"].waitForExistence(timeout: 10))
        return app
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name; shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor private func reach(_ element: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<6 where !(element.exists && element.isHittable) { app.swipeUp(velocity: .slow) }
    }

    @MainActor private func signIn(_ arguments: [String]) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--account-fixture"] + arguments
        app.launch()
        app.waitForLibraryStartup()
        app.openSettings()
        XCTAssertTrue(app.descendants(matching: .any)["account.guest"].waitForExistence(timeout: 10))
        app.buttons["account.google"].tap()
        let move = app.buttons["Move to account"]
        if move.waitForExistence(timeout: 5) { move.tap() }
        app.waitForLibraryStartup()
        return app
    }

    /// The page of an account whose session has ended had neither a limit nor a way back in.
    @MainActor func testAnEndedSessionIsOpenedAgainFromThePremiumPage() {
        let app = signIn(["--premium-fixture", "--session-ended-fixture"])
        app.openSettings()
        let premium = app.buttons["settings.premium"]
        reach(premium, in: app)
        premium.waitUntilStill()
        premium.tap()
        let again = app.buttons["premium.sign-in-again"]
        XCTAssertTrue(again.waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["premium.requests"].exists)
        capture(app, "Premium — The session has ended")
        again.tap()
        XCTAssertTrue(app.staticTexts["premium.requests"].waitForExistence(timeout: 10))
        XCTAssertFalse(again.exists)
    }

    /// "Everything is ready" stood here with no request left.
    @MainActor func testTheHelpSaysThatTheRequestsHaveRunOut() {
        let app = signIn(["--premium-fixture", "--cloud-session-fixture", "--trial-exhausted-fixture", "--learning-ux-fixture",
                          "--unsupported-pair-fixture"])
        app.selectTab("Dictionary")
        let entry = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'dictionary.entry.'")).firstMatch
        reach(entry, in: app)
        capture(app, "Dictionary of the account")
        XCTAssertTrue(entry.exists)
        entry.tap()
        let help = app.buttons["dictionary.translation-help"]
        reach(help, in: app)
        capture(app, "Entry without a translation")
        XCTAssertTrue(help.exists)
        help.tap()
        let on = app.buttons["translation-help.turn-on"]
        if on.waitForExistence(timeout: 5) { on.tap() }
        let used = app.staticTexts["translation-help.used-up"]
        XCTAssertTrue(used.waitForExistence(timeout: 5))
        XCTAssertEqual(used.label, "You have used all free contextual translation requests.")
        XCTAssertFalse(app.staticTexts["translation-help.ready"].exists)
        capture(app, "Help — The requests have run out")
        app.buttons["translation-help.premium"].tap()
        XCTAssertTrue(app.navigationBars["Premium"].waitForExistence(timeout: 10))
    }

    /// Own books synchronized earlier stay in the cloud without Premium: the free page shows what they hold and lets the
    /// learner delete them. Buying Premium adds the hours; a book deleted from the cloud frees its storage.
    @MainActor func testThePageShowsWhatIsUsedAndABookCanBeDeletedFromTheCloud() {
        let app = openPremium(["--premium-fixture", "--cloud-storage-fixture"])
        let requests = app.staticTexts["premium.requests"]
        XCTAssertTrue(requests.waitForExistence(timeout: 10))
        XCTAssertEqual(requests.label, "Free requests: 40 of 100")
        let storage = app.staticTexts["premium.storage"]
        XCTAssertTrue(storage.waitForExistence(timeout: 10))
        XCTAssertEqual(storage.label, "Your books in the cloud: 1.75 GB of 10 GB")
        XCTAssertFalse(app.staticTexts["premium.hours"].exists, "The hours come with Premium")
        XCTAssertTrue(app.staticTexts["The whole catalog, any number of own books and 20 hours of audio synchronization a month."].exists)
        XCTAssertTrue(app.staticTexts["Catalog books open while Premium is active. Your own books stay open after it ends."].exists)
        capture(app, "Premium — Free account with books in the cloud")
        let disclosure = app.staticTexts["A page of parallel text uses one request for every 3 sentences."]
        reach(disclosure, in: app)
        XCTAssertTrue(disclosure.exists)
        XCTAssertTrue(app.staticTexts["Up to 30 questions a day and 5 GB of downloads a day."].exists)
        let yearly = app.premiumPlan()
        XCTAssertTrue(yearly.isHittable)
        capture(app, "Premium — What a buyer is told before the plans")
        yearly.tap()

        // The plans have left the page; what is active stands at its top.
        XCTAssertTrue(yearly.waitForNonExistence(timeout: 10))
        XCTAssertTrue(app.showsActivePremium())
        XCTAssertTrue(requests.waitForExistence(timeout: 5))
        XCTAssertEqual(requests.label, "Requests this month: 0 of 5,000")
        let hours = app.staticTexts["premium.hours"]
        XCTAssertTrue(hours.waitForExistence(timeout: 10))
        XCTAssertEqual(hours.label, "Synchronization hours this month: 3.5 of 20")
        capture(app, "Premium — Active with usage")

        app.buttons["premium.manage-storage"].tap()
        XCTAssertTrue(app.navigationBars["Books in the cloud"].waitForExistence(timeout: 5))
        let large = app.descendants(matching: .any)["storage.book.large"].firstMatch
        XCTAssertTrue(large.waitForExistence(timeout: 5))
        let small = app.descendants(matching: .any)["storage.book.small"].firstMatch
        XCTAssertLessThan(large.frame.minY, small.frame.minY, "The largest book is first")
        XCTAssertTrue(large.label.contains("Long own novel") && large.label.contains("1.5 GB"), large.label)
        capture(app, "Books in the cloud")
        app.buttons["storage.delete.large"].tap()
        XCTAssertTrue(app.staticTexts["Delete this book from the cloud?"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["The book stays on this device. It can no longer be downloaded to another device, and the hours used for it are not returned."].exists)
        capture(app, "Books in the cloud — Confirmation")
        app.buttons["storage.confirm-delete"].firstMatch.tap()
        XCTAssertTrue(large.waitForNonExistence(timeout: 5))
        XCTAssertTrue(small.exists)
        XCTAssertEqual(app.staticTexts["storage.used"].label, "Your books in the cloud: 250 MB of 10 GB")
        app.buttons["storage.done"].tap()
        XCTAssertTrue(app.navigationBars["Books in the cloud"].waitForNonExistence(timeout: 5))
        let freed = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in storage.label == "Your books in the cloud: 250 MB of 10 GB" }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [freed], timeout: 5), .completed, storage.label)
    }

    /// While Premium is not on sale the page explains the plans and offers nothing to buy.
    @MainActor func testNothingIsOfferedWhilePremiumIsNotOnSale() {
        let app = openPremium(["--book-limit-fixture"])
        XCTAssertTrue(app.staticTexts["premium.requests"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["premium.storage"].exists, "Nothing is kept in the cloud")
        let note = app.staticTexts["Premium is not on sale yet."]
        reach(note, in: app)
        XCTAssertTrue(note.exists)
        XCTAssertFalse(app.buttons["premium.buy.yearly"].exists)
        XCTAssertFalse(app.buttons["premium.buy.monthly"].exists)
        XCTAssertFalse(app.buttons["premium.restore"].exists)
        capture(app, "Premium — Not on sale")
    }
}
