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

    /// A guest sees the catalog; the page of a book offers the sign-in and is open again after it.
    @MainActor func testGuestSignsInOnThePageOfABookAndComesBackToIt() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--account-fixture", "--guest-catalog-fixture", "--premium-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Catalog")
        XCTAssertTrue(app.descendants(matching: .any)["catalog.free-shelf"].waitForExistence(timeout: 10))
        XCTAssertEqual(app.staticTexts.matching(identifier: "Free books").count, 1)
        capture(app, "Catalog of a guest")
        let book = app.buttons["catalog.book.lalka"].firstMatch
        for _ in 0..<6 where !(book.exists && book.isHittable) { app.swipeUp() }
        book.tap()
        let signIn = app.buttons["catalog.sign-in"]
        XCTAssertTrue(signIn.waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["catalog.places"].exists)
        capture(app, "Book of a guest")
        signIn.tap()
        XCTAssertTrue(app.buttons["account.google"].waitForExistence(timeout: 5))
        capture(app, "Sign in for a book")
        app.buttons["account.google"].tap()
        XCTAssertTrue(app.staticTexts["catalog.places"].waitForExistence(timeout: 20), "The page of the book did not come back")
        XCTAssertTrue(app.navigationBars["Lalka"].exists)
        XCTAssertEqual(app.staticTexts["catalog.places"].label, "Free catalog books left: 2 of 3")
        XCTAssertFalse(signIn.exists)
        XCTAssertTrue(app.buttons["Add to library"].exists)
        capture(app, "Book after the sign-in")
        app.buttons["catalog.premium"].tap()
        XCTAssertTrue(app.buttons["premium.buy.yearly"].waitForExistence(timeout: 10))
        app.openSettings()
        let status = app.staticTexts["settings.premium-status"]
        for _ in 0..<5 where !status.exists { app.swipeUp() }
        capture(app, "Settings of an account")
        XCTAssertTrue(app.buttons["settings.premium"].label.hasPrefix("Get Premium"), app.buttons["settings.premium"].label)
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
