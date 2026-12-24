import Vision
import XCTest

final class LibraryShelfFlowTests: XCTestCase {
    @MainActor private func launch(_ arguments: String...) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"] + arguments
        app.launch()
        app.waitForLibraryStartup()
        return app
    }

    /// R3-IOS1-06: only Play moved a book to "Continue reading", so a book read without sound never got there.
    @MainActor func testContinueReadingOffersTheBookReadLastWithoutSound() {
        let app = launch("--progressive-books-fixture")
        let resume = app.buttons["library.continue"]
        for title in ["Combined example", "Text example", "Combined example"] {
            let row = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.' AND label BEGINSWITH %@", title)).firstMatch
            for _ in 0..<5 where !row.isHittable { app.swipeUp(velocity: .slow) }
            row.tap()
            app.buttons["book.continue"].tap()
            let next = app.buttons["Next page"]
            XCTAssertTrue(next.waitForExistence(timeout: 10))
            next.tap()
            app.navigationBars.buttons.firstMatch.tap()
            XCTAssertTrue(app.buttons["book.continue"].waitForExistence(timeout: 5))
            app.navigationBars.buttons.firstMatch.tap()
            for _ in 0..<5 where !resume.isHittable { app.swipeDown() }
            resume.tap()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5), "Continue reading opens \(title)")
            app.navigationBars.buttons.firstMatch.tap()
            XCTAssertTrue(resume.waitForExistence(timeout: 5))
        }
    }

    /// R4-IOS2-05: the card stood over "No matching books" for a book that was only downloaded.
    @MainActor func testABookNobodyOpenedIsNotOfferedToContinue() {
        let app = launch("--reading-vocabulary-fixture", "--never-opened-fixture")
        let row = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["library.continue"].exists)
        row.tap()
        app.buttons["book.continue"].tap()
        XCTAssertTrue(app.textViews["reader.transcript"].firstMatch.waitForExistence(timeout: 10))
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["book.continue"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 5), "Opened once, it is offered")
    }

    /// R3-IOS1-01: the pinned heading had no background, so covers, titles and progress showed through it.
    @MainActor func testRowsDoNotShowThroughThePinnedHeading() throws {
        let app = launch("--progressive-books-fixture", "--long-shelf-fixture", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryXXXL")
        let heading = app.staticTexts["All books"].firstMatch
        let sort = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Recent'")).firstMatch
        XCTAssertTrue(heading.waitForExistence(timeout: 5))
        let rows = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.'"))
        /// Steps in which the rows moved and the heading did not.
        var pinnedSteps = 0
        for step in 0..<14 {
            let headingBefore = heading.frame.minY, rowsBefore = rows.allElementsBoundByIndex.map(\.frame.minY)
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7))
            start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: -60)), withVelocity: .slow, thenHoldForDuration: 0.2)
            heading.waitUntilStill()
            guard abs(heading.frame.minY - headingBefore) < 1, rows.allElementsBoundByIndex.map(\.frame.minY) != rowsBefore else { continue }
            pinnedSteps += 1
            let strip = CGRect(x: heading.frame.maxX + 8, y: heading.frame.minY,
                               width: sort.frame.minX - heading.frame.maxX - 16, height: heading.frame.height)
            let screenshot = app.screenshot()
            let contrast = try contrast(of: screenshot.image, in: strip, screenWidth: app.frame.width)
            let attachment = XCTAttachment(screenshot: screenshot)
            attachment.name = "Pinned heading, step \(step), contrast \(contrast)"; attachment.lifetime = .keepAlways; add(attachment)
            XCTAssertLessThan(contrast, 0.06, "Something shows through the heading at step \(step)")
        }
        XCTAssertEqual(heading.frame.minX, rows.firstMatch.frame.minX, accuracy: 1, "The heading keeps the margin of the rows")
        XCTAssertGreaterThan(pinnedSteps, 1, "The rows moved under the pinned heading")
    }

    /// The difference between the lightest and the darkest pixel, 0...1.
    @MainActor private func contrast(of image: UIImage, in rect: CGRect, screenWidth: CGFloat) throws -> Double {
        let format = UIGraphicsImageRendererFormat(); format.scale = 1
        let scale = image.size.width / screenWidth
        let area = CGRect(x: rect.minX * scale, y: rect.minY * scale, width: rect.width * scale, height: rect.height * scale)
        let crop = UIGraphicsImageRenderer(size: area.size, format: format).image { _ in
            image.draw(at: CGPoint(x: -area.minX, y: -area.minY))
        }
        let width = Int(area.width), height = Int(area.height)
        var pixels = [UInt8](repeating: 0, count: width * height)
        try pixels.withUnsafeMutableBytes { buffer in
            let bitmap = try XCTUnwrap(CGContext(data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8,
                bytesPerRow: width, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue))
            bitmap.draw(try XCTUnwrap(crop.cgImage), in: CGRect(x: 0, y: 0, width: width, height: height))
        }
        return Double(try XCTUnwrap(pixels.max()) - XCTUnwrap(pixels.min())) / 255
    }
}

/// R3-IOS1-02: Russian titles between the buttons of a navigation bar were cut: "Добавит…", "Импортир…", "Библиот…".
final class ScreenTitleFlowTests: XCTestCase {
    private static let largest = "UICTContentSizeCategoryAccessibilityXXXL"

