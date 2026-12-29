import XCTest

final class BookRedesignFlowTests: XCTestCase {
    @MainActor func testBookDetailsContinueAndChapterNavigationPreserveSavedPosition() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--test-russian-ui", "--reset-interface-language"]
        app.launch()
        let direct = app.buttons["library.continue"]
        XCTAssertTrue(direct.waitForExistence(timeout: 10))
        capture(app, "Redesign — Library")
        direct.tap()
        let slider = app.sliders.firstMatch
        XCTAssertTrue(slider.waitForExistence(timeout: 10))
        // On a loaded machine the drag of XCUITest stops short of the middle or misses the thumb, so any place inside the chapter will do.
        let inside = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "0:(0[1-9]|1[0-9])")).firstMatch
        for _ in 0..<3 where !inside.exists {
            slider.adjust(toNormalizedSliderPosition: 0.5)
            _ = inside.waitForExistence(timeout: 2)
        }
        XCTAssertTrue(inside.exists, "The slider moves the position")
        let position = inside.label
        app.navigationBars.buttons.firstMatch.tap()
        app.staticTexts["Reading vocabulary story"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["О книге"].waitForExistence(timeout: 5))
        let resume = app.buttons["book.continue"]
        for _ in 0..<5 where !resume.isHittable { app.swipeUp() }
        XCTAssertTrue(resume.exists)
        capture(app, "Redesign — Book details")
        resume.tap()
        XCTAssertTrue(app.staticTexts[position].waitForExistence(timeout: 5), "The saved position is \(position)")
        app.navigationBars.buttons.firstMatch.tap()
        let second = app.buttons["book.chapter.two"]
        for _ in 0..<6 where !second.isHittable { app.swipeUp() }
        XCTAssertTrue(second.isHittable)
        capture(app, "Redesign — Chapters")
        second.tap()
        XCTAssertTrue(app.buttons["reader.choose-chapter"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["reader.choose-chapter"].label, "Chapter two")
    }

    @MainActor func testBundledCoverCanBeSelectedAndImportedWithoutNetwork() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--cover-import-fixture"]
        app.launch()
        app.buttons["library.upload"].tap()
        let cover = app.buttons["import.cover.cover-ornate"]
        XCTAssertTrue(cover.waitForExistence(timeout: 15))
        cover.tap()
        XCTAssertTrue(cover.isSelected)
        capture(app, "Redesign — Built-in cover gallery")
        let commit = app.buttons["import.commit"]
        for _ in 0..<8 where !commit.exists || !commit.isHittable { app.swipeUp() }
        XCTAssertTrue(commit.isHittable)
        let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "enabled == true"), object: commit)
        XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 10), .completed)
        commit.tap()
        XCTAssertTrue(app.staticTexts["Book added"].waitForExistence(timeout: 10))
        app.buttons["Done"].tap()
        let title = app.staticTexts["Cover import example"].firstMatch
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        title.tap()
        XCTAssertTrue(app.navigationBars["About book"].waitForExistence(timeout: 5))
        capture(app, "Redesign — Imported cover")
    }

    /// Audio with subtitles ends on "Book added" like every other import, not on the choice of a source.
    @MainActor func testImportOfAudioWithSubtitlesShowsTheAddedBook() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--subtitle-import-fixture"]
        app.launch()
        app.buttons["library.upload"].tap()
        app.buttons["Audio or video with SRT / VTT subtitles"].tap()
        let commit = app.buttons["Import"]
        XCTAssertTrue(commit.waitForExistence(timeout: 5))
        let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "enabled == true"), object: commit)
        XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 20), .completed)
        commit.tap()
        XCTAssertTrue(app.staticTexts["Book added"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Synchronized"].exists)
        XCTAssertTrue(app.buttons["import.open-book"].exists)
        app.buttons["Done"].tap()
        XCTAssertTrue(app.staticTexts["subtitle-import-example"].firstMatch.waitForExistence(timeout: 5))
    }

    /// IOS1-11: "Replace text" confirmed with "Replace and save" must update the book, not reset the wizard.
    @MainActor func testReplaceTextFromTheShelfAppliesAfterConfirmation() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--progressive-books-fixture", "--book-files-fixture"]
        app.launch()
        let row = app.cells.containing(.staticText, identifier: "Text example").firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.buttons["book.resources"].tap()
        app.buttons["Replace text"].tap()
        let check = app.buttons["import.check"]
        XCTAssertTrue(check.waitForExistence(timeout: 5))
        XCTAssertTrue(check.isEnabled, "The fixture stands in for the chosen TXT")
        check.tap()
        let commit = app.buttons["import.commit"]
        XCTAssertTrue(commit.waitForExistence(timeout: 10))
        let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "enabled == true"), object: commit)
        XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 10), .completed)
        // The review step ends below the fold; a tap on the button's centre must land on it.
        for _ in 0..<6 where commit.frame.maxY > app.frame.maxY - 8 { app.swipeUp() }
        commit.tap()
        let confirm = app.buttons["Replace and save"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        XCTAssertTrue(app.staticTexts["Book updated"].waitForExistence(timeout: 15),
                      "The wizard confirms the update instead of returning to step 1")
        app.buttons["Done"].tap()
        let badge = row.staticTexts.matching(NSPredicate(format: "identifier BEGINSWITH 'library.vocabulary.'")).firstMatch
        let recounted = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == 'New unique word forms: 7'"), object: badge)
        XCTAssertEqual(XCTWaiter.wait(for: [recounted], timeout: 10), .completed,
                       "The shelf counts the seven words of the replacement text, not the eleven of the old one")
        row.buttons["book.resources"].tap()
        app.buttons["Book files"].tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'transcript.txt'")).firstMatch.waitForExistence(timeout: 5),
                      "The book now has the replacement text, stored under the service's name")
    }

    /// R3-AND1-12: adding the first audio or text spoke of replacing the "entire audio track set".
    @MainActor func testTheFirstAudioOrTextOfABookIsNotCalledAReplacement() {
        continueAfterFailure = false
        for (book, action, replaces) in [("Text example", "Add audio", false), ("Audio example", "Add text", false),
                                         ("Audio example", "Replace audio", true)] {
            let app = XCUIApplication()
            app.launchArguments = ["--uitesting", "--progressive-books-fixture", "--book-files-fixture"]
            app.launch()
            app.waitForLibraryStartup()
            let row = app.cells.containing(.staticText, identifier: book).firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 10))
            row.buttons["book.resources"].tap()
            app.buttons[action].tap()
            let check = app.buttons["import.check"]
            XCTAssertTrue(check.waitForExistence(timeout: 5)); check.tap()
            let commit = app.buttons["import.commit"]
            XCTAssertTrue(commit.waitForExistence(timeout: 10))
            XCTAssertTrue(commit.wait(for: \.isEnabled, toEqual: true, timeout: 10))
            XCTAssertEqual(commit.label, "Save changes")
            let warning = app.staticTexts["Effect on this book"]
            for _ in 0..<6 where commit.frame.maxY > app.frame.maxY - 8 { app.swipeUp() }
            XCTAssertEqual(warning.exists, replaces, "\(action): the warning about a replacement")
            commit.tap()
            if replaces { XCTAssertTrue(app.buttons["Replace and save"].waitForExistence(timeout: 5)) }
            else { XCTAssertTrue(app.staticTexts["Book updated"].waitForExistence(timeout: 15), "\(action) needs no confirmation") }
            app.terminate()
        }
    }

    @MainActor func testUsedUpOwnBooksExplainTheLimitBeforeFilesAreChosen() {
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--book-limit-fixture"]
        app.launch()
        app.buttons["library.upload"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["premium.limit"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(app.navigationBars["Premium"].exists)
        capture(app, "Limits — Own books used up")
        app.buttons["premium.done"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["premium.limit"].firstMatch.waitForNonExistence(timeout: 5))
        // The page opened instead of the import screen, so the library is under it.
        XCTAssertFalse(app.buttons["import.source.text"].waitForExistence(timeout: 2))
        XCTAssertTrue(app.buttons["library.upload"].isHittable)
        app.buttons["library.add-menu"].tap()
        let add = app.buttons["Add book"]
        XCTAssertTrue(add.waitForExistence(timeout: 5)); add.tap()
        XCTAssertTrue(app.descendants(matching: .any)["premium.limit"].firstMatch.waitForExistence(timeout: 5))
    }

    @MainActor func testBuyingPremiumLiftsTheOwnBookLimit() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--premium-fixture"]
        app.launch()
        app.buttons["library.upload"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["premium.limit"].firstMatch.waitForExistence(timeout: 10))
        let yearly = app.buttons["premium.buy.yearly"]
        XCTAssertTrue(yearly.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["premium.buy.monthly"].exists)
        XCTAssertTrue(yearly.label.contains("39.99") && yearly.label.contains("3.33"), yearly.label)
        capture(app, "Premium — Plans")
        if !yearly.isHittable { app.swipeUp() }
        yearly.tap()
        XCTAssertTrue(app.descendants(matching: .any)["premium.active"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertFalse(app.descendants(matching: .any)["premium.limit"].firstMatch.exists)
        capture(app, "Premium — Active")
        app.buttons["premium.done"].tap()
        // What the learner came for goes on by itself.
        XCTAssertTrue(app.buttons["import.source.aligned"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.navigationBars["Premium"].exists)
    }

    /// Premium has ended and "Text example", the book the learner was reading, is a catalog book that came with it; the other
    /// books are the learner's own.
    @MainActor private func launchWithPremiumEnded() -> (app: XCUIApplication, row: XCUIElement, locked: XCUIElementQuery) {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--progressive-books-fixture", "--premium-fixture", "--premium-ended-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        let row = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.' AND label BEGINSWITH 'Text example'")).firstMatch
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        showRow(row, in: app)
        let locked = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.' AND label CONTAINS 'Needs Premium'"))
        XCTAssertTrue(locked.firstMatch.waitForExistence(timeout: 10), "The lock on the cover")
        return (app, row, locked)
    }

    /// Under "Continue reading" the row of a book may be below the screen, where a list has no rows.
    @MainActor private func showRow(_ row: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<5 where !row.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(row.isHittable, "No row of the book")
    }

    /// A catalog book added with Premium stays in the library when Premium ends, but closed: a lock on its cover, the Premium
    /// page instead of the reader, and the reader again after a purchase.
    @MainActor func testACatalogBookAddedWithPremiumStaysClosedUntilPremiumIsBought() {
        let (app, row, locked) = launchWithPremiumEnded()
        XCTAssertTrue(row.label.contains("Needs Premium"), row.label)
        XCTAssertEqual(locked.count, 1, "Own books have no lock")
        capture(app, "Library — A catalog book closed after Premium")
        row.tap()
        let open = app.buttons["book.continue"]
        XCTAssertTrue(open.waitForExistence(timeout: 5)); open.tap()
        let limit = app.staticTexts["premium.limit"]
        XCTAssertTrue(limit.waitForExistence(timeout: 10))
        XCTAssertEqual(limit.label, "This catalog book was added with Premium. Renew Premium to keep reading.")
        XCTAssertEqual(app.staticTexts["premium.kept"].label, "Your reading progress and words are kept.")
        XCTAssertTrue(app.buttons["premium.keep"].exists, "Two free places are left")
        XCTAssertFalse(app.buttons["Next page"].exists, "The reader is not behind the page")
        capture(app, "Premium — A catalog book closed after Premium")

        // Closing the page without Premium leads back to the page of the book.
        app.buttons["premium.done"].tap()
        XCTAssertTrue(open.wait(for: \.isHittable, toEqual: true, timeout: 10))
        XCTAssertFalse(app.buttons["Next page"].exists)

        open.tap()
        let yearly = app.buttons["premium.buy.yearly"]
        XCTAssertTrue(yearly.waitForExistence(timeout: 10))
        if !yearly.isHittable { app.swipeUp() }
        yearly.tap()
        XCTAssertTrue(app.descendants(matching: .any)["premium.active"].firstMatch.waitForExistence(timeout: 5))
        app.buttons["premium.done"].tap()
        XCTAssertTrue(app.buttons["Next page"].waitForExistence(timeout: 10), "The book opens after the purchase")
        XCTAssertTrue(app.navigationBars["Text example"].exists)

        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 5))
        showRow(row, in: app)
        XCTAssertFalse(row.label.contains("Needs Premium"), "No lock with Premium")
    }

    /// A chapter of a closed book leads to the Premium page and does not move the place where the learner stopped.
    @MainActor func testAChapterOfAClosedBookKeepsThePlace() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--chapter-end-fixture", "--premium-fixture", "--premium-ended-fixture"]
        app.launch()
        app.waitForLibraryStartup()
        let cover = app.buttons.matching(NSPredicate(format: "value == 'Needs Premium'")).firstMatch
        XCTAssertTrue(cover.waitForExistence(timeout: 10), "VoiceOver hears the lock in Continue reading")
        cover.tap()
        let second = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'book.chapter.' AND label CONTAINS 'Chapter two'")).firstMatch
        XCTAssertTrue(app.buttons["book.continue"].waitForExistence(timeout: 5))
        let place = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Chapter one ·'")).firstMatch
        XCTAssertTrue(place.waitForExistence(timeout: 5))
        let before = place.label
        for _ in 0..<5 where !(second.exists && second.isHittable) { app.swipeUp(velocity: .slow) }
        second.tap()
        XCTAssertTrue(app.staticTexts["premium.limit"].waitForExistence(timeout: 10))
        app.buttons["premium.done"].tap()
        for _ in 0..<5 where !(place.exists && place.isHittable) { app.swipeDown(velocity: .slow) }
        XCTAssertTrue(place.exists)
        XCTAssertEqual(place.label, before)
    }

    /// "Continue reading" leads to the same Premium page, and a free place that is still there keeps the book without Premium.
    @MainActor func testACatalogBookClosedAfterPremiumTakesAFreePlace() {
        let (app, row, _) = launchWithPremiumEnded()
        let resume = app.buttons["library.continue"]
        for _ in 0..<5 where !resume.isHittable { app.swipeDown() }
        resume.tap()
        let keep = app.buttons["premium.keep"]
        XCTAssertTrue(keep.waitForExistence(timeout: 10))
        XCTAssertEqual(keep.label, "Keep this book for free")
        XCTAssertFalse(app.buttons["Next page"].exists, "The reader is not behind the page")
        keep.tap()
        XCTAssertTrue(app.buttons["Next page"].waitForExistence(timeout: 10), "The book opens with its free place")
        XCTAssertFalse(app.navigationBars["Premium"].exists)
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
        showRow(row, in: app)
        XCTAssertFalse(row.label.contains("Needs Premium"), "No lock on a book with a free place")
    }

    /// LIVE-06: the page looked finished, without the limits, until the backend answered.
    @MainActor func testPremiumPageShowsThatTheLimitsAreLoading() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--premium-fixture", "--slow-premium-fixture"]
        app.launch()
        app.openSettings()
        let premium = app.buttons["settings.premium"]
        for _ in 0..<5 where !(premium.exists && premium.isHittable) { app.swipeUp() }
        premium.waitUntilStill()
        premium.tap()
        let loading = app.descendants(matching: .any)["premium.loading"].firstMatch
        XCTAssertTrue(loading.waitForExistence(timeout: 3))
        capture(app, "Premium — Loading")
        XCTAssertTrue(app.staticTexts["Catalog books"].waitForExistence(timeout: 10))
        XCTAssertFalse(loading.exists)
    }

    @MainActor func testRussianBookDetailsAndLargeTextControlsRemainReachable() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--test-russian-ui", "--reset-interface-language",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let title = app.staticTexts["Reading vocabulary story"].firstMatch
        for _ in 0..<8 where !title.exists || !title.isHittable { app.swipeUp() }
        XCTAssertTrue(title.waitForExistence(timeout: 10))
        title.tap()
        XCTAssertTrue(app.navigationBars["О книге"].waitForExistence(timeout: 5))
        let button = app.buttons["book.continue"]
        for _ in 0..<12 where !button.exists || !button.isHittable { app.swipeUp() }
        XCTAssertTrue(button.isHittable)
        capture(app, "Redesign — Russian accessibility text")
        button.tap()
        XCTAssertTrue(app.textViews["reader.transcript"].waitForExistence(timeout: 10))
    }

    @MainActor func testLandscapeReaderAndPersistentFontSize() {
        verifyLandscapeReaderAndPersistentFontSize(extraArguments: [])
    }

    @MainActor func testLegacyLandscapeReaderAndPersistentFontSize() {
        verifyLandscapeReaderAndPersistentFontSize(extraArguments: ["--legacy-reader-fixture"])
    }

    @MainActor private func verifyLandscapeReaderAndPersistentFontSize(extraArguments: [String]) {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        defer { XCUIDevice.shared.orientation = .portrait }
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture"] + extraArguments
        app.launch()
        let fromDetails = extraArguments.contains("--legacy-reader-fixture")
        if fromDetails {
            let book = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.'")).firstMatch
            XCTAssertTrue(book.waitForExistence(timeout: 5))
            book.tap()
            let resume = app.buttons["book.continue"]
            for _ in 0..<8 where !resume.exists || !resume.isHittable { app.swipeUp() }
            resume.tap()
        } else {
            app.buttons["library.continue"].tap()
        }
        let transcript = app.textViews["reader.transcript"]
        XCTAssertTrue(transcript.waitForExistence(timeout: 10))
        let font = app.buttons["reader.options"]
        func chooseFont(_ title: String) {
            font.tap()
            let action = app.buttons[title]
            XCTAssertTrue(action.waitForExistence(timeout: 5))
            action.tap()
            let dismissed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: action)
            XCTAssertEqual(XCTWaiter.wait(for: [dismissed], timeout: 5), .completed)
        }
        chooseFont("Default text size")
        chooseFont("Larger text")
        let enlarged = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", "112%"), object: font)
        XCTAssertEqual(XCTWaiter.wait(for: [enlarged], timeout: 5), .completed)
        XCTAssertEqual(font.value as? String, "112%")
        XCUIDevice.shared.orientation = .landscapeLeft
        // A simulator can ignore the turn; without this check the portrait player is measured against the landscape bound.
        let window = app.windows.firstMatch
        let turned = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in window.frame.width > window.frame.height }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [turned], timeout: 5), .completed, "The simulator did not turn to landscape")
        XCTAssertTrue(font.waitForExistence(timeout: 5))
        XCTAssertTrue(font.isHittable)
        XCTAssertTrue(app.sliders.firstMatch.isHittable)
        XCTAssertTrue(app.buttons["Play"].isHittable)
        XCTAssertGreaterThan(transcript.frame.height, 100)
        XCTAssertLessThan(app.descendants(matching: .any)["reader.player"].firstMatch.frame.height, 115)
        let landscape = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        landscape.name = "Reader — landscape and larger text"
        landscape.lifetime = .keepAlways
        add(landscape)
        XCUIDevice.shared.orientation = .portrait
        app.navigationBars.buttons.firstMatch.tap()
        app.buttons[fromDetails ? "book.continue" : "library.continue"].tap()
        XCTAssertTrue(font.waitForExistence(timeout: 5))
        XCTAssertEqual(font.value as? String, "112%")
        chooseFont("Default text size")
    }

    @MainActor private func capture(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
