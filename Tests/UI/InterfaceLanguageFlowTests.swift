import XCTest

final class InterfaceLanguageFlowTests: XCTestCase {
    @MainActor func testRussianDefaultAndEnglishSwitchAcrossTabs() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--test-russian-ui", "--reset-interface-language", "--learning-ux-fixture"]
        app.launch()
        XCTAssertTrue(app.tabBars.buttons["Библиотека"].waitForExistence(timeout: 10))
        app.buttons["library.settings"].tap()
        let picker = app.buttons["settings.interface-language"]
        XCTAssertTrue(picker.waitForExistence(timeout: 5))
        let signIn = app.buttons["account.google"]
        XCTAssertEqual(signIn.label, "Войти через Google")
        picker.tap()
        app.buttons["English"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 5))
        XCTAssertEqual(signIn.label, "Sign in with Google")
        picker.tap()
        app.buttons["Polski"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Ustawienia"].waitForExistence(timeout: 5))
        XCTAssertEqual(signIn.label, "Zaloguj się przez Google")
        XCTAssertTrue(app.tabBars.buttons["Biblioteka"].exists)
        picker.tap()
        app.buttons["English"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.tabBars.buttons["Library"].waitForExistence(timeout: 5))
        app.tabBars.buttons["Catalog"].tap()
        XCTAssertTrue(app.navigationBars["Catalog"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.tabBars.buttons["Practice"].exists)
        app.tabBars.buttons["Dictionary"].tap()
        app.buttons["dictionary.repeat"].tap()
        XCTAssertTrue(app.buttons["learn.start"].waitForExistence(timeout: 5))
    }
}
