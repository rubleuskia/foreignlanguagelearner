import XCTest

extension XCUIApplication {
    /// Waits for the launch work in `ContentView`'s startup task to finish. The add button of the
    /// Library gets its name when the reading-vocabulary store is ready, the last step of that
    /// task. Until then fixtures are still being seeded and the tab view keeps re-rendering, and on
    /// a slow CI simulator the main thread can be busy for tens of seconds, so taps sent earlier
    /// may never reach the tab bar.
    @MainActor func waitForLibraryStartup(timeout: TimeInterval = 60) {
        XCTAssertTrue(buttons["library.add-menu"].waitForExistence(timeout: timeout), "Library startup did not finish")
    }

    /// A plan of the Premium page, brought into view. The plans stand under what Premium gives and what a buyer has to know, so
    /// a short screen shows them after a scroll, and a row outside the screen is not in the hierarchy at all.
    @MainActor func premiumPlan(_ identifier: String = "premium.buy.yearly") -> XCUIElement {
        let plan = buttons[identifier]
        _ = plan.waitForExistence(timeout: 5)
        for _ in 0..<5 where !(plan.exists && plan.isHittable) { swipeUp(velocity: .slow) }
        for _ in 0..<5 where !(plan.exists && plan.isHittable) { swipeDown(velocity: .slow) }
        return plan
    }

    /// Whether the Premium page says that Premium is active. That row is the first of the page, above a screen scrolled to the plans.
    @MainActor func showsActivePremium(timeout: TimeInterval = 5) -> Bool {
        let active = descendants(matching: .any)["premium.active"].firstMatch
        if active.waitForExistence(timeout: timeout) { return true }
        for _ in 0..<4 where !active.exists { swipeDown(velocity: .slow) }
        return active.exists
    }

    /// Opens the Settings tab, whatever the interface language is.
    @MainActor func openSettings(file: StaticString = #filePath, line: UInt = #line) {
        let title = NSPredicate(format: "label IN %@", ["Settings", "Настройки", "Ustawienia"])
        let tab = UIDevice.current.userInterfaceIdiom == .pad ? buttons.matching(title).firstMatch : tabBars.buttons.matching(title).firstMatch
        // At the largest text sizes the row of an iPad in portrait has a second page.
        let next = buttons["Next Page"].firstMatch
        if !tab.waitForExistence(timeout: 5), next.exists { next.tap() }
        XCTAssertTrue(tab.waitForExistence(timeout: 20), "No Settings tab", file: file, line: line)
        let account = descendants(matching: .any).matching(NSPredicate(format: "identifier IN %@", ["account.guest", "account.signed-in"])).firstMatch
        for _ in 0..<3 where !account.exists {
            tab.tap()
            if account.waitForExistence(timeout: 10) { return }
        }
        XCTAssertTrue(account.exists, "Settings did not open", file: file, line: line)
    }

    /// Opens Settings → Library backup.
    @MainActor func openBackup(file: StaticString = #filePath, line: UInt = #line) {
        openSettings(file: file, line: line)
        let backup = buttons["library.backup"]
        for _ in 0..<6 where !(backup.exists && backup.isHittable) { swipeUp() }
        backup.tap()
        XCTAssertTrue(buttons["library.backup.export"].waitForExistence(timeout: 10), "Library backup did not open", file: file, line: line)
    }

    /// Selects a tab and waits until the tab bar reports it as selected.
    ///
    /// The floating tab bar can drop a synthesized tap on a loaded CI simulator: the tap is sent and
    /// the app goes idle, but the selection never changes (seen in CI for the Activity tab, with the
    /// Library tab still selected in the failure snapshot). The tap is sent again only while the tab
    /// is still not selected, so a tab that ignores taps still fails here with a clear message.
    @MainActor func selectTab(_ title: String, timeout: TimeInterval = 20) {
        // The top row of an iPad is not a tab bar for XCTest.
        let tab = UIDevice.current.userInterfaceIdiom == .pad ? buttons[title].firstMatch : tabBars.buttons[title]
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
    /// The app-side presentation is deterministic: once the button or the menu that opened it is done, the sheet
    /// covers `covered` (an element of the presenting screen) and keeps covering it.
    @MainActor func assertFileImporterPresented(covering covered: XCUIElement, closedMenuItem: XCUIElement? = nil,
                                                file: StaticString = #filePath, line: UInt = #line) {
        if let closedMenuItem {
            XCTAssertTrue(closedMenuItem.waitForNonExistence(timeout: 10), "Menu did not close", file: file, line: line)
        }
        XCTAssertTrue(covered.wait(for: \.isHittable, toEqual: false, timeout: 15),
                      "No sheet was presented over the app", file: file, line: line)
        let uncovered = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: covered)
        uncovered.isInverted = true
        XCTAssertEqual(XCTWaiter.wait(for: [uncovered], timeout: 2), .completed,
                       "The presented sheet was dismissed", file: file, line: line)
        XCTAssertFalse(alerts.firstMatch.exists, "An alert was shown instead of the file importer", file: file, line: line)
    }
}
