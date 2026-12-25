import XCTest

final class OnboardingFlowTests: XCTestCase {
    @MainActor func testLargeTextTipKeepsDismissActionReachableByScrolling() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--progressive-books-fixture", "--onboarding-fixture",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let book = app.staticTexts["Text example"].firstMatch
        XCTAssertTrue(app.buttons["library.settings"].waitForExistence(timeout: 10))
        for _ in 0..<8 where !book.exists || !book.isHittable { app.swipeUp() }
        XCTAssertTrue(book.exists)
        book.tap()
        app.buttons["book.continue"].tap()
        let dismiss = app.buttons["onboarding.got-it"]
        XCTAssertTrue(dismiss.waitForExistence(timeout: 10))
        let tip = app.scrollViews.containing(.button, identifier: "onboarding.got-it").firstMatch
        XCTAssertTrue(tip.exists)
        for _ in 0..<6 where !dismiss.isHittable { tip.swipeUp() }
        XCTAssertTrue(dismiss.isHittable)
        capture(app, name: "Accessible reading tip")
        dismiss.tap()
        XCTAssertTrue(app.textViews["reader.transcript"].exists)
    }

    @MainActor func testEmptyLibraryLeadsToAliceWithoutExams() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--builtin-library-fixture"]
        app.launch()
        XCTAssertFalse(app.tabBars.buttons["Exams"].exists)
        app.buttons["library.start-tutorial"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["builtin.featured"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Alicja w Krainie Czarów"].exists)
        capture(app, name: "Free library with the tutorial book")
    }

    @MainActor func testTutorialBookTourWalksThroughReaderButtons() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--progressive-books-fixture", "--onboarding-fixture", "--tutorial-book-fixture"]
        app.launch()
        let book = app.staticTexts["Combined example"].firstMatch
        for _ in 0..<8 where !book.exists || !book.isHittable { app.swipeUp() }
        book.tap()
        app.buttons["book.continue"].tap()
        let next = app.buttons["tour.next"]
        XCTAssertTrue(next.waitForExistence(timeout: 10))
        capture(app, name: "Tour first step")
        var steps = 0
        while next.waitForExistence(timeout: 3), steps < 12 {
            next.tap(); steps += 1
        }
        XCTAssertEqual(steps, 8) // play, position, chapters, speed, Aa, ✓, ⋮, tap a word
        XCTAssertFalse(app.buttons["onboarding.got-it"].exists)
        let transcript = app.textViews["reader.transcript"]
        XCTAssertTrue(transcript.exists)
        // The second stage follows the first tapped word and walks through the selection dock.
        // "day" on the first line of "A new day begins."
        transcript.staticTexts.firstMatch.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 70, dy: 13)).tap()
        XCTAssertTrue(app.staticTexts["reader.selection.text"].waitForExistence(timeout: 5))
        XCTAssertTrue(next.waitForExistence(timeout: 10))
        capture(app, name: "Tour selection dock")
        var dockSteps = 0
        while next.waitForExistence(timeout: 3), dockSteps < 8 { next.tap(); dockSteps += 1 }
        XCTAssertGreaterThanOrEqual(dockSteps, 4) // add, explain, copy, close; listen and sentence when available
    }

    @MainActor func testWizardPutsAudioWithTextFirstAndKeepsCommitUnavailableWithoutFiles() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        app.buttons["library.upload"].tap()
        for title in ["Audio and text", "Book text", "Audio file"] {
            XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", title)).firstMatch.exists)
        }
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "ZIP")).firstMatch.exists)
        capture(app, name: "Import choices")
        app.buttons["import.source.aligned"].tap()
        XCTAssertTrue(app.buttons["alignment.create"].waitForExistence(timeout: 10))
        app.navigationBars["Audio and text"].buttons["Done"].tap()
        app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Book text")).firstMatch.tap()
        XCTAssertTrue(app.buttons["Choose TXT"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["import.check"].isEnabled)
        XCTAssertFalse(app.buttons["import.commit"].exists)
    }

    @MainActor func testTextOnlyReaderHasNoPlayerAndCanAddAudio() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--progressive-books-fixture"]
        app.launch()
        app.staticTexts["Text example"].firstMatch.tap()
        app.buttons["book.continue"].tap()
        XCTAssertTrue(app.textViews["reader.transcript"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.sliders["Playback position"].exists)
        capture(app, name: "Text-only reading")
        app.buttons["book.resources"].tap()
        app.buttons["Add audio"].tap()
        XCTAssertTrue(app.buttons["Choose audio"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["import.check"].isEnabled)
    }

    @MainActor func testAudioOnlyAndUntimedCombinedBooksOpenUsefulScreens() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--progressive-books-fixture"]
        app.launch()
        app.staticTexts["Audio example"].firstMatch.tap()
        app.buttons["book.continue"].tap()
        XCTAssertTrue(app.staticTexts["Listen to your book"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.sliders["Track playback position"].exists)
        capture(app, name: "Audio-only listening")
        app.buttons["book.resources"].tap()
        app.buttons["Add text"].tap()
        XCTAssertTrue(app.buttons["Choose TXT"].waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        app.navigationBars.buttons.firstMatch.tap()
        app.navigationBars.buttons.firstMatch.tap()
        app.staticTexts["Combined example"].firstMatch.tap()
        app.buttons["book.continue"].tap()
        XCTAssertTrue(app.textViews["reader.transcript"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["No timed transcript for this track"].exists)
        XCTAssertTrue(app.sliders["Track playback position"].exists)
    }

    @MainActor func testTipsCanBeDismissedAndResetWithoutDeletingBooks() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--progressive-books-fixture", "--onboarding-fixture"]
        app.launch()
        app.staticTexts["Text example"].firstMatch.tap()
        app.buttons["book.continue"].tap()
        XCTAssertTrue(app.buttons["onboarding.got-it"].waitForExistence(timeout: 10))
        capture(app, name: "First reading tip")
        app.buttons["onboarding.got-it"].tap()
        app.navigationBars.buttons.firstMatch.tap()
        app.navigationBars.buttons.firstMatch.tap()
        app.buttons["library.settings"].tap()
        app.buttons["settings.reset-tips"].tap()
        app.navigationBars.buttons.firstMatch.tap()
        // The book opened before is offered first on the shelf.
        let book = app.buttons["Text example"].firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 5))
        book.tap()
        app.buttons["book.continue"].tap()
        XCTAssertTrue(app.buttons["onboarding.got-it"].waitForExistence(timeout: 5))
    }

    @MainActor private func capture(_ app: XCUIApplication, name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
