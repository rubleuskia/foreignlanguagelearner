import XCTest

extension XCUIApplication {
    /// The text of a page of the reader. It is a static text up to iOS 26. Since iOS 27 it is a text view with a label, inside
    /// the whole page, which has the text as its value.
    @MainActor func readerPage(startingWith text: String) -> XCUIElement {
        descendants(matching: .any).matching(NSPredicate(
            format: "(elementType == %lu AND (value BEGINSWITH %@ OR label BEGINSWITH %@)) OR (elementType == %lu AND label BEGINSWITH %@)",
            XCUIElement.ElementType.staticText.rawValue, text, text, XCUIElement.ElementType.textView.rawValue, text)).firstMatch
    }

    /// The items of the "Aa" menu. iOS 27 does not pass on the identifiers of menu items, so there an item is known by its title.
    private static let readerOptionTitles = [
        "reader.new-words": "New words",
        "reader.layout.pages": "Book pages",
        "reader.parallel-text.off": "Off",
        "reader.parallel-text.tap": "On tap",
        "reader.parallel-text.under": "Under the sentence",
        "reader.parallel-text.columns": "Two columns",
        "reader.parallel-text.audio-first": "Audio first",
        "reader.parallel-text.prefetch": "Translate ahead",
    ]

    /// Opens the reader's "Aa" menu and returns one of its items by identifier.
    @MainActor func readerOption(_ identifier: String) -> XCUIElement {
        buttons["reader.options"].tap()
        let item = openReaderOption(identifier)
        _ = item.waitForExistence(timeout: 5)
        return item
    }

    /// An item of the "Aa" menu that is already open.
    @MainActor func openReaderOption(_ identifier: String) -> XCUIElement {
        guard #available(iOS 27, *) else { return buttons[identifier] }
        guard let title = Self.readerOptionTitles[identifier] else { fatalError("No title for \(identifier)") }
        return buttons.matching(NSPredicate(format: "label == %@ OR label BEGINSWITH %@", title, title + ",")).firstMatch
    }
}
