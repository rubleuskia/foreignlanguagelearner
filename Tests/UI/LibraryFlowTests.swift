import XCTest

final class LibraryFlowTests: XCTestCase {
    @MainActor
    func testBackupLivesInSettingsAndOpensImportPicker() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        app.waitForLibraryStartup()
        // The bar of the library has the plus only.
        XCTAssertFalse(app.buttons["library.backup"].exists)
        app.openBackup()
        let importButton = app.buttons["library.backup.import"]
        XCTAssertTrue(importButton.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["library.backup.export"].exists)
        importButton.tap()
        // The system picker's own controls are not used: see assertFileImporterPresented.
        app.assertFileImporterPresented(covering: app.tabBars.buttons["Library"])
    }

    @MainActor
    func testBackupExportIsPreparedInBackgroundAndOpensSaveSheet() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        app.waitForLibraryStartup()
        app.openBackup()
        let export = app.buttons["library.backup.export"]
        XCTAssertTrue(export.waitForExistence(timeout: 5))
        export.tap()
        // The backup is built off the main actor, then the system save sheet covers the app.
        app.assertFileImporterPresented(covering: app.tabBars.buttons["Library"])
    }

    @MainActor
    func testQuickStartAndReadyFilter() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        XCTAssertEqual(app.staticTexts["dictionary.stats.level.1"].label, "1")
        XCTAssertEqual(app.staticTexts["dictionary.stats.level.4"].label, "1")
        XCTAssertEqual(app.staticTexts["dictionary.stats.level.2"].label, "0")
        XCTAssertFalse(app.staticTexts["Translation available"].exists)
        app.dictionaryFilter(2)
        XCTAssertTrue(app.buttons["dictionary.entry.dzień dobry"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["dictionary.entry.do widzenia"].exists)
        app.dictionaryFilter(3)
        XCTAssertTrue(app.buttons["dictionary.entry.do widzenia"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["dictionary.entry.dzień dobry"].exists)
        app.dictionaryFilter(0)
        app.startRound()
        XCTAssertTrue(app.buttons["learn.preview-learn"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["learn.start"].exists)
    }

    /// The question says what the reset costs, and nothing happens before the answer.
    @MainActor
    func testSavedAnswersAreResetOnlyAfterTheQuestion() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.openSettings()
        let reset = app.buttons["settings.reset-answers"], status = app.staticTexts["settings.answers-status"]
        for _ in 0..<6 where !(reset.exists && reset.isHittable) { app.swipeUp() }
        reset.tap()
        let question = app.alerts["Reset saved answers?"]
        XCTAssertTrue(question.waitForExistence(timeout: 5))
        XCTAssertTrue(question.staticTexts.element(boundBy: 1).label.contains("dictionary"))
        let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = "Reset question"; shot.lifetime = .keepAlways; add(shot)
        question.buttons["Cancel"].tap()
        XCTAssertTrue(status.label.contains("30 days"), status.label)
        reset.tap()
        question.buttons["Reset"].tap()
        XCTAssertTrue(app.staticTexts["Saved answers were reset."].waitForExistence(timeout: 5))
    }

    @MainActor
    func testPracticeSettingsAreSeparateAndRequireExplicitSave() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.openSettings()
        XCTAssertFalse(app.textFields["settings.cooldown.level.1"].exists)
        let analysis = app.switches["settings.cloud-analysis"]
        for _ in 0..<6 where !analysis.exists { app.swipeUp() }
        XCTAssertTrue(analysis.waitForExistence(timeout: 5))
        app.tabBars.buttons["Dictionary"].tap()
        app.buttons["dictionary.repeat"].tap()
        app.buttons["practice.settings"].tap()
        let field = app.textFields["settings.cooldown.level.1"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        let original = field.value as! String
        func replace(_ text: String) {
            field.coordinate(withNormalizedOffset: CGVector(dx: 0.98, dy: 0.5)).tap()
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue,
                                  count: (field.value as? String ?? "").count) + text)
        }
        replace("25.5")
        app.navigationBars["Practice settings"].buttons.firstMatch.tap()
        app.buttons["practice.settings"].tap()
        XCTAssertEqual(field.value as? String, original, "Unsaved edits must be discarded")
        replace("25.5")
        app.buttons["settings.cooldown.save"].tap()
        XCTAssertTrue(app.staticTexts["Cooldown settings saved."].exists)
        app.navigationBars["Practice settings"].buttons.firstMatch.tap()
        app.buttons["practice.settings"].tap()
        XCTAssertEqual(field.value as? String, "25.5")
        replace(original)
        app.buttons["settings.cooldown.save"].tap()
    }

    @MainActor
    func testBothFilePickersPresentDocumentBrowser() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        app.buttons["library.upload"].tap()
        app.buttons["Audio or video with SRT / VTT subtitles"].tap()
        // Opening media first catches the competing-fileImporter regression.
        for (identifier, tab) in [("import.media", "Recents"), ("import.transcript", "Browse")] {
            let button = app.buttons[identifier]
            XCTAssertTrue(button.waitForExistence(timeout: 5))
            let ready = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: button)
            XCTAssertEqual(XCTWaiter.wait(for: [ready], timeout: 10), .completed)
            button.tap()
            XCTAssertTrue(app.buttons["Browse"].firstMatch.waitForExistence(timeout: 20),
                          "The document picker should open for \(identifier)")
            // Exercise both layouts: Recents has no "Browse View (Picker)" container.
            app.buttons[tab].firstMatch.tap()
            // Covered forms also have Cancel; only the document bar has Cancel and More.
            let documentBar = app.navigationBars.containing(.button, identifier: "Cancel")
                .containing(.button, identifier: "More").firstMatch
            XCTAssertTrue(documentBar.waitForExistence(timeout: 5))
            let cancel = documentBar.buttons["Cancel"].firstMatch
            XCTAssertTrue(cancel.waitForExistence(timeout: 5))
            cancel.tap()
            let returned = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: button)
            XCTAssertEqual(XCTWaiter.wait(for: [returned], timeout: 10), .completed)
        }
    }

    /// At the largest accessibility size the empty library shows its first action without scrolling, and the shelf
    /// filters stack instead of breaking words ("All book / s").
    @MainActor
    func testAccessibilityTextSizeKeepsEmptyLibraryActionsAndFiltersReadable() {
        continueAfterFailure = false
        let app = XCUIApplication()
        let size = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launchArguments = ["--uitesting"] + size
        app.launch()
        let open = app.buttons["library.start-tutorial"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        XCTAssertTrue(open.isHittable, "The first action must be on screen without scrolling")
        app.terminate()
        app.launchArguments = ["--uitesting", "--progressive-books-fixture"] + size
        app.launch()
        let all = app.buttons["All books"].firstMatch, inProgress = app.buttons["In progress"].firstMatch
        let read = app.buttons["Read"].firstMatch
        XCTAssertTrue(read.waitForExistence(timeout: 10))
        // Stacked and centred: one under the other, not three in a row.
        XCTAssertEqual(all.frame.midX, inProgress.frame.midX, accuracy: 2)
        XCTAssertEqual(all.frame.midX, read.frame.midX, accuracy: 2)
        XCTAssertLessThanOrEqual(all.frame.maxY, inProgress.frame.minY + 1)
        XCTAssertLessThanOrEqual(inProgress.frame.maxY, read.frame.minY + 1)
        // IOS2-06: the About book metadata stacks, so the duration is not broken into digits.
        let combined = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Combined example'")).firstMatch
        XCTAssertTrue(combined.waitForExistence(timeout: 5))
        // The section heading and its sort menu stack, so the row starts below the tab bar until the list scrolls.
        // The heading must scroll with it: pinned over the row, it took the tap on the cover and opened the sort menu.
        for _ in 0..<4 where combined.frame.minY > app.frame.height * 0.6 { app.swipeUp(velocity: .slow) }
        combined.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).tap()
        XCTAssertTrue(app.buttons["book.continue"].waitForExistence(timeout: 5))
        let language = app.staticTexts["English"].firstMatch
        XCTAssertTrue(language.waitForExistence(timeout: 5))
        let duration = app.staticTexts["0:02"].firstMatch
        XCTAssertTrue(duration.exists)
        XCTAssertLessThanOrEqual(language.frame.maxY, duration.frame.minY + 1)
        XCTAssertLessThan(duration.frame.height, language.frame.height * 1.5, "The duration stays on one line")
        // IOS2-06: the dictionary count and language stack instead of sharing a line.
        app.buttons["Dictionary"].tap()
        let count = app.staticTexts["dictionary.count"]
        XCTAssertTrue(count.waitForExistence(timeout: 5))
        let current = app.staticTexts["source-language.current"]
        XCTAssertTrue(current.exists)
        XCTAssertEqual(count.frame.minX, current.frame.minX, accuracy: 2)
        XCTAssertLessThanOrEqual(count.frame.maxY, current.frame.minY + 1)
    }

    @MainActor
    func testEmptyLibraryImportAndDictionary() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting"]
        app.launch()
        XCTAssertTrue(app.staticTexts["Your library is empty"].waitForExistence(timeout: 10))
        app.buttons["library.upload"].tap()
        XCTAssertTrue(app.staticTexts["What do you have?"].waitForExistence(timeout: 5))
        app.buttons["Audio or video with SRT / VTT subtitles"].tap()
        XCTAssertTrue(app.buttons["Choose audio or video"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Choose transcript"].exists)
        XCTAssertTrue(app.descendants(matching: .any)["import.language"].exists)
        XCTAssertTrue(app.switches["import.split"].exists)
        XCTAssertFalse(app.buttons["Import"].isEnabled)
        app.buttons["Cancel"].firstMatch.tap()
        app.navigationBars["Add book"].buttons["Cancel"].tap()
        app.buttons["Dictionary"].tap()
        XCTAssertTrue(app.staticTexts["No saved phrases"].waitForExistence(timeout: 5))
    }

    @MainActor
    func testLearningRoundHidesAnswerThenShowsOnlyRoundResults() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()

        app.buttons["Dictionary"].tap()
        app.startRound()
        XCTAssertTrue(app.staticTexts["learn.original"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["learn.check"].exists)
        app.buttons["learn.preview-learn"].tap()

        XCTAssertTrue(app.buttons["learn.translation"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["learn.original"].exists,
                       "The original must stay hidden before Check")
        XCTAssertFalse(app.buttons["learn.generate-context"].exists)
        XCTAssertFalse(app.descendants(matching: .any)["learn.context-words"].firstMatch.exists)
        app.buttons["learn.check"].tap()
        XCTAssertTrue(app.staticTexts["learn.original"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Audio unavailable on this device"].exists)
        XCTAssertTrue(app.buttons["learn.generate-context"].exists)
        app.buttons["learn.right"].tap()

        XCTAssertTrue(app.staticTexts["Round complete"].waitForExistence(timeout: 5))
        let learntOriginals = app.staticTexts.matching(identifier: "learn.completion.original")
        XCTAssertEqual(learntOriginals.count, 1,
                       "Only entries from this round belong in the completion list")
        XCTAssertFalse(learntOriginals.allElementsBoundByIndex.contains { $0.label == "do widzenia" })
        XCTAssertEqual(app.staticTexts["learn.completion.level-transition"].label, "Level 1 to 2")
    }
    @MainActor
    func testPreviewSkipLeavesWordAtSameLevelForAnotherRound() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        app.startRound()
        app.previewMenuAction("learn.preview-skip")
        XCTAssertTrue(app.staticTexts["Preview complete"].waitForExistence(timeout: 5))
        app.buttons["learn.more"].tap()
        XCTAssertTrue(app.buttons["learn.preview-more"].waitForExistence(timeout: 5))
        app.buttons["Close"].tap()
        XCTAssertEqual(app.staticTexts["dictionary.stats.level.1"].label.components(separatedBy: " ").first, "1")
    }

    @MainActor
    func testLearningSwipesAndUndo() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        app.startRound()
        app.buttons["learn.preview-learn"].tap()
        let translation = app.buttons["learn.translation"]
        translation.swipeLeft()
        XCTAssertTrue(app.buttons["learn.check"].exists)
        XCTAssertFalse(app.buttons["learn.undo"].exists)
        translation.tap()
        XCTAssertTrue(app.staticTexts["learn.original"].waitForExistence(timeout: 3))
        XCTAssertTrue(app.descendants(matching: .any)["learn.swipe-hint"].firstMatch.exists)
        translation.tap()
        XCTAssertFalse(app.staticTexts["learn.original"].exists)
        app.pauseBetweenTouches()
        translation.tap()
        app.pauseBetweenTouches()
        // Swipe left means not remembered, matching the Wrong button on the left.
        translation.swipeLeft()
        let progress = app.descendants(matching: .any)["learn.completed"].firstMatch
        XCTAssertTrue(app.buttons["learn.undo"].waitForExistence(timeout: 2))
        XCTAssertEqual(progress.value as? String, "Wrong attempts: 1")
        app.buttons["learn.undo"].tap()
        XCTAssertTrue(app.staticTexts["learn.original"].exists)
        XCTAssertEqual(progress.value as? String, "Wrong attempts: 0")
        // Swipe right means remembered, matching the Right button on the right.
        translation.swipeRight()
        app.buttons["learn.undo"].tap()
        XCTAssertTrue(app.staticTexts["learn.original"].exists)
        XCTAssertFalse(app.staticTexts["Round complete"].exists)
        translation.swipeRight()
        XCTAssertTrue(app.staticTexts["Round complete"].waitForExistence(timeout: 2))
        XCTAssertTrue(app.buttons["learn.undo"].waitForNonExistence(timeout: 4))
    }

    @MainActor
    func testBookDeletionConfirmsDictionaryPhraseLoss() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        if app.buttons["Library"].waitForExistence(timeout: 2) { app.buttons["Library"].tap() }
        let book = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'library.book.'")).firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 5))
        book.swipeLeft()
        app.buttons["Delete"].firstMatch.tap()
        let warning = app.staticTexts["Dictionary phrases from this book will also be deleted: 2."]
        XCTAssertTrue(warning.waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        XCTAssertTrue(book.waitForExistence(timeout: 2))
        book.swipeLeft()
        app.buttons["Delete"].firstMatch.tap()
        let confirm = app.buttons["library.delete.confirm"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        XCTAssertTrue(book.waitForNonExistence(timeout: 5))
        app.buttons["Dictionary"].tap()
        XCTAssertFalse(app.buttons["dictionary.entry.dzień dobry"].waitForExistence(timeout: 2))
    }

    @MainActor
    func testLearningContextTranslationReplacesSavedTranslation() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--learning-context-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        app.startRound()
        app.buttons["learn.preview-learn"].tap()
        XCTAssertTrue(app.buttons["learn.check"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["learn.context-translation"].exists)
        XCTAssertFalse(app.buttons["learn.use-context-translation"].exists)
        app.buttons["learn.check"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["learn.context-words"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertEqual(app.staticTexts["learn.context-translation"].label, "здравствуйте")
        let useTranslation = app.buttons["learn.use-context-translation"]
        app.swipeUp()
        useTranslation.tap()
        app.swipeDown()
        XCTAssertEqual(app.buttons["learn.translation"].label, "здравствуйте")
        XCTAssertFalse(useTranslation.exists)
        app.buttons["learn.close"].tap()
        app.startRound(includeResting: true)
        app.buttons["learn.preview-learn"].tap()
        XCTAssertEqual(app.buttons["learn.translation"].label, "здравствуйте")
    }

    @MainActor
    func testDictionaryStatisticsAndLearntSectionUpdateAfterDeletion() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        for (level, expected) in [(1, "1"), (2, "0"), (3, "0"), (4, "1")] {
            let count = app.staticTexts["dictionary.stats.level.\(level)"]
            XCTAssertTrue(count.waitForExistence(timeout: 5))
            XCTAssertEqual(count.label.components(separatedBy: " ").first, expected)
        }
        let learnt = app.buttons["dictionary.entry.do widzenia"]
        if !learnt.isHittable || learnt.frame.maxY > app.tabBars.firstMatch.frame.minY {
            app.swipeUp()
        }
        // Deleting hides the row at once and offers Undo before anything is removed.
        learnt.swipeLeft()
        app.buttons["Delete"].tap()
        XCTAssertTrue(learnt.waitForNonExistence(timeout: 5))
        let undo = app.buttons["dictionary.undo-delete"]
        XCTAssertTrue(undo.waitForExistence(timeout: 3))
        undo.tap()
        XCTAssertTrue(learnt.waitForExistence(timeout: 5))
        learnt.swipeLeft()
        app.buttons["Delete"].tap()
        XCTAssertTrue(undo.waitForExistence(timeout: 3))
        XCTAssertTrue(undo.waitForNonExistence(timeout: 10))
        XCTAssertTrue(app.buttons["dictionary.entry.dzień dobry"].exists)
        app.dictionaryFilter(3)
        XCTAssertTrue(app.staticTexts["No learnt phrases yet"].waitForExistence(timeout: 5))
        app.dictionaryFilter(0)
        app.swipeDown()
        XCTAssertEqual(app.staticTexts["dictionary.stats.level.4"].label.components(separatedBy: " ").first, "0")
    }

    @MainActor
    func testPreviewLevelActionsSaveAndSkipLearning() {
        continueAfterFailure = false
        let app = XCUIApplication()
        for (action, level, count) in [("learn.preview-next-level", 2, "1"), ("learn.preview-known", 4, "2")] {
            app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
            app.launch()
            app.buttons["Dictionary"].tap()
            app.startRound()
            XCTAssertTrue(app.staticTexts["learn.original"].waitForExistence(timeout: 5))
            XCTAssertFalse(app.buttons["learn.right"].exists)
            XCTAssertFalse(app.buttons["learn.check"].exists)
            if action == "learn.preview-next-level" { app.previewMenuAction(action) } else { app.buttons[action].tap() }
            XCTAssertTrue(app.staticTexts["Preview complete"].waitForExistence(timeout: 5))
            app.buttons["Close"].tap()
            XCTAssertEqual(app.staticTexts["dictionary.stats.level.\(level)"].label.components(separatedBy: " ").first, count)
            XCTAssertEqual(app.staticTexts["dictionary.stats.level.1"].label.components(separatedBy: " ").first, "0")
            app.terminate()
        }
    }

    @MainActor
    func testFamiliarPhrasesSkipPreviewAndFiltersNarrowTheList() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        app.dictionaryFilter(3)
        XCTAssertTrue(app.buttons["dictionary.entry.do widzenia"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["dictionary.entry.dzień dobry"].exists)
        app.dictionaryFilter(0)
        XCTAssertTrue(app.buttons["dictionary.entry.dzień dobry"].waitForExistence(timeout: 5))
        app.startRound(includeResting: true)
        app.previewMenuAction("learn.preview-next-level")
        XCTAssertTrue(app.staticTexts["Preview complete"].waitForExistence(timeout: 5))
        // Level 2 is no longer new: it goes straight to recall without the introduction.
        app.buttons["learn.more"].tap()
        XCTAssertTrue(app.buttons["learn.check"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["learn.original"].exists)
        XCTAssertFalse(app.buttons["learn.preview-learn"].exists)
        app.buttons["learn.check"].tap()
        XCTAssertTrue(app.staticTexts["learn.original"].exists)
        XCTAssertTrue(app.buttons["learn.right"].exists)
    }

    @MainActor
    func testWrongAnswerRoundCannotSwipeDismissAndCanResumeAfterClose() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        app.startRound()
        app.buttons["learn.preview-learn"].tap()
        app.buttons["learn.check"].tap()
        app.buttons["learn.wrong"].tap()
        app.navigationBars.firstMatch.swipeDown()
        XCTAssertTrue(app.buttons["learn.check"].exists)
        // Every answer is saved, so Close leaves at once and the round can be resumed.
        app.buttons["learn.close"].tap()
        XCTAssertTrue(app.buttons["dictionary.resume"].waitForExistence(timeout: 5))
        app.buttons["dictionary.resume"].tap()
        XCTAssertTrue(app.buttons["learn.check"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.descendants(matching: .any)["learn.completed"].firstMatch.value as? String, "Wrong attempts: 1")
        XCTAssertFalse(app.staticTexts["learn.original"].exists)
        app.buttons["learn.check"].tap()
        app.buttons["learn.right"].tap()
        XCTAssertTrue(app.staticTexts["Round complete"].waitForExistence(timeout: 5))
        app.buttons["learn.finish"].tap()
        XCTAssertFalse(app.buttons["dictionary.resume"].waitForExistence(timeout: 2))
        XCTAssertEqual(app.staticTexts["dictionary.stats.level.2"].label.components(separatedBy: " ").first, "1")
    }

    @MainActor
    func testRussianTranslationCopySharesTextRow() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture"]
        app.launch()
        app.buttons["Dictionary"].tap()
        app.buttons["dictionary.entry.dzień dobry"].tap()
        let text = app.staticTexts["dictionary.detail-translation"]
        let copy = app.buttons["dictionary.copy-translation"]
        XCTAssertTrue(text.waitForExistence(timeout: 5))
        XCTAssertTrue(copy.exists)
        XCTAssertLessThan(copy.frame.minY, text.frame.maxY)
        XCTAssertGreaterThanOrEqual(copy.frame.minX, text.frame.maxX)
        copy.tap()
        XCTAssertEqual(copy.value as? String, "Copied")
    }

}
