import XCTest

extension XCUIApplication {
    /// Opens the reader's "Aa" menu and returns one of its items by identifier.
    @MainActor func readerOption(_ identifier: String) -> XCUIElement {
        buttons["reader.options"].tap()
        let item = buttons[identifier]
        _ = item.waitForExistence(timeout: 5)
        return item
    }
}
