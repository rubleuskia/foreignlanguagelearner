import XCTest

final class UpdateRequiredFlowTests: XCTestCase {
    /// The backend refuses this version: the catalog and Premium ask for the update, the library still opens.
    @MainActor func testARefusedVersionKeepsTheLibrary() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--update-required-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        XCTAssertFalse(app.staticTexts["update.message"].exists)
        app.selectTab("Catalog")
        XCTAssertTrue(app.staticTexts["update.message"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.descendants(matching: .any)["catalog.free-shelf"].exists)
        let screen = XCTAttachment(screenshot: app.screenshot())
        screen.name = "Update required"; screen.lifetime = .keepAlways
        add(screen)
        app.openSettings()
        let premium = app.buttons["settings.premium"]
        for _ in 0..<6 where !(premium.exists && premium.isHittable) { app.swipeUp() }
        premium.tap()
        XCTAssertTrue(app.staticTexts["update.message"].waitForExistence(timeout: 10))
    }
}
