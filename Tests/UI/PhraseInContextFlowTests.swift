import XCTest

/// LIVE-01…03: what a person sees after the model has answered about a phrase of a book.
final class PhraseInContextFlowTests: XCTestCase {
    private let sentence = "Kot ma ważny powód: ten duży pies to jego najlepszy przyjaciel na świecie."

    /// Opens the book whose second sentence goes over two lines of a cue and over the next cue, and selects a word of it.
    @MainActor private func selectAWord(at place: CGVector = CGVector(dx: 100, dy: 13), _ arguments: String...) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reading-vocabulary-fixture", "--split-sentence-fixture",
                               "-reader.text-layout", "pages"] + arguments
        app.launch()
        XCTAssertTrue(app.buttons["library.continue"].waitForExistence(timeout: 10))
        app.buttons["library.continue"].tap()
        let page = app.readerPage(startingWith: "Pies śpi")
        XCTAssertTrue(page.waitForExistence(timeout: 10))
        page.waitUntilStill()
        page.coordinate(withNormalizedOffset: .zero).withOffset(place).tap()
        let selected = app.staticTexts["reader.selection.text"]
        XCTAssertTrue(selected.waitForExistence(timeout: 5))
        XCTAssertTrue(sentence.contains(selected.label) && selected.label != "śpi", "a word of the second sentence: \(selected.label)")
        return app
    }

    @MainActor private func attach(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name; shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor func testTheCardOpensUpwardsWithTheTranslationAndTheWholeSentence() {
        let app = selectAWord("--selection-translation-fixture")
        let explain = app.buttons["reader.selection.explain"], add = app.buttons["reader.selection.add"]
        let card = app.descendants(matching: .any)["reader.selection.dock"].firstMatch
        card.waitUntilStill()
        attach(app, "Card")
        let closed = card.frame
        explain.tap()
        let source = app.staticTexts["reader.explanation.sentence"], translation = app.staticTexts["Кот"]
        XCTAssertTrue(source.waitForExistence(timeout: 5))
        XCTAssertTrue(translation.waitForExistence(timeout: 5))
        card.waitUntilStill()
        attach(app, "Open card")
        XCTAssertEqual(source.label, sentence, "the whole sentence, in one line")
        XCTAssertLessThan(card.frame.minY, closed.minY - 60, "the card grows upwards")
        XCTAssertEqual(card.frame.maxY, closed.maxY, accuracy: 1)
        XCTAssertGreaterThan(card.frame.minY, app.navigationBars.firstMatch.frame.maxY)
        XCTAssertLessThanOrEqual(source.frame.maxY, add.frame.minY)
        explain.tap()
        XCTAssertTrue(source.waitForNonExistence(timeout: 5))
        card.waitUntilStill()
        XCTAssertEqual(card.frame.minY, closed.minY, accuracy: 40)
    }

    /// The price stands on the button; the precise translation takes the place of the usual one.
    @MainActor func testAPhraseIsTranslatedMorePrecisely() {
        let app = selectAWord("--selection-translation-fixture")
        app.buttons["reader.selection.explain"].tap()
        let precise = app.buttons["reader.explanation.precise"], translation = app.staticTexts["reader.selection.translation"]
        XCTAssertTrue(precise.waitForExistence(timeout: 5))
        XCTAssertTrue(precise.label.contains("30"), precise.label)
        XCTAssertEqual(translation.label, "Кот")
        attach(app, "More precise")
        precise.tap()
        XCTAssertTrue(app.descendants(matching: .any)["reader.explanation.is-precise"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertEqual(translation.label, "Котик")
        XCTAssertFalse(precise.exists)
        attach(app, "Precise translation")
    }

    @MainActor func testTooFewRequestsForAPreciseTranslationLeaveTheUsualOne() {
        let app = selectAWord("--selection-translation-fixture", "--precise-exhausted-fixture")
        app.buttons["reader.selection.explain"].tap()
        XCTAssertTrue(app.buttons["reader.explanation.precise"].waitForExistence(timeout: 5))
        app.buttons["reader.explanation.precise"].tap()
        let failure = app.staticTexts["reader.explanation.precise-failure"]
        XCTAssertTrue(failure.waitForExistence(timeout: 5))
        XCTAssertTrue(failure.label.contains("30"), failure.label)
        XCTAssertEqual(app.staticTexts["reader.selection.translation"].label, "Кот")
    }

    /// The words beside the selection stand in the card; a tap on one makes a phrase and closes the explanation.
    @MainActor func testAWordBesideTheSelectionExtendsIt() {
        for layout in ["pages", "vertical"] {
            let app = selectAWord("--selection-translation-fixture", "-reader.text-layout", layout)
            let word = app.staticTexts["reader.selection.text"].label
            app.buttons["reader.selection.explain"].tap()
            let source = app.staticTexts["reader.explanation.sentence"]
            XCTAssertTrue(source.waitForExistence(timeout: 5))
            let next = app.buttons["reader.selection.next-word"]
            XCTAssertTrue(next.exists)
            let phrase = "\(word) \(next.label)"
            next.tap()
            XCTAssertTrue(app.staticTexts[phrase].waitForExistence(timeout: 5), "\(phrase), \(layout)")
            XCTAssertTrue(source.waitForNonExistence(timeout: 5), "another phrase is not explained by itself")
            attach(app, "Extended, \(layout)")
            app.terminate()
        }
    }

    @MainActor func testTheTranslationIsSeenAtTheLargestTextSize() {
        let app = selectAWord(at: CGVector(dx: 60, dy: 130), "--selection-translation-fixture", "-UIPreferredContentSizeCategoryName",
                              "UICTContentSizeCategoryAccessibilityXXXL")
        let explain = app.buttons["reader.selection.explain"]
        for _ in 0..<4 where !explain.isHittable { app.swipeLeft() }
        explain.tap()
        let translation = app.staticTexts["Кот"], add = app.buttons["reader.selection.add"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        add.waitUntilStill()
        XCTAssertTrue(translation.waitForExistence(timeout: 5))
        attach(app, "Largest text")
        XCTAssertLessThanOrEqual(translation.frame.maxY, add.frame.minY)
    }

    /// "Ask" stands beside the sentence in the open card.
    @MainActor private func tapAsk(_ app: XCUIApplication) {
        let ask = app.buttons["reader.selection.ask"]
        if !ask.exists { app.buttons["reader.selection.explain"].tap() }
        XCTAssertTrue(ask.wait(for: \.isHittable, toEqual: true, timeout: 5))
        ask.waitUntilStill()
        ask.tap()
    }

    /// Asks about grammar and saves the answer with the phrase; returns the answer.
    @MainActor private func askAndSave(_ app: XCUIApplication) -> String {
        let save = app.buttons["ask.save"], chip = app.buttons["ask.chip.grammar"]
        XCTAssertTrue(chip.waitForExistence(timeout: 5))
        chip.waitUntilStill()
        chip.tap()
        let answer = app.staticTexts["ask.answer"]
        for _ in 0..<4 where !answer.waitForExistence(timeout: 1) { app.swipeUp() }
        let text = answer.label
        for _ in 0..<4 where !(save.exists && save.isHittable) { app.swipeUp() }
        XCTAssertEqual(save.label, "Add to Dictionary with answer")
        attach(app, "Answer")
        save.waitUntilStill()
        save.tap()
        XCTAssertTrue(app.buttons["Saved in Dictionary"].waitForExistence(timeout: 5))
        XCTAssertFalse(save.isEnabled)
        return text
    }

    /// The answer is saved with the word it was asked about, the card under the sheet knows it at once, and the dictionary shows
    /// the answer apart from the note and takes another question.
    @MainActor func testAnAnswerIsSavedWithTheWordAndSeenInTheDictionary() {
        let app = selectAWord("--sentence-question-fixture", "--selection-translation-fixture")
        let word = app.staticTexts["reader.selection.text"].label
        XCTAssertFalse(app.buttons["reader.selection.ask"].exists, "The closed card has no question")
        tapAsk(app)
        XCTAssertEqual(app.staticTexts["ask.sentence"].firstMatch.label, sentence)
        let plain = "Здесь глагол стоит в прошедшем времени, потому что действие уже завершилось:\n• czytał — читал"
        XCTAssertEqual(askAndSave(app), plain)
        // One text: two of them beside each other were two columns on a narrow screen.
        let footer = app.staticTexts.matching(identifier: "ask.footer")
        for _ in 0..<3 where !footer.firstMatch.exists { app.swipeDown() }
        XCTAssertEqual(footer.count, 1)
        XCTAssertEqual(footer.firstMatch.label, "Answered by the app server · 29 of 30 questions left today")
        app.buttons["Close"].tap()
        let add = app.buttons["reader.selection.add"]
        XCTAssertTrue(add.wait(for: \.label, toEqual: "In Dictionary", timeout: 5))
        XCTAssertFalse(add.isEnabled)
        XCTAssertEqual(app.staticTexts["reader.selection.translation"].label, "Кот")
        attach(app, "Card after saving")
        app.buttons["reader.selection.close"].tap()
        app.navigationBars.buttons.firstMatch.tap()
        app.selectTab("Dictionary")
        XCTAssertFalse(app.buttons["dictionary.entry.\(sentence)"].exists, "Nobody saved the sentence")
        let entry = app.buttons["dictionary.entry.\(word)"]
        XCTAssertTrue(entry.waitForExistence(timeout: 5))
        entry.tap()
        let answer = app.staticTexts["dictionary.answer"]
        for _ in 0..<6 where !(answer.exists && answer.isHittable) { app.swipeUp() }
        attach(app, "Questions and answers")
        XCTAssertEqual(answer.label, plain)
        XCTAssertEqual(app.staticTexts["dictionary.question"].label, "Grammar")
        let ask = app.buttons["dictionary.ask"]
        for _ in 0..<6 where !(ask.exists && ask.isHittable) { app.swipeDown() }
        ask.tap()
        XCTAssertEqual(app.staticTexts["ask.sentence"].firstMatch.label, sentence)
        let other = app.buttons["ask.chip.simpler"]
        XCTAssertTrue(other.waitForExistence(timeout: 5))
        other.waitUntilStill()
        other.tap()
        let save = app.buttons["ask.save"]
        for _ in 0..<5 where !(save.waitForExistence(timeout: 1) && save.isHittable && save.isEnabled) { app.swipeUp() }
        save.tap()
        XCTAssertTrue(app.buttons["Saved in Dictionary"].waitForExistence(timeout: 5))
        app.buttons["Close"].tap()
        let questions = app.staticTexts.matching(identifier: "dictionary.question")
        for _ in 0..<6 where questions.count < 2 { app.swipeUp() }
        XCTAssertEqual(questions.count, 2)
    }

    /// The first three lines of a passage used to end before the phrase.
    @MainActor func testAFoldedPassageOfACardHasItsPhrase() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--long-context-fixture"]
        app.launch()
        app.selectTab("Dictionary")
        app.startRound()
        let passage = app.staticTexts["learn.source-context"], more = app.buttons["learn.context-more"]
        XCTAssertTrue(passage.waitForExistence(timeout: 5))
        attach(app, "Folded passage")
        XCTAssertTrue(more.exists)
        XCTAssertTrue(passage.label.hasPrefix("Przy bramie") && passage.label.hasSuffix("…") && passage.label.contains("dzień dobry"), passage.label)
        for _ in 0..<3 where !more.isHittable { app.swipeUp() }
        more.waitUntilStill()
        more.tap()
        XCTAssertTrue(more.waitForNonExistence(timeout: 5))
        XCTAssertTrue(passage.label.hasPrefix("W słoneczny poranek") && passage.label.hasSuffix("z Krakowa."), passage.label)
    }

    // MARK: - Nobody is signed in, or the session has ended

    /// Opens and closes the help by the button `identifier`, which stands where "Retry" is for the other failures.
    @MainActor private func assertHelp(_ app: XCUIApplication, _ identifier: String, file: StaticString = #filePath, line: UInt = #line) {
        let help = app.buttons[identifier]
        for _ in 0..<5 where !(help.waitForExistence(timeout: 2) && help.isHittable) { app.swipeUp() }
        XCTAssertTrue(help.exists, "no help", file: file, line: line)
        attach(app, identifier)
        XCTAssertFalse(app.buttons["Retry"].exists, "another attempt cannot help", file: file, line: line)
        help.waitUntilStill()
        help.tap()
        let page = app.navigationBars["How to get translations"]
        XCTAssertTrue(page.waitForExistence(timeout: 5), file: file, line: line)
        page.buttons["Close"].tap()
        XCTAssertTrue(page.waitForNonExistence(timeout: 5), file: file, line: line)
        XCTAssertTrue(help.waitForExistence(timeout: 5), "still nobody is signed in", file: file, line: line)
    }

    @MainActor func testASignedOutLearnerIsShownHowToGetTheTranslationOfAPhrase() {
        let app = selectAWord("--signed-out-fixture")
        app.buttons["reader.selection.explain"].tap()
        assertHelp(app, "preview.translation-help")
    }

    @MainActor func testASignedOutLearnerIsShownHowToGetAnAnswer() {
        let app = selectAWord("--signed-out-fixture")
        tapAsk(app)
        XCTAssertTrue(app.staticTexts["Sign in to ask about sentences"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["account.google"].exists)
        attach(app, "Sign in to ask")
        app.buttons["sign-in.close"].tap()
        XCTAssertTrue(app.buttons["reader.selection.ask"].wait(for: \.isHittable, toEqual: true, timeout: 5))
    }

    /// The answer has been paid for: after the sheet is closed the same question shows it without asking the service again.
    @MainActor func testTheSameQuestionAskedAgainShowsTheKeptAnswer() {
        let app = selectAWord("--sentence-question-fixture")
        func ask() -> String {
            tapAsk(app)
            let chip = app.buttons["ask.chip.grammar"]
            XCTAssertTrue(chip.waitForExistence(timeout: 5))
            chip.waitUntilStill()
            chip.tap()
            let answer = app.staticTexts["ask.answer"], footer = app.staticTexts["ask.footer"].firstMatch
            for _ in 0..<4 where !answer.waitForExistence(timeout: 1) { app.swipeUp() }
            XCTAssertTrue(answer.exists)
            for _ in 0..<3 where !footer.exists { app.swipeUp() }
            return footer.label
        }
        XCTAssertTrue(ask().contains("questions left today"), "The service answered")
        app.buttons["Close"].firstMatch.tap()
        XCTAssertTrue(app.buttons["reader.selection.ask"].wait(for: \.isHittable, toEqual: true, timeout: 5))
        XCTAssertFalse(ask().contains("questions left today"), "The service was asked again")
    }

    // MARK: - The account has not agreed to send text to the model

    @MainActor func testTheFirstExplainAsksForTheConsentAndThenTranslates() {
        let app = selectAWord("--cloud-consent-fixture")
        app.buttons["reader.selection.explain"].tap()
        let question = app.alerts["Turn on contextual translation?"]
        XCTAssertTrue(question.waitForExistence(timeout: 5))
        XCTAssertTrue(question.staticTexts.containing(NSPredicate(format: "label CONTAINS 'OpenAI'")).firstMatch.exists)
        attach(app, "Consent")
        question.buttons["Turn on"].tap()
        XCTAssertTrue(app.staticTexts["reader.selection.translation"].waitForExistence(timeout: 10), "The request did not run after the consent")
    }

    @MainActor func testARefusedConsentIsNotAskedAgainUntilTheLearnerWantsIt() {
        let app = selectAWord("--cloud-consent-fixture")
        app.buttons["reader.selection.explain"].tap()
        let question = app.alerts["Turn on contextual translation?"]
        XCTAssertTrue(question.waitForExistence(timeout: 5))
        question.buttons["Not now"].tap()
        XCTAssertTrue(question.waitForNonExistence(timeout: 5))
        tapAsk(app)
        let chip = app.buttons["ask.chip.grammar"]
        XCTAssertTrue(chip.waitForExistence(timeout: 5))
        chip.waitUntilStill()
        chip.tap()
        let turnOn = app.buttons["ask.translation-help.consent"]
        for _ in 0..<5 where !(turnOn.waitForExistence(timeout: 2) && turnOn.isHittable) { app.swipeUp() }
        XCTAssertFalse(question.exists, "The question opened by itself again")
        attach(app, "Consent refused")
        turnOn.tap()
        XCTAssertTrue(question.waitForExistence(timeout: 5))
        question.buttons["Turn on"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["ask.answer"].waitForExistence(timeout: 10))
    }

    @MainActor func testASignedOutLearnerIsShownHowToGetTranslationsAfterSavingAPhrase() {
        let app = selectAWord("--signed-out-fixture")
        app.buttons["reader.selection.add"].tap()
        XCTAssertTrue(app.buttons["reader.toast.settings"].waitForExistence(timeout: 5))
        app.buttons["reader.toast.settings"].tap()
        XCTAssertTrue(app.navigationBars["How to get translations"].waitForExistence(timeout: 5))
    }

    @MainActor func testASignedOutLearnerIsShownHowToGetTheExplanationOfAWord() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--learning-context-fixture", "--signed-out-fixture"]
        app.launch()
        app.selectTab("Dictionary")
        app.startRound()
        let word = app.buttons["word-explanation.toggle.0"]
        for _ in 0..<6 where !(word.exists && word.isHittable) { app.swipeUp() }
        word.tap()
        assertHelp(app, "word-explanation.translation-help")
    }

    @MainActor func testASignedOutLearnerIsShownHowToGetTheContextOfASavedPhrase() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--learning-context-fixture", "--signed-out-fixture"]
        app.launch()
        app.selectTab("Dictionary")
        let entry = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'dictionary.entry.'")).firstMatch
        for _ in 0..<5 where !(entry.exists && entry.isHittable) { app.swipeUp() }
        entry.tap()
        let breakdown = app.buttons["dictionary.breakdown"]
        for _ in 0..<6 where !(breakdown.exists && breakdown.isHittable) { app.swipeUp() }
        breakdown.tap()
        let translate = app.buttons["dictionary.context-translate"]
        for _ in 0..<6 where !(translate.exists && translate.isHittable) { app.swipeUp() }
        XCTAssertTrue(translate.exists)
        translate.tap()
        let alert = app.alerts["Context translation failed"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        attach(app, "Saved phrase")
        alert.buttons["How to get translations"].tap()
        XCTAssertTrue(app.navigationBars["How to get translations"].waitForExistence(timeout: 5))
    }

    // MARK: - The free requests are used up

    /// The first failure opens the Premium page by itself; closed without a purchase, it leaves a button instead of "Retry".
    @MainActor func testAUsedUpTrialOffersPremiumForATranslation() {
        let app = selectAWord("--trial-exhausted-fixture", "--premium-fixture")
        app.buttons["reader.selection.explain"].tap()
        XCTAssertTrue(app.staticTexts["premium.limit"].waitForExistence(timeout: 10))
        attach(app, "Premium by itself")
        app.buttons["premium.done"].tap()
        let offer = app.buttons["preview.premium"]
        XCTAssertTrue(offer.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Retry"].exists, "another attempt cannot help")
        offer.waitUntilStill()
        attach(app, "Premium instead of Retry")
        offer.tap()
        XCTAssertTrue(app.staticTexts["premium.limit"].waitForExistence(timeout: 5))
    }

    /// Premium is offered only while the backend sells it: otherwise the message stands alone, without a page or a button
    /// that would lead to nothing to buy.
    @MainActor func testAUsedUpTrialOffersNothingWhilePremiumIsNotOnSale() {
        let app = selectAWord("--trial-exhausted-fixture", "--book-limit-fixture")
        app.buttons["reader.selection.explain"].tap()
        XCTAssertTrue(app.staticTexts["You have used all free contextual translation requests."].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["premium.limit"].waitForExistence(timeout: 3), "The Premium page does not open by itself")
        XCTAssertFalse(app.buttons["preview.premium"].exists)
        XCTAssertFalse(app.buttons["Retry"].exists, "another attempt cannot help")
        attach(app, "A used-up trial while Premium is not on sale")
    }

    @MainActor func testAUsedUpTrialOffersPremiumForAQuestion() {
        let app = selectAWord("--trial-exhausted-fixture", "--premium-fixture")
        app.buttons["reader.selection.explain"].tap()
        XCTAssertTrue(app.staticTexts["premium.limit"].waitForExistence(timeout: 10))
        app.buttons["premium.done"].tap()
        tapAsk(app)
        let chip = app.buttons["ask.chip.grammar"]
        XCTAssertTrue(chip.waitForExistence(timeout: 5))
        chip.waitUntilStill()
        chip.tap()
        let offer = app.buttons["ask.premium"]
        XCTAssertTrue(offer.waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["premium.limit"].exists, "The page has already opened by itself for the explanation")
        offer.waitUntilStill()
        XCTAssertTrue(app.staticTexts["ask.error"].isHittable, "The answer is brought into view without a swipe")
        attach(app, "A refused question in view")
        XCTAssertFalse(app.buttons["ask.retry"].exists)
    }

    /// The Premium page asks for the account again when it opens. The button that opened it stood on that answer, so the page
    /// closed and opened without end.
    @MainActor func testThePremiumPageStaysOpenOverTheExplanationOfAWord() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--learning-context-fixture", "--trial-exhausted-fixture", "--premium-fixture"]
        app.launch()
        app.selectTab("Dictionary")
        app.startRound()
        let word = app.buttons["word-explanation.toggle.0"]
        for _ in 0..<6 where !(word.exists && word.isHittable) { app.swipeUp() }
        word.tap()
        let page = app.staticTexts["premium.limit"]
        XCTAssertTrue(page.waitForExistence(timeout: 10))
        XCTAssertFalse(page.waitForNonExistence(timeout: 5), "The page stays")
        XCTAssertTrue(app.premiumPlan().isHittable)
        app.buttons["premium.done"].tap()
        XCTAssertTrue(page.waitForNonExistence(timeout: 5))
        XCTAssertFalse(page.waitForExistence(timeout: 3), "Closed by the learner, it does not come back")
        XCTAssertTrue(app.buttons["word-explanation.premium"].exists)
        attach(app, "The way to Premium stays beside the word")
    }

    /// On the page of a phrase the failure is an alert; after a purchase the request is sent again. The fixture refuses every
    /// request, so the second one shows as the same alert.
    @MainActor func testAPurchaseFromThePageOfAPhraseSendsTheRequestAgain() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--learning-ux-fixture", "--trial-exhausted-fixture", "--premium-fixture"]
        app.launch()
        app.tabBars.buttons["Dictionary"].tap()
        let phrase = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'dictionary.entry.'")).firstMatch
        XCTAssertTrue(phrase.waitForExistence(timeout: 10)); phrase.tap()
        let breakdown = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Context breakdown'")).firstMatch
        XCTAssertTrue(breakdown.waitForExistence(timeout: 5))
        for _ in 0..<4 where !breakdown.isHittable { app.swipeUp() }
        breakdown.tap()
        let translate = app.buttons["dictionary.context-translate"]
        XCTAssertTrue(translate.waitForExistence(timeout: 5))
        for _ in 0..<4 where !translate.isHittable { app.swipeUp() }
        translate.tap()
        let alert = app.alerts["Context translation failed"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        alert.buttons["Get Premium"].tap()
        let yearly = app.premiumPlan()
        XCTAssertTrue(yearly.isHittable)
        yearly.tap()
        XCTAssertTrue(app.showsActivePremium())
        app.buttons["premium.done"].tap()
        XCTAssertTrue(alert.waitForExistence(timeout: 10), "The request is sent again")
    }
}
