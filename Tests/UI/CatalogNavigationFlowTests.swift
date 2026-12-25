import XCTest

final class CatalogNavigationFlowTests: XCTestCase {
    /// A guest gets the free shelf only, never the operator genres or an operator sign-in error. Own books are added in the library.
    @MainActor func testGuestSeesTheFreeShelfWithoutOperatorCatalog() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        let tab = app.tabBars.buttons["Catalog"]
        XCTAssertTrue(tab.waitForExistence(timeout: 15)); tab.tap()
        XCTAssertTrue(app.descendants(matching: .any)["catalog.free-shelf"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Add your own book"].exists)
        XCTAssertFalse(app.buttons["All genres"].exists)
        XCTAssertFalse(app.staticTexts["Sign in to your account in Settings."].exists)
    }

    @MainActor func testBookPageShowsTheAuthorAndOpensABookOfTheLibrary() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--builtin-library-fixture", "--test-russian-ui",
                               "--reset-interface-language"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Каталог")
        let book = app.buttons["catalog.book.lalka"]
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
        let tab = app.tabBars.buttons["Catalog"]
        XCTAssertTrue(tab.waitForExistence(timeout: 15)); tab.tap()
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
