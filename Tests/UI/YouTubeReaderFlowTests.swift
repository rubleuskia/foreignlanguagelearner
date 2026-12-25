import XCTest

final class YouTubeReaderFlowTests: XCTestCase {
    override func tearDown() async throws { await MainActor.run { XCUIDevice.shared.orientation = .portrait } }

    @MainActor private func openVideo(_ arguments: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--youtube-fixture", "-reader.text-layout", "vertical"] + arguments
        app.launch()
        let video = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.'")).firstMatch
        app.waitForLibraryStartup()
        for _ in 0..<5 where !(video.exists && video.isHittable) { app.swipeUp(velocity: .slow) }
        video.tap()
        XCTAssertTrue(app.buttons["book.continue"].waitForExistence(timeout: 5))
        app.buttons["book.continue"].tap()
        XCTAssertTrue(app.textViews["reader.transcript"].firstMatch.waitForExistence(timeout: 10))
        return app
    }

    /// R3-IOS2-03
    @MainActor func testFollowAudioIsNotOfferedWhileThePhraseIsOnTheScreen() {
        let app = openVideo()
        let text = app.textViews["reader.transcript"].firstMatch, close = app.buttons["reader.selection.close"]
        text.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.12)).tap()
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        close.tap()
        XCTAssertTrue(close.waitForNonExistence(timeout: 3))
        XCTAssertFalse(app.buttons["Follow audio"].waitForExistence(timeout: 1.5))
    }

    /// R3-AND2-03: without the network the video stayed black without a word; the subtitles need no network.
    @MainActor func testWithoutTheNetworkTheSubtitlesAreReadableAndTheVideoSaysWhy() {
        let app = openVideo(["--youtube-offline-fixture"])
        let message = app.staticTexts["The video needs an internet connection. The subtitles can be read without it."]
        XCTAssertTrue(message.waitForExistence(timeout: 10))
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "YouTube without the network"; shot.lifetime = .keepAlways
        add(shot)
        app.buttons["youtube.retry"].tap()
        XCTAssertTrue(message.waitForExistence(timeout: 10), "Still no network")
        app.textViews["reader.transcript"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.12, dy: 0.12)).tap()
        XCTAssertTrue(app.buttons["reader.selection.close"].waitForExistence(timeout: 5))
    }

    /// R4-PAR-04: with the first script in the cache, the next part of the player failed without a word.
    @MainActor func testTheSecondScriptOfThePlayerThatDoesNotLoadSaysWhy() { expectMessage(withoutThe: "script") }
    @MainActor func testTheFrameOfThePlayerThatDoesNotLoadSaysWhy() { expectMessage(withoutThe: "frame") }
    @MainActor func testTheCodeOfThePlayerThatDoesNotLoadSaysWhy() { expectMessage(withoutThe: "code") }

    @MainActor private func expectMessage(withoutThe part: String) {
        let app = openVideo(["--youtube-offline-\(part)-fixture"])
        let message = app.staticTexts["The video needs an internet connection. The subtitles can be read without it."]
        XCTAssertTrue(message.waitForExistence(timeout: 10))
        app.buttons["youtube.retry"].tap()
        XCTAssertTrue(message.waitForExistence(timeout: 10), "Still no network")
    }

    /// R4-IOS2-04: beside the text the message had the height the video left it, one line.
    @MainActor func testMessageWithoutTheNetworkIsWholeInLandscape() {
        for size in ["L", "AccessibilityXXXL"] {
            let app = openVideo(["--youtube-offline-fixture", "--test-russian-ui", "--reset-interface-language",
                                 "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategory" + size])
            let message = app.staticTexts["Для видео нужен интернет. Субтитры можно читать и без него."]
            XCTAssertTrue(message.waitForExistence(timeout: 10))
            turn(app)
            let retry = app.buttons["youtube.retry"], text = app.textViews["reader.transcript"].firstMatch
            retry.waitUntilStill()
            let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            shot.name = "YouTube without the network in landscape \(size)"; shot.lifetime = .keepAlways
            add(shot)
            XCTAssertLessThanOrEqual(message.frame.maxX, text.frame.minX + 1)
            if size == "L" {
                XCTAssertGreaterThan(message.frame.height, 28, "The caption needs two lines: \(message.frame)")
                XCTAssertTrue(retry.isHittable)
            } else {
                // Larger than the screen, the message scrolls to its button.
                for _ in 0..<5 where !retry.isHittable { message.swipeUp(velocity: .slow) }
                XCTAssertTrue(retry.isHittable, "\(retry.frame)")
            }
            app.terminate()
            XCUIDevice.shared.orientation = .portrait
        }
    }

    @MainActor private func turn(_ app: XCUIApplication) {
        XCUIDevice.shared.orientation = .landscapeLeft
        let screen = app.windows.firstMatch
        let turned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in screen.frame.width > screen.frame.height }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [turned], timeout: 5), .completed)
    }

    /// On a phone on its side the video kept 220 points of the height, and the text and the dock shared what was left.
    @MainActor func testTextAndDockHaveRoomBesideTheVideoInLandscape() {
        let app = openVideo()
        let text = app.textViews["reader.transcript"].firstMatch
        turn(app)
        let screen = app.windows.firstMatch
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
