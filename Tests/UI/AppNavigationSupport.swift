import XCTest

extension XCUIApplication {
    /// Waits for the launch work in `ContentView`'s startup task to finish. The library backup
    /// button stays disabled until the reading-vocabulary store is ready, the last step of that
    /// task. Until then fixtures are still being seeded and the tab view keeps re-rendering, and on
    /// a slow CI simulator the main thread can be busy for tens of seconds, so taps sent earlier
    /// may never reach the tab bar.
    @MainActor func waitForLibraryStartup(timeout: TimeInterval = 60) {
        let backup = buttons["library.backup"]
        XCTAssertTrue(backup.waitForExistence(timeout: timeout), "Library did not appear after launch")
        XCTAssertTrue(backup.wait(for: \.isEnabled, toEqual: true, timeout: timeout),
                      "Library startup did not finish")
    }

    /// Selects a tab and waits until the tab bar reports it as selected.
    ///
    /// The floating tab bar can drop a synthesized tap on a loaded CI simulator: the tap is sent and
    /// the app goes idle, but the selection never changes (seen in CI for the Activity tab, with the
    /// Library tab still selected in the failure snapshot). The tap is sent again only while the tab
    /// is still not selected, so a tab that ignores taps still fails here with a clear message.
    @MainActor func selectTab(_ title: String, timeout: TimeInterval = 20) {
        let tab = tabBars.buttons[title]
        XCTAssertTrue(tab.waitForExistence(timeout: timeout), "Tab \(title) does not exist")
        for _ in 0..<3 where !tab.isSelected {
            XCTAssertTrue(tab.wait(for: \.isHittable, toEqual: true, timeout: timeout), "Tab \(title) is not hittable")
            tab.tap()
            if tab.wait(for: \.isSelected, toEqual: true, timeout: timeout / 2) { return }
        }
        XCTAssertTrue(tab.isSelected, "Tab \(title) was not selected")
    }

    /// Checks that a system file importer was presented over the app.
    ///
    /// The importer is a remote view served by a separate DocumentManager process. On a cold CI
    /// simulator its sheet can stay blank for more than 30 seconds, and its Browse/Cancel buttons
    /// can be missing from the snapshots taken through the app, so tests must not depend on them.
    /// The app-side presentation is deterministic: once the menu that opened it is gone, the sheet
    /// covers `covered` (an element of the presenting screen) and keeps covering it.
    @MainActor func assertFileImporterPresented(covering covered: XCUIElement, closedMenuItem: XCUIElement,
                                                file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(closedMenuItem.waitForNonExistence(timeout: 10), "Menu did not close", file: file, line: line)
        XCTAssertTrue(covered.wait(for: \.isHittable, toEqual: false, timeout: 15),
                      "No sheet was presented over the app", file: file, line: line)
        let uncovered = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: covered)
        uncovered.isInverted = true
        XCTAssertEqual(XCTWaiter.wait(for: [uncovered], timeout: 2), .completed,
                       "The presented sheet was dismissed", file: file, line: line)
        XCTAssertFalse(alerts.firstMatch.exists, "An alert was shown instead of the file importer", file: file, line: line)
    }
}