    @MainActor private func launch(size: String?, _ arguments: String...) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--test-russian-ui", "--reset-interface-language"] + arguments
            + (size.map { ["-UIPreferredContentSizeCategoryName", $0] } ?? [])
        app.launch()
        app.waitForLibraryStartup()
        return app
    }

    /// A cut title keeps its whole label and accessibility frame, so the words are read from the screen. A sheet may still
    /// be on its way up at first; a title that is cut stays so.
    @MainActor private func assertWhole(_ title: String, in app: XCUIApplication, height: CGFloat = 1, _ note: String) throws {
        let deadline = Date().addingTimeInterval(5)
        while true {
            // The screen, not the app: a screenshot of the app is cropped in landscape.
            let screenshot = XCUIScreen.main.screenshot(), text = try words(on: screenshot, height: height)
            let whole = text.localizedCaseInsensitiveContains(title)
            guard whole || Date() >= deadline else { continue }
            let attachment = XCTAttachment(screenshot: screenshot)
            attachment.name = "\(title), \(note)"; attachment.lifetime = .keepAlways; add(attachment)
            return XCTAssertTrue(whole, "\(title) is cut, \(note). The screen says: \(text)")
        }
    }

    /// The words in the upper part of the screen, `height` of it, from top to bottom.
    @MainActor private func words(on screenshot: XCUIScreenshot, height: CGFloat) throws -> String {
        let request = VNRecognizeTextRequest()
        request.recognitionLanguages = ["ru-RU", "en-US"]
        // Vision counts from the bottom.
        request.regionOfInterest = CGRect(x: 0, y: 1 - height, width: 1, height: height)
        try VNImageRequestHandler(cgImage: XCTUnwrap(screenshot.image.cgImage)).perform([request])
        return (request.results ?? []).sorted { $0.boundingBox.maxY > $1.boundingBox.maxY }
            .compactMap { $0.topCandidates(1).first?.string }.joined(separator: " ")
    }

    /// R3-IOS1-05: the sidebar of the iPad wrote "Библ-иотека", "Катал-ог". Runs on an iPad only.
    @MainActor func testTabsOfTheIPadAreWholeWords() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "The iPhone has no sidebar")
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        let app = launch(size: Self.largest, "--progressive-books-fixture")
        let names = ["Библиотека", "Каталог", "Словарь", "Активность"]
        for name in names { try assertWhole(name, in: app, "tabs of the iPad") }
        // The sidebar may start open or closed: where there is one, the other state is checked too.
        let sidebar = app.buttons.matching(NSPredicate(format: "identifier ==[c] 'ToggleSidebar'")).firstMatch
        if sidebar.exists {
            sidebar.tap()
            sidebar.waitUntilStill()
            for name in names { try assertWhole(name, in: app, "tabs of the iPad, the sidebar toggled") }
        }
        app.buttons["Каталог"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Каталог"].waitForExistence(timeout: 5))
    }

    @MainActor func testTitleOfTheScrolledLibraryIsWhole() throws {
        for size in [nil, "UICTContentSizeCategoryXXXL", "UICTContentSizeCategoryAccessibilityM", Self.largest] {
            let app = launch(size: size, "--progressive-books-fixture", "--long-shelf-fixture")
            app.swipeUp(); app.swipeUp()
            let title = app.navigationBars.staticTexts["Библиотека"].firstMatch
            XCTAssertTrue(title.waitForExistence(timeout: 5))
            title.waitUntilStill()
            // Only the bar: the tab below has the same name.
            try assertWhole("Библиотека", in: app, height: 0.15, "scrolled, \(size ?? "default size")")
            app.terminate()
        }
    }

    @MainActor func testTitlesOfTheImportScreensAreWhole() throws {
        for size in [nil, Self.largest] {
            let app = launch(size: size)
            let note = size ?? "default size", upload = app.buttons["library.upload"]
            for _ in 0..<4 where !upload.isHittable { app.swipeUp() }
            upload.tap()
            try assertWhole("Добавить книгу", in: app, note)
            let subtitles = app.buttons["Аудио или видео с субтитрами SRT / VTT"]
            for _ in 0..<8 where !(subtitles.exists && subtitles.isHittable) { app.swipeUp() }
            subtitles.tap()
            XCTAssertTrue(app.buttons["import.media"].waitForExistence(timeout: 5))
            try assertWhole("Добавить материал", in: app, note)
            app.terminate()
        }
    }

    @MainActor func testTitleOfTheBackupPreviewIsWhole() throws {
        for size in [nil, Self.largest] {
            let app = launch(size: size, "--progressive-books-fixture", "--backup-import-fixture")
            app.buttons["library.backup"].tap()
            app.buttons["library.backup.import"].tap()
            XCTAssertTrue(app.buttons["library.backup.restore"].waitForExistence(timeout: 10))
            try assertWhole("Импортировать библиотеку", in: app, size ?? "default size")
            app.terminate()
        }
    }

    @MainActor func testTitleOfTheDictionaryImportIsWhole() throws {
        for size in [nil, Self.largest] {
            let app = launch(size: size, "--learning-ux-fixture", "--backup-import-fixture")
            app.buttons["library.backup"].tap()
            app.buttons["Импортировать JSON словаря"].tap()
            app.buttons["Объединить словарь"].tap()
            XCTAssertTrue(app.buttons["Применить"].waitForExistence(timeout: 10))
            try assertWhole("Предпросмотр импорта", in: app, size ?? "default size")
            app.terminate()
        }
    }
}
