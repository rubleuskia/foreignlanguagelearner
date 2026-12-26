import XCTest

final class CatalogNavigationFlowTests: XCTestCase {
    /// Without the open catalog a guest still has the free books and no sign-in error. Own books are added in the library.
    @MainActor func testGuestSeesTheFreeShelf() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        app.selectTab("Catalog")
        XCTAssertTrue(app.descendants(matching: .any)["catalog.free-shelf"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Add your own book"].exists)
        XCTAssertFalse(app.staticTexts["Sign in to your account in Settings."].exists)
    }

    /// A guest sees which books are free. Adding another one opens the Premium page, and a sign-in there leads back to the book.
    @MainActor func testABookOfTheCatalogNeedsPremium() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--account-fixture", "--guest-catalog-fixture", "--premium-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Catalog")
        XCTAssertTrue(app.descendants(matching: .any)["catalog.free-shelf"].waitForExistence(timeout: 10))
        let free = app.buttons["catalog.book.carroll-alicja-w-krainie-czarow"].firstMatch
        XCTAssertTrue(free.waitForExistence(timeout: 5)); XCTAssertTrue(free.label.contains("Free"), free.label)
        capture(app, "Catalog of a guest")
        let book = app.buttons["catalog.book.lalka"].firstMatch
        for _ in 0..<6 where !(book.exists && book.isHittable) { app.swipeUp() }
        XCTAssertTrue(book.label.contains("Premium"), book.label)
        book.tap()
        let add = app.buttons["catalog.add"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        capture(app, "Book of a guest")
        add.tap()
        let limit = app.staticTexts["premium.limit"]
        XCTAssertTrue(limit.waitForExistence(timeout: 5))
        XCTAssertEqual(limit.label, "This book is part of Premium. The books marked “Free” are open to everyone.")
        capture(app, "Premium for a book")
        app.buttons["account.google"].tap()
        // The sign-in builds the screens anew for the account; the Premium page closes a moment later than the book is there.
        XCTAssertTrue(app.navigationBars["Premium"].waitForNonExistence(timeout: 20))
        XCTAssertTrue(app.navigationBars["Lalka"].waitForExistence(timeout: 10), "The page of the book did not come back")
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        capture(app, "Book after the sign-in")
        add.tap()
        XCTAssertTrue(app.buttons["premium.buy.yearly"].waitForExistence(timeout: 10), "An account without Premium")
        app.buttons["premium.done"].tap()
        XCTAssertTrue(app.navigationBars["Premium"].waitForNonExistence(timeout: 5))
        app.openSettings()
        let status = app.staticTexts["settings.premium-status"]
        for _ in 0..<5 where !status.exists { app.swipeUp() }
        capture(app, "Settings of an account")
        XCTAssertTrue(app.buttons["settings.premium"].label.hasPrefix("Get Premium"), app.buttons["settings.premium"].label)
        XCTAssertTrue(app.buttons["settings.premium"].label.contains("The whole catalog and your own books"))
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let screen = XCTAttachment(screenshot: app.screenshot())
        screen.name = name; screen.lifetime = .keepAlways; add(screen)
    }

    @MainActor func testBookPageShowsTheAuthorAndOpensABookOfTheLibrary() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--builtin-library-fixture", "--test-russian-ui",
                               "--reset-interface-language"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Каталог")
        let book = app.buttons["catalog.book.lalka"].firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 10)); book.tap()
        let open = app.buttons["catalog.open"]
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["catalog.add"].exists, "The book is in the library")
        XCTAssertGreaterThan(open.frame.width, app.frame.width * 0.8, "The main action is as wide as the page")
        XCTAssertTrue(open.isHittable)
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Catalog — a book of the library"
        screenshot.lifetime = .keepAlways; add(screenshot)
        let author = app.buttons["Об авторе"]
        for _ in 0..<3 where !author.isHittable { app.swipeUp() }
        author.tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Польский писатель и журналист")).firstMatch.waitForExistence(timeout: 5))
        for _ in 0..<3 where !open.isHittable { app.swipeDown() }
        open.tap()
        XCTAssertTrue(app.navigationBars["О книге"].waitForExistence(timeout: 5))
    }

    @MainActor func testRequestsOpenBooksAndStayOpenAcrossStatusUpdates() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--catalog-navigation-fixture"]
        app.launch()
        app.selectTab("Catalog")
        let requests = app.buttons["catalog.requests"]
        XCTAssertTrue(requests.waitForExistence(timeout: 10)); requests.tap()
        for title in ["Antek", "Lalka"] {
            let row = app.buttons["catalog.request.\(title.lowercased())"]
            XCTAssertTrue(row.waitForExistence(timeout: 5)); row.tap()
            let detail = app.navigationBars[title]
            XCTAssertTrue(detail.waitForExistence(timeout: 5))
            XCTAssertTrue(app.buttons["Download and import book"].exists)
            // The app's normal polling loop changes fixture statuses every five seconds.
            // Detect even a transient pop while the selected book is open.
            let popped = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: detail)
            popped.isInverted = true
            wait(for: [popped], timeout: 7)
            XCTAssertTrue(detail.exists)
            detail.buttons.element(boundBy: 0).tap()
            XCTAssertTrue(app.navigationBars["Import requests"].waitForExistence(timeout: 5))
        }
        app.navigationBars["Import requests"].buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Catalog"].waitForExistence(timeout: 5))
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "Catalog after returning from import requests"
        screenshot.lifetime = .keepAlways; add(screenshot)
    }
}
