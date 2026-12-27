import XCTest

/// R4-IOS2-01: a menu over a playing reader stays where the person scrolled it. The position of the audio changes five times
/// a second; a menu built again at each change went back to its first row.
final class ReaderMenuFlowTests: XCTestCase {
    private let largest = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]

    override func tearDown() async throws { await MainActor.run { XCUIDevice.shared.orientation = .portrait } }

    @MainActor private func openReader(_ arguments: [String] = [], playing: Bool) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--phrase-pages-fixture", "--long-audio-fixture",
                               "-reader.text-layout", "pages"] + arguments
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        XCTAssertTrue(app.textViews["reader.transcript"].firstMatch.waitForExistence(timeout: 10))
        if playing {
            app.buttons["Play"].tap()
            XCTAssertTrue(app.buttons["Pause"].waitForExistence(timeout: 5))
        }
        return app
    }

    @MainActor private func expectMenuKeepsItsPlace(in app: XCUIApplication, playing: Bool = true, file: StaticString = #filePath, line: UInt = #line) {
        let first = app.readerOption("reader.layout.pages"), last = app.openReaderOption("reader.parallel-text.prefetch")
        XCTAssertTrue(first.exists, file: file, line: line)
        first.waitUntilStill()
        // Only the rows on the screen exist, and the menu may be no taller than two of them.
        capture(app, "Opened menu")
        // At the largest text size the layout rows stand below the menu's edge, so the drag starts from a row above them.
        let origin = app.coordinate(withNormalizedOffset: .zero), row = (playing ? first : app.buttons["Larger text"]).frame
        let from = origin.withOffset(CGVector(dx: row.midX, dy: row.midY))
        for _ in 0..<(playing ? 3 : 8) where !(last.exists && last.isHittable) {
            from.press(forDuration: 0.05, thenDragTo: origin.withOffset(CGVector(dx: row.midX, dy: max(10, row.midY - 250))))
        }
        XCTAssertTrue(last.exists && last.isHittable, "The last row is reached", file: file, line: line)
        // Six seconds are thirty changes of the position and one save of the place.
        RunLoop.current.run(until: Date().addingTimeInterval(6))
        capture(app, "Scrolled menu")
        if playing { XCTAssertTrue(app.buttons["Pause"].exists, "The book is still playing", file: file, line: line) }
        XCTAssertTrue(last.exists && last.isHittable, "The menu stays at its last row", file: file, line: line)
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name; shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor private func turn(_ app: XCUIApplication) {
        XCUIDevice.shared.orientation = .landscapeLeft
        let window = app.windows.firstMatch
        let turned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in window.frame.width > window.frame.height }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [turned], timeout: 5), .completed)
    }

    @MainActor func testMenuKeepsItsPlaceWhileTheBookPlays() {
        expectMenuKeepsItsPlace(in: openReader(playing: true))
    }

    @MainActor func testMenuKeepsItsPlaceWhileTheBookPlaysInLandscape() {
        let app = openReader(playing: true)
        turn(app)
        expectMenuKeepsItsPlace(in: app)
    }

    @MainActor func testMenuKeepsItsPlaceAtTheLargestTextSizeOnPause() {
        expectMenuKeepsItsPlace(in: openReader(largest, playing: false), playing: false)
    }

    /// The same reader without chapters of its own.
    @MainActor func testMenuKeepsItsPlaceWhileASingleRecordingPlays() {
        expectMenuKeepsItsPlace(in: openReader(["--legacy-reader-fixture"], playing: true))
    }

    /// The menu shows the same rows for two unread chapters, and its action is for the one on the screen.
    @MainActor func testMenuMarksTheChapterThatIsOpenNow() {
        let app = openReader(playing: false)
        let picker = app.buttons["reader.choose-chapter"]
        app.buttons["reader.actions"].tap()
        XCTAssertTrue(app.buttons["reader.complete-chapter"].waitForExistence(timeout: 5))
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.1, dy: 0.7)).tap()
        XCTAssertTrue(app.buttons["reader.complete-chapter"].waitForNonExistence(timeout: 5))
        picker.tap()
        app.buttons["reader.chapter.two"].tap()
        let opened = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", "Chapter two"), object: picker)
        XCTAssertEqual(XCTWaiter.wait(for: [opened], timeout: 5), .completed)
        app.buttons["reader.actions"].tap()
        app.buttons["reader.complete-chapter"].tap()
        XCTAssertTrue(app.buttons["reader.confirm-completion"].waitForExistence(timeout: 10))
        app.buttons["reader.confirm-completion"].firstMatch.tap()
        XCTAssertTrue(app.buttons["reader.confirm-completion"].waitForNonExistence(timeout: 5))
        picker.tap()
        XCTAssertTrue(app.buttons["reader.chapter.two"].waitForExistence(timeout: 5))
        capture(app, "Chapters")
        XCTAssertTrue(app.buttons["reader.chapter.two"].label.contains("Read"), app.buttons["reader.chapter.two"].label)
        XCTAssertFalse(app.buttons["reader.chapter.one"].label.contains("Read"), app.buttons["reader.chapter.one"].label)
    }
}
