import XCTest

final class YouTubeReaderFlowTests: XCTestCase {
    override func tearDown() async throws { await MainActor.run { XCUIDevice.shared.orientation = .portrait } }

    /// On a phone on its side the video kept 220 points of the height, and the text and the dock shared what was left.
    @MainActor func testTextAndDockHaveRoomBesideTheVideoInLandscape() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--youtube-fixture", "-reader.text-layout", "vertical"]
        app.launch()
        let video = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.'")).firstMatch
        XCTAssertTrue(video.waitForExistence(timeout: 10))
        video.tap()
        XCTAssertTrue(app.buttons["book.continue"].waitForExistence(timeout: 5))
        app.buttons["book.continue"].tap()
        let text = app.textViews["reader.transcript"].firstMatch
        XCTAssertTrue(text.waitForExistence(timeout: 10))
        XCUIDevice.shared.orientation = .landscapeLeft
        let screen = app.windows.firstMatch
        let turned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in screen.frame.width > screen.frame.height }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [turned], timeout: 5), .completed)
        let player = app.descendants(matching: .any)["youtube.player"].firstMatch
        XCTAssertFalse(player.frame.intersects(text.frame), "\(player.frame), \(text.frame)")
        XCTAssertGreaterThan(text.frame.height, screen.frame.height / 2, "\(text.frame) of \(screen.frame)")
        text.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.1)).tap()
        let close = app.buttons["reader.selection.close"]
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        XCTAssertTrue(close.isHittable)
        XCTAssertGreaterThanOrEqual(close.frame.minX, player.frame.maxX, "The dock leaves the video uncovered")
    }
}
