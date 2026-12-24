import XCTest

final class ActivityDashboardFlowTests: XCTestCase {
    @MainActor func testPeriodsAndNavigation() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--activity-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Activity")
        XCTAssertTrue(app.segmentedControls["activity.period"].waitForExistence(timeout: 10))
        let words = app.descendants(matching: .any)["activity.card.words"]
        XCTAssertTrue(words.waitForExistence(timeout: 10))
        capture(app, "Activity — Week")
        app.segmentedControls.buttons["Day"].tap()
        // Each period change hides the cards until its report is loaded, so wait for the new value.
        waitForValue(words, "18")
        capture(app, "Activity — Day")
        app.buttons["activity.previous"].tap()
        let today = app.buttons["Today"]
        XCTAssertTrue(today.waitForExistence(timeout: 5))
        today.tap()
        XCTAssertTrue(today.waitForNonExistence(timeout: 5))
        waitForValue(words, "18")
        app.segmentedControls.buttons["Month"].tap()
        XCTAssertTrue(words.waitForExistence(timeout: 10))
        capture(app, "Activity — Month")
        XCTAssertFalse(app.buttons["activity.language"].exists)
    }

    /// Waits until a metric card shows `value`. The card's combined accessibility label starts
    /// with the metric value, followed by its title.
    @MainActor private func waitForValue(_ card: XCUIElement, _ value: String,
                                         file: StaticString = #filePath, line: UInt = #line) {
        let shown = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == true AND label BEGINSWITH %@", value + ","),
                                              object: card)
        let result = XCTWaiter.wait(for: [shown], timeout: 10)
        XCTAssertEqual(result, .completed, "Expected \(value), card shows: \(card.exists ? card.label : "nothing")",
                       file: file, line: line)
    }

    @MainActor func testEmptyActivityHasRealZerosAndNoFutureNavigation() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Activity")
        XCTAssertTrue(app.descendants(matching: .any)["activity.card.words"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.descendants(matching: .any)["activity.card.words"].label.contains("0"))
        XCTAssertFalse(app.buttons["activity.next"].isEnabled)
        capture(app, "Activity — Empty")
    }


    @MainActor func testRussianDashboardAtAccessibilityTextSize() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--activity-fixture", "--test-russian-ui", "--reset-interface-language",
                               "--reset-interface-language", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Активность")
        XCTAssertTrue(app.segmentedControls["activity.period"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.descendants(matching: .any)["activity.card.words"].waitForExistence(timeout: 10))
        capture(app, "Activity — Russian large text")
        // R3-IOS2-05: beside its count a title was broken by letters ("Урове / нь 3", "Сери / я").
        for (title, value) in [(app.staticTexts["activity.level.4.title"], app.staticTexts["activity.level.4.count"]),
                               (app.staticTexts["activity.streak.title"], app.staticTexts["activity.streak"])] {
            for _ in 0..<12 where !(value.exists && value.frame.maxY < app.frame.height * 0.85) { app.swipeUp(velocity: .slow) }
            capture(app, "Activity — Russian large text, \(value.identifier)")
            XCTAssertLessThanOrEqual(title.frame.maxY, value.frame.minY + 1, "\(title.frame), \(value.frame)")
        }
        let calendar = app.descendants(matching: .any)["activity.calendar"].firstMatch
        for _ in 0..<12 where !(calendar.exists && calendar.frame.maxY < app.frame.height * 0.85) { app.swipeUp(velocity: .slow) }
        capture(app, "Activity — Russian large text, calendar")
    }

    @MainActor func testRussianDashboard() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--activity-fixture", "--test-russian-ui", "--reset-interface-language"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Активность")
        XCTAssertTrue(app.descendants(matching: .any)["activity.card.words"].waitForExistence(timeout: 10))
        capture(app, "Активность — Неделя")
        app.segmentedControls.buttons["День"].tap()
        capture(app, "Активность — День")
        app.segmentedControls.buttons["Месяц"].tap()
        capture(app, "Активность — Месяц")
        app.swipeUp()
        capture(app, "Активность — Детали")
    }

    @MainActor func testPracticeAnswerAppearsInActivity() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.buttons["Dictionary"].firstMatch.tap()
        app.startRound()
        XCTAssertTrue(app.buttons["learn.preview-learn"].waitForExistence(timeout: 5))
        app.buttons["learn.preview-learn"].tap()
        app.buttons["learn.check"].tap()
        app.buttons["learn.right"].tap()
        XCTAssertTrue(app.staticTexts["Round complete"].waitForExistence(timeout: 5))
        app.buttons["Close"].tap()
        app.selectTab("Activity")
        let card = app.descendants(matching: .any)["activity.card.advanced"]
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        XCTAssertTrue(card.label.contains("1"))
    }

    @MainActor func testStatisticsStayCachedUntilLongPullToRefresh() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        app.selectTab("Activity")
        let count = app.descendants(matching: .any)["activity.card.advanced"]
        XCTAssertTrue(count.waitForExistence(timeout: 10))
        XCTAssertTrue(count.label.contains("0"))
        app.buttons["Dictionary"].firstMatch.tap()
        app.startRound()
        XCTAssertTrue(app.buttons["learn.preview-learn"].waitForExistence(timeout: 5))
        app.buttons["learn.preview-learn"].tap()
        app.buttons["learn.check"].tap()
        app.buttons["learn.right"].tap()
        XCTAssertTrue(app.staticTexts["Round complete"].waitForExistence(timeout: 5))
        app.buttons["Close"].tap()
        app.selectTab("Activity")
        XCTAssertTrue(count.waitForExistence(timeout: 10))
        XCTAssertTrue(count.label.contains("0"), "Returning to Activity must preserve its cached snapshot")
        let scroll = app.scrollViews["activity.scroll"]
        scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.40))
            .press(forDuration: 0.05, thenDragTo: scroll.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.85)))
        let updated = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label CONTAINS '1'"), object: count)
        XCTAssertEqual(XCTWaiter.wait(for: [updated], timeout: 10), .completed)
        capture(app, "Activity — Explicit pull refresh")
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name; attachment.lifetime = .keepAlways
        add(attachment)
    }
}
