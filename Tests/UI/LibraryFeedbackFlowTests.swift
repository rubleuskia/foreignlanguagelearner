import XCTest

/// What the library, the import and the settings tell the learner: errors, downloads and questions.
final class LibraryFeedbackFlowTests: XCTestCase {
    @MainActor private func launch(_ arguments: String...) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"] + arguments
        app.launch()
        app.waitForLibraryStartup()
        return app
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let screenshot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        screenshot.name = name; screenshot.lifetime = .keepAlways
        add(screenshot)
    }

    /// The message is on the screen as it is, without scrolling, above the home indicator.
    @MainActor private func assertInSight(_ app: XCUIApplication, message start: String, _ screen: String,
                                          file: StaticString = #filePath, line: UInt = #line) {
        let message = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", start)).firstMatch
        let shown = message.waitForExistence(timeout: 10)
        if shown { message.waitUntilStill() }
        capture(app, "Error — \(screen)")
        XCTAssertTrue(shown, "\(screen): no message", file: file, line: line)
        XCTAssertTrue(message.isHittable, "\(screen): the message is covered", file: file, line: line)
        let visible = app.frame
        XCTAssertTrue(message.frame.minY >= visible.minY && message.frame.minY < visible.maxY - 40,
                      "\(screen): the message at \(message.frame) is outside \(visible)", file: file, line: line)
    }

    // MARK: - Import errors (R4-IOS1-01)

    @MainActor func testAnErrorOfTheSubtitleImportIsInSight() {
        let app = launch("--subtitle-import-fixture")
        app.buttons["library.upload"].tap()
        app.buttons["Audio or video with SRT / VTT subtitles"].tap()
        let split = app.switches["import.split"].firstMatch
        for _ in 0..<4 where !(split.exists && split.isHittable) { app.swipeUp() }
        split.waitUntilStill()
        split.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        XCTAssertTrue(app.steppers.firstMatch.waitForExistence(timeout: 5))
        app.swipeDown()
        let commit = app.buttons["Import"]
        XCTAssertTrue(commit.wait(for: \.isEnabled, toEqual: true, timeout: 20))
        commit.tap()
        assertInSight(app, message: "Splitting needs a timed transcript", "audio with subtitles")
    }

    @MainActor func testAnErrorOfTheSynchronizationFormIsInSight() {
        for size in ["UICTContentSizeCategoryL", "UICTContentSizeCategoryAccessibilityXXXL"] {
            let app = launch("--broken-text-fixture", "-UIPreferredContentSizeCategoryName", size)
            app.buttons["library.add-menu"].tap()
            app.buttons["library.cloud-alignment"].tap()
            XCTAssertTrue(app.buttons["alignment.audio"].waitForExistence(timeout: 10))
            assertInSight(app, message: "Choose a nonempty UTF-8 TXT file.", "audio and text, \(size)")
            XCTAssertFalse(app.buttons["Refresh status"].exists, "The status of a request has nothing to do with the file")
            app.terminate()
        }
    }

    /// The wizard refuses to save: the error belongs beside the button at the end of a long form.
    @MainActor func testAnErrorOfTheBookWizardIsInSight() {
        for size in ["UICTContentSizeCategoryL", "UICTContentSizeCategoryAccessibilityXXXL"] {
            let app = launch("--progressive-books-fixture", "--book-files-fixture", "--changed-book-fixture",
                             "-UIPreferredContentSizeCategoryName", size)
            openFiles(app, of: "Text example", action: "Replace text")
            let check = app.buttons["import.check"]
            for _ in 0..<6 where !(check.exists && check.isHittable) { app.swipeUp() }
            check.tap()
            commit(app, question: "Replace and save")
            assertInSight(app, message: "The text or known words changed", "book wizard, \(size)")
            app.terminate()
        }
    }

    @MainActor private func openFiles(_ app: XCUIApplication, of book: String, action: String) {
        let row = app.cells.containing(.staticText, identifier: book).firstMatch
        let menu = row.buttons["book.resources"]
        for _ in 0..<10 where !(menu.exists && menu.isHittable) { app.swipeUp(velocity: .slow) }
        menu.tap()
        app.buttons[action].tap()
        XCTAssertTrue(app.buttons["Cancel"].firstMatch.waitForExistence(timeout: 5))
    }

    // MARK: - Files of a book (R4-IOS1-03)

    @MainActor func testTheWizardSaysThatTheBookAlreadyHasTheOtherPart() {
        for (book, action) in [("Text example", "Add audio"), ("Audio example", "Add text")] {
            let app = launch("--progressive-books-fixture", "--book-files-fixture")
            openFiles(app, of: book, action: action)
            app.buttons["import.check"].tap()
            XCTAssertTrue(app.buttons["import.commit"].waitForExistence(timeout: 10))
            capture(app, "Review — \(action)")
            let kept = app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Already in the book'")).firstMatch
            XCTAssertTrue(kept.exists, "\(action): nothing says that the other part stays")
            XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Add later'")).firstMatch.exists, action)
            app.terminate()
        }
    }

    // MARK: - Downloads (R4-IOS1-02, R4-IOS1-04)

    @MainActor func testADownloadGoesOnWhileAnotherTabOrScreenIsOpen() {
        let app = launch("--builtin-library-fixture", "--endless-download-fixture", "--progressive-books-fixture")
        let download = app.buttons["builtin.download.carroll-alicja-w-krainie-czarow"]
        let progress = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Downloading and verifying…'")).firstMatch
        app.buttons["library.builtin"].tap()
        XCTAssertTrue(download.waitForExistence(timeout: 10))
        for _ in 0..<4 where !download.isHittable { app.swipeUp() }
        download.tap()
        XCTAssertTrue(progress.waitForExistence(timeout: 5))
        // The iPad has no tab bar element: its tabs are buttons at the top.
        for tab in ["Dictionary", "Library"] {
            if UIDevice.current.userInterfaceIdiom == .pad { app.buttons[tab].firstMatch.tap() } else { app.selectTab(tab) }
        }
        XCTAssertTrue(progress.waitForExistence(timeout: 5), "Another tab stopped the download")
        XCTAssertFalse(download.exists)
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(app.buttons["library.builtin"].waitForExistence(timeout: 5))
        app.buttons["library.builtin"].tap()
        XCTAssertTrue(app.staticTexts["Lewis Carroll"].waitForExistence(timeout: 10))
        for _ in 0..<4 where !progress.exists { app.swipeUp() }
        capture(app, "Download — after another tab and another screen")
        XCTAssertTrue(progress.exists, "Leaving the screen stopped the download")
        // The learner can still stop it.
        app.buttons["Cancel"].firstMatch.tap()
        XCTAssertTrue(download.waitForExistence(timeout: 5))
    }

    @MainActor func testANetworkErrorOfADownloadIsInTheInterfaceLanguage() {
        let app = launch("--builtin-library-fixture", "--offline-download-fixture", "--test-russian-ui", "--reset-interface-language")
        app.buttons["library.builtin"].tap()
        let download = app.buttons["builtin.download.carroll-alicja-w-krainie-czarow"]
        XCTAssertTrue(download.waitForExistence(timeout: 10))
        for _ in 0..<4 where !download.isHittable { app.swipeUp() }
        download.tap()
        assertInSight(app, message: "Нет подключения к сети.", "download without a network")
    }

    // MARK: - Questions (R4-IOS1-05)

    /// The iPad showed the questions elsewhere in landscape. The iPhone is checked upright.
    @MainActor private var orientations: [UIDeviceOrientation] {
        UIDevice.current.userInterfaceIdiom == .pad ? [.portrait, .landscapeLeft] : [.portrait]
    }

    @MainActor func testAccountQuestionsPointAtTheirButtons() {
        let app = launch("--account-fixture")
        app.buttons["library.settings"].tap()
        let google = app.buttons["account.google"]
        XCTAssertTrue(google.waitForExistence(timeout: 10))
        google.tap()
        app.waitForLibraryStartup()
        app.buttons["library.settings"].tap()
        let signOut = app.buttons["Sign out"].firstMatch, delete = app.buttons["account.delete"].firstMatch
        XCTAssertTrue(signOut.waitForExistence(timeout: 10))
        defer { XCUIDevice.shared.orientation = .portrait }
        for orientation in orientations {
            XCUIDevice.shared.orientation = orientation
            for (button, question) in [(signOut, "Sign out?"), (delete, "Delete account?"), (signOut, "Sign out?")] {
                button.waitUntilStill()
                // The question has a "Sign out" of its own.
                let anchor = button.frame
                button.tap()
                assertPopover(app, question: question, pointsAt: anchor)
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.07)).tap()
                XCTAssertTrue(app.staticTexts[question].waitForNonExistence(timeout: 5))
            }
        }
    }

    @MainActor func testTheQuestionAboutAnotherBookPointsAtItsButton() {
        let app = launch()
        app.buttons["library.add-menu"].tap()
        app.buttons["library.cloud-alignment"].tap()
        let button = app.buttons["Start another book"].firstMatch
        for _ in 0..<6 where !(button.exists && button.isHittable) { app.swipeUp() }
        button.waitUntilStill()
        let anchor = button.frame
        button.tap()
        assertPopover(app, question: "Start another book?", pointsAt: anchor)
    }

    @MainActor func testTheQuestionAboutReplacingFilesPointsAtItsButton() {
        defer { XCUIDevice.shared.orientation = .portrait }
        for orientation in orientations {
            XCUIDevice.shared.orientation = orientation
            let app = launch("--progressive-books-fixture", "--book-files-fixture")
            openFiles(app, of: "Text example", action: "Replace text")
            app.buttons["import.check"].tap()
            commit(app)
            assertPopover(app, question: "Replace existing files?", pointsAt: app.buttons["import.commit"].frame)
            app.terminate()
        }
    }

    /// R4-IOS1-05 in the dictionary: both questions come from the "•••" menu of the phrase and hung on the whole page.
    @MainActor func testTheQuestionsOfAPhraseComeFromItsMenu() {
        for (action, question) in [("Translate Again", "Replace saved translation?"), ("Delete from dictionary", "Delete “dzień dobry”?")] {
            let app = launch("--learning-ux-fixture")
            app.selectTab("Dictionary")
            let phrase = app.buttons["dictionary.entry.dzień dobry"]
            XCTAssertTrue(phrase.waitForExistence(timeout: 5))
            for _ in 0..<5 where !phrase.isHittable { app.swipeUp(velocity: .slow) }
            phrase.tap()
            let more = app.buttons["dictionary.more"].firstMatch
            XCTAssertTrue(more.waitForExistence(timeout: 5))
            more.waitUntilStill()
            let anchor = more.frame
            more.tap()
            let item = app.buttons[action].firstMatch
            XCTAssertTrue(item.waitForExistence(timeout: 5))
            for _ in 0..<4 where !item.isHittable { app.swipeUp(velocity: .slow) }
            item.waitUntilStill()
            item.tap()
            let title = app.staticTexts[question]
            XCTAssertTrue(title.waitForExistence(timeout: 5), question)
            title.waitUntilStill()
            capture(app, "Question — \(question)")
            // From a button of the navigation bar the question grows over the button itself, or hangs right under it.
            let bubble = app.popovers.firstMatch.exists ? app.popovers.firstMatch.frame : app.sheets.firstMatch.frame
            XCTAssertTrue((bubble.minX...bubble.maxX).contains(anchor.midX) && bubble.minY < anchor.maxY + 24,
                          "\(question) at \(bubble) does not come from the button at \(anchor)")
            app.terminate()
        }
    }

    /// The bubble with the question lies right above or right below the pressed button, or beside it.
    @MainActor private func assertPopover(_ app: XCUIApplication, question: String, pointsAt place: @autoclosure () -> CGRect,
                                          file: StaticString = #filePath, line: UInt = #line) {
        let title = app.staticTexts[question]
        XCTAssertTrue(title.waitForExistence(timeout: 5), question, file: file, line: line)
        title.waitUntilStill()
        capture(app, "Question — \(question)")
        let tree = XCTAttachment(string: app.debugDescription); tree.lifetime = .keepAlways; add(tree)
        // Where the button is now: a form may move before it shows the question.
        let anchor = place()
        let bubble = app.popovers.firstMatch.exists ? app.popovers.firstMatch.frame : app.sheets.firstMatch.frame
        // The arrow comes out of the middle: over or under the button the bubble touches it, beside its title it is level.
        let above = abs(anchor.minY - bubble.maxY) < 24, below = abs(bubble.minY - anchor.maxY) < 24
        let beside = abs(bubble.midY - anchor.midY) < 24
        XCTAssertTrue(above || below || beside, "\(question) at \(bubble) does not point at the button at \(anchor)", file: file, line: line)
    }

    // MARK: - The book after an import (R4-IOS1-10)

    /// The wizard is gone, the reader has the whole window, and Back returns to the shelf.
    @MainActor private func assertReaderOverShelf(_ app: XCUIApplication, _ note: String, file: StaticString = #filePath, line: UInt = #line) {
        let open = app.buttons["import.open-book"]
        XCTAssertTrue(open.waitForExistence(timeout: 20), note, file: file, line: line)
        for _ in 0..<4 where !open.isHittable { app.swipeUp() }
        open.tap()
        let actions = app.navigationBars.buttons["book.resources"].firstMatch
        XCTAssertTrue(actions.waitForExistence(timeout: 10), note, file: file, line: line)
        actions.waitUntilStill()
        capture(app, "Reader — \(note)")
        let bar = app.navigationBars.containing(.button, identifier: "book.resources").firstMatch
        XCTAssertEqual(bar.frame.width, app.frame.width, accuracy: 1, "\(note): the reader is in a window of the wizard", file: file, line: line)
        XCTAssertFalse(open.exists, "\(note): the wizard stays under the reader", file: file, line: line)
        bar.buttons.element(boundBy: 0).tap()
        let settings = app.buttons["library.settings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10) && settings.wait(for: \.isHittable, toEqual: true, timeout: 5),
                      "\(note): Back does not lead to the shelf", file: file, line: line)
        capture(app, "Shelf — \(note)")
    }

    @MainActor private func commit(_ app: XCUIApplication, question: String? = nil) {
        let commit = app.buttons["import.commit"]
        // The list makes the button when it comes into sight.
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Step 2 of 2'")).firstMatch.waitForExistence(timeout: 15))
        for _ in 0..<8 where !(commit.exists && commit.isHittable) { app.swipeUp() }
        XCTAssertTrue(commit.wait(for: \.isEnabled, toEqual: true, timeout: 15))
        commit.waitUntilStill()
        commit.tap()
        if let question { app.buttons[question].firstMatch.tap() }
    }

    @MainActor func testAnUpdatedBookOpensOverTheShelf() {
        let app = launch("--progressive-books-fixture", "--book-files-fixture")
        openFiles(app, of: "Text example", action: "Replace text")
        app.buttons["import.check"].tap()
        commit(app, question: "Replace and save")
        assertReaderOverShelf(app, "updated book")
    }

    @MainActor func testAnAddedBookOpensOverTheShelf() {
        let app = launch("--cover-import-fixture")
        app.buttons["library.upload"].tap()
        commit(app)
        assertReaderOverShelf(app, "added book")
    }

    /// Three windows lie over each other here: the synchronization, the wizard and what it opened.
    @MainActor func testASynchronizedBookOpensOverTheShelf() {
        let app = launch("--cloud-result-fixture")
        app.buttons["library.add-menu"].tap()
        app.buttons["library.cloud-alignment"].tap()
        let job = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Synchronized example'")).firstMatch
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 5))
        for _ in 0..<8 where !(job.exists && job.isHittable) { app.swipeUp() }
        job.tap()
        app.buttons["alignment.import"].tap()
        commit(app)
        assertReaderOverShelf(app, "synchronized book")
    }

    /// R4-PAR-07: the page is left while the finished book is on its way. The runner sees the files of the app: both live in
    /// the simulator's own folder.
    @MainActor func testASynchronizedBookWhosePageWasLeftLeavesNoFile() throws {
        func archives() -> [String] {
            let containers = URL(filePath: NSHomeDirectory()).deletingLastPathComponent(), manager = FileManager.default
            return ((try? manager.contentsOfDirectory(at: containers, includingPropertiesForKeys: nil)) ?? []).flatMap {
                (try? manager.contentsOfDirectory(atPath: $0.appending(path: "tmp").path)) ?? []
            }.filter { $0.hasPrefix("cloud-result-example-") }
        }
        let before = Set(archives())
        for leaves in [false, true] {
            let app = launch("--cloud-result-fixture", "--slow-cloud-result-fixture")
            app.buttons["library.add-menu"].tap()
            app.buttons["library.cloud-alignment"].tap()
            let job = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Synchronized example'")).firstMatch
            let wizard = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Step 2 of 2'")).firstMatch
            XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 5))
            for _ in 0..<8 where !(job.exists && job.isHittable) { app.swipeUp() }
            job.tap()
            app.buttons["alignment.import"].tap()
            if leaves {
                app.navigationBars["Synchronized example"].buttons.firstMatch.tap()
                XCTAssertTrue(job.waitForExistence(timeout: 5))
                // Longer than the archive takes to arrive.
                XCTAssertFalse(wizard.waitForExistence(timeout: 8), "The book opened after its page was left")
                XCTAssertEqual(Set(archives()).subtracting(before), [])
            } else {
                XCTAssertTrue(wizard.waitForExistence(timeout: 15))
                XCTAssertEqual(Set(archives()).subtracting(before).count, 1, "The runner does not see the files of the app")
                app.buttons["Cancel"].firstMatch.tap()
                XCTAssertTrue(wizard.waitForNonExistence(timeout: 5))
                XCTAssertEqual(Set(archives()).subtracting(before), [])
            }
            app.terminate()
        }
    }

    // MARK: - The bar of the iPad (R4-IOS1-09)

    /// The tabs of the iPad stand in the row of the shelf's buttons. Runs on an iPad only.
    @MainActor func testTheTabsOfTheIPadLeaveTheShelfButtonsFree() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "The tabs of the iPhone are at the bottom")
        defer { XCUIDevice.shared.orientation = .portrait }
        let names = ["pl": ["Biblioteka", "Katalog", "Słownik", "Aktywność"], "ru": ["Библиотека", "Каталог", "Словарь", "Активность"],
                     "en": ["Library", "Catalog", "Dictionary", "Activity"]]
        let opened = ["pl": "Wbudowana biblioteka", "ru": "Встроенная библиотека", "en": "Built-in library"]
        for (language, tabs) in names.sorted(by: { $0.key < $1.key }) {
            for orientation in [UIDeviceOrientation.portrait, .landscapeLeft] {
                XCUIDevice.shared.orientation = orientation
                let app = launch("--test-russian-ui", "-interface.language.v1", language, "--progressive-books-fixture")
                let note = "\(language), \(orientation == .portrait ? "portrait" : "landscape")"
                capture(app, "Bar — \(note)")
                let tabFrames = tabs.map { app.buttons[$0].firstMatch }.map { $0.exists && $0.isHittable ? $0.frame : .null }
                for (name, frame) in zip(tabs, tabFrames) {
                    XCTAssertTrue(!frame.isNull && app.frame.contains(frame), "\(note): the tab \(name) is not in sight")
                }
                for button in ["library.builtin", "library.backup", "library.settings", "library.add-menu"] {
                    let frame = app.buttons[button].firstMatch.frame
                    for (name, tab) in zip(tabs, tabFrames) {
                        XCTAssertFalse(frame.intersects(tab), "\(note): the tab \(name) at \(tab) covers \(button) at \(frame)")
                    }
                }
                // The middle of the button opens its screen, not a tab.
                app.buttons["library.builtin"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
                XCTAssertTrue(app.navigationBars[opened[language]!].waitForExistence(timeout: 5), "\(note): the button opened something else")
                app.terminate()
            }
        }
    }

    // MARK: - Texts and looks (R4-IOS1-06, 07, 08)

    @MainActor func testTheLicenceIsNotBrokenIntoShortLines() {
        let app = launch()
        app.buttons["library.settings"].tap()
        let row = app.buttons["settings.licenses"]
        for _ in 0..<6 where !(row.exists && row.isHittable) { app.swipeUp() }
        let page = pixel(of: app, x: 4, y: app.frame.midY)
        row.tap()
        let text = app.staticTexts["licenses.zipfoundation"]
        XCTAssertTrue(text.waitForExistence(timeout: 5))
        text.waitUntilStill()
        capture(app, "Licences")
        XCTAssertTrue(text.label.contains("to any person obtaining a copy of this software and associated documentation files"), text.label)
        XCTAssertEqual(pixel(of: app, x: 4, y: app.frame.midY), page, "The page has the background of the settings")
    }

    @MainActor private func pixel(of app: XCUIApplication, x: CGFloat, y: CGFloat) -> [UInt8] {
        let image = app.screenshot().image
        let scale = image.size.width / app.frame.width
        var pixel = [UInt8](repeating: 0, count: 4)
        let format = UIGraphicsImageRendererFormat(); format.scale = 1
        let dot = UIGraphicsImageRenderer(size: CGSize(width: 1, height: 1), format: format).image { _ in
            image.draw(at: CGPoint(x: -x * scale, y: -y * scale))
        }
        pixel.withUnsafeMutableBytes { buffer in
            CGContext(data: buffer.baseAddress, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(),
                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)?.draw(dot.cgImage!, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        }
        return pixel
    }

    @MainActor func testTheSwipeButtonOfABookFollowsTheLanguage() {
        let app = launch("--test-russian-ui", "--reset-interface-language", "--progressive-books-fixture")
        let row = app.cells.containing(.staticText, identifier: "Text example").firstMatch
        func swipe(_ expected: String) {
            for _ in 0..<5 where !(row.exists && row.frame.maxY < app.frame.maxY - 120) { app.swipeUp(velocity: .slow) }
            row.swipeLeft()
            let button = app.buttons[expected].firstMatch
            let shown = button.waitForExistence(timeout: 3)
            capture(app, "Swipe — \(expected)")
            XCTAssertTrue(shown, "The swipe button is not «\(expected)»")
            button.tap()
            // The book stays until the answer.
            let cancel = app.alerts.buttons[expected == "Удалить" ? "Отмена" : "Cancel"]
            XCTAssertTrue(cancel.waitForExistence(timeout: 5))
            cancel.tap()
            XCTAssertTrue(row.waitForExistence(timeout: 5))
        }
        swipe("Удалить")
        for _ in 0..<5 { app.swipeDown() }
        app.buttons["library.settings"].tap()
        let picker = app.buttons["settings.interface-language"]
        XCTAssertTrue(picker.waitForExistence(timeout: 5))
        picker.tap()
        app.buttons["English"].firstMatch.tap()
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["library.settings"].waitForExistence(timeout: 5))
        swipe("Delete")
    }

    @MainActor func testTheShelfFiltersTakeOneLine() {
        for language in ["pl", "ru", "en"] {
            let app = launch("--test-russian-ui", "-interface.language.v1", language, "--progressive-books-fixture")
            let titles = ["pl": ["Wszystkie książki", "W toku", "Przeczytane"], "ru": ["Все книги", "В процессе", "Прочитано"],
                          "en": ["All books", "In progress", "Read"]][language]!
            let buttons = titles.map { app.buttons[$0].firstMatch }
            XCTAssertTrue(buttons[0].waitForExistence(timeout: 5))
            capture(app, "Filters — \(language)")
            XCTAssertLessThan(buttons[0].frame.height, 50, "\(titles[0]) takes two lines")
            for (button, title) in zip(buttons, titles) {
                XCTAssertEqual(button.frame.height, buttons[0].frame.height, accuracy: 1, "\(title) is lower than \(titles[0])")
                XCTAssertGreaterThanOrEqual(button.frame.minX, 0); XCTAssertLessThanOrEqual(button.frame.maxX, app.frame.maxX, title)
            }
            app.terminate()
        }
    }
}
