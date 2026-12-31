import SwiftData
import SwiftUI
import XCTest
@testable import ForeignLanguageLearner

private actor SentenceAnalysisFixture: ContextAnalysisServing {
    /// Sentences sent alone.
    private(set) var requests: [ContextAnalysisRequest] = []
    /// Page requests, each with its sentences.
    private(set) var pages: [PageTranslationRequest] = []
    let fail: Bool
    private var failuresRemaining: Int
    /// What the backend answers to every page while it is set, and to pages of more sentences than `affordable`.
    private var refusal: ContextAnalysisError?
    private var affordable: Int?
    /// The translation of this sentence comes back empty.
    private var unusable: String?
    init(fail: Bool = false, failuresRemaining: Int = 0) { self.fail = fail; self.failuresRemaining = failuresRemaining }
    func refuse(_ error: ContextAnalysisError?, over affordable: Int? = nil) { refusal = error; self.affordable = affordable }
    func answerNothing(for sentence: String?) { unusable = sentence }
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        requests.append(request)
        if fail { throw ContextAnalysisError.networkUnavailable }
        if failuresRemaining > 0 { failuresRemaining -= 1; throw ContextAnalysisError.networkUnavailable }
        return .init(directTranslation: "Перевод: \(request.selectedText)", contextExplanation: "")
    }
    func translatePage(_ request: PageTranslationRequest) async throws -> [String] {
        pages.append(request)
        if fail { throw ContextAnalysisError.networkUnavailable }
        if failuresRemaining > 0 { failuresRemaining -= 1; throw ContextAnalysisError.networkUnavailable }
        if let refusal, request.sentences.count > affordable ?? 0 { throw refusal }
        return request.sentences.map { $0 == unusable ? "" : "Перевод: \($0)" }
    }
}

/// Deliberately ignores cancellation to exercise the late-provider-response fence.
private actor DeferredSentenceFixture: ContextAnalysisServing {
    private var pending: [CheckedContinuation<ContextualPhraseResult, Error>] = []
    private(set) var calls = 0
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        calls += 1
        return try await withCheckedThrowingContinuation { pending.append($0) }
    }
    func translatePage(_ request: PageTranslationRequest) async throws -> [String] {
        let translation = try await analyze(try ContextAnalysisRequestBuilder.build(.init(subject: .preview(UUID()), revision: 1,
            expectedSelectedText: request.sentences[0], context: .init(text: request.sentences[0], selection: NSRange(location: 0, length: request.sentences[0].utf16.count)),
            sourceLanguage: request.sourceLanguage, targetLanguage: "ru", translationOnly: true))).directTranslation
        return request.sentences.map { _ in translation }
    }
    func finish() {
        let waiting = pending; pending = []
        for value in waiting { value.resume(returning: .init(directTranslation: "Готово", contextExplanation: "")) }
    }
}

@MainActor final class BookAutoTranslationTests: XCTestCase {
    private func fixture(commitSave: @escaping (ModelContext) throws -> Void = { try $0.save() }) async throws
        -> (ModelContainer, LearningItem, ReadingVocabularyStore) {
        let container = try ModelContainer(for: LearningItem.self, DictionaryEntry.self,
            ReadVocabularyWord.self, ReadVocabularyBatch.self, UserActivityEvent.self,
            SentenceTranslation.self, BookSentenceTranslation.self, SelectionAnswer.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let item = LearningItem(id: UUID(), title: "Story", mediaKind: "audio", mediaFilename: "",
                                transcriptFilename: "story.txt", duration: 0, segments: [])
        item.sourceLanguageCode = "en"; item.readingVocabularyMigrationVersion = 1
        container.mainContext.insert(item); try container.mainContext.save()
        let vocabulary = ReadingVocabularyStore(commitSave: commitSave)
        await vocabulary.start(context: container.mainContext)
        XCTAssertTrue(vocabulary.ready)
        return (container, item, vocabulary)
    }

    private func document(_ text: String) -> TranscriptDocument {
        .init(segments: [.init(start: nil, end: nil, text: text)])
    }

    private func show(_ coordinator: BookAutoTranslationCoordinator, text: String, range: NSRange? = nil,
                      item: LearningItem, vocabulary: ReadingVocabularyStore, context: ModelContext,
                      service: any ContextAnalysisServing, scope: String = "full") {
        coordinator.pageVisible(range ?? NSRange(location: 0, length: text.utf16.count),
            document: document(text), item: item, scope: scope,
            vocabulary: vocabulary, context: context, service: service)
    }

    private func waitFor(_ predicate: @MainActor () -> Bool, line: UInt = #line) async throws {
        for _ in 0..<300 {
            if predicate() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Condition did not complete", line: line)
    }

    func testPageSnapshotTranslatesEverySentenceAndRetainsYellowUntilLeaving() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = BookAutoTranslationCoordinator(), service = SentenceAnalysisFixture()
        let text = "Cats run. Cats sleep."
        show(coordinator, text: text, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        XCTAssertFalse(coordinator.enabled)
        coordinator.setMode(.tap)
        XCTAssertFalse(coordinator.requestManualTurn())
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages, alone = await service.requests
        XCTAssertEqual(pages, [.init(sentences: ["Cats run.", "Cats sleep."], sourceLanguage: "en", targetLanguage: "ru")],
                       "The sentences of the page go in one request")
        XCTAssertEqual(alone.count, 0)
        XCTAssertEqual(coordinator.translations.map(\.translation), ["Перевод: Cats run.", "Перевод: Cats sleep."])
        XCTAssertEqual(vocabulary.forms(for: "en"), ["cats", "run", "sleep"])
        XCTAssertEqual(coordinator.retainedNewForms, ["cats", "run", "sleep"])
        XCTAssertEqual(coordinator.translations.count, 2)
        XCTAssertTrue(coordinator.requestManualTurn())
        XCTAssertFalse(item.isBookCompleted)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<DictionaryEntry>()), 0)
        coordinator.setMode(.off)
        XCTAssertEqual(coordinator.retainedNewForms.count, 3, "Toggle-off must not erase this visit's highlights")
        show(coordinator, text: text, range: NSRange(location: 0, length: 9), item: item,
             vocabulary: vocabulary, context: container.mainContext, service: service)
        XCTAssertTrue(coordinator.retainedNewForms.isEmpty)
        XCTAssertEqual(coordinator.translations.count, 2)
    }

    /// The page would go on showing the translation that the learner has just paid to replace.
    func testAPreciseTranslationOfASentenceReplacesTheOneOfThePage() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = BookAutoTranslationCoordinator(), service = SentenceAnalysisFixture()
        let text = "Cats run. Cats sleep."
        coordinator.open(itemID: item.id)
        coordinator.setMode(.tap)
        show(coordinator, text: text, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        try await waitFor { coordinator.pendingCount == 0 && coordinator.translations.count == 2 }
        let layout = coordinator.layoutRevision, first = coordinator.translations[0].range
        coordinator.replaceTranslation(at: first, with: "Кошки бегут.")
        XCTAssertEqual(coordinator.translations.map(\.translation), ["Кошки бегут.", "Перевод: Cats sleep."])
        XCTAssertEqual(coordinator.layoutRevision, layout, "a new layout would drop the selection under the open card")
        coordinator.settleLayout()
        XCTAssertEqual(coordinator.layoutRevision, layout + 1)
        coordinator.replaceTranslation(at: NSRange(location: 3, length: 2), with: "ничего")

        let reopened = BookAutoTranslationCoordinator()
        show(reopened, text: text, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        XCTAssertEqual(reopened.translations.map(\.translation), ["Кошки бегут.", "Перевод: Cats sleep."])
        let pages = await service.pages.count
        XCTAssertEqual(pages, 1)
    }

    func testTheSameSentenceIsRecognisedWithoutItsOuterMarks() {
        let sentence = "/ Niech leży niczym suchy kwiat/ w odległej rwany stronie."
        XCTAssertTrue(SentenceQuestionRequest.isWhole("Niech leży niczym suchy kwiat/ w odległej rwany stronie", of: sentence))
        XCTAssertFalse(SentenceQuestionRequest.isWhole("w odległej rwany stronie", of: sentence))
    }

    func testStrictPunctuationSplitsPolishDialogueAndPreservesUTF16Source() {
        let expected = [
            "😀 A jak on umiał podnosić ducha!...",
            "— Pracuj — mówił nieraz do Stacha — i\nwierz, bo silna wiara może zatrzymać\n\nsłońce w biegu, a nie dopiero polepszyć stosunki ludzkie.",
            "— A może mnie wysłać do uniwersytetu?",
            "— zapytał Stach.",
            "— Jestem pewien — odparł Leon — że znalazłbyś się w uniwersytecie...",
            "— Albo u wariatów — mruknął Wokulski.",
            "Co za lód w tych sercach!...", "co za chłód!...", "co za upodlenie!...",
            "«Tak?!»", "Nie…", "Koniec bez kropki"]
        let text = expected.joined(separator: " \r\n ")
        let ranges = BookSentenceRanges.ranges(in: text, cues: [NSRange(location: 0, length: text.utf16.count)])
        XCTAssertEqual(ranges.map { (text as NSString).substring(with: $0) }, expected)
        for range in ranges { XCTAssertNotNil(Range(range, in: text)) }
    }

    func testPolishAutoTranslationSendsOnlyTheSentenceContainingEachNewWord() async throws {
        let (container, item, vocabulary) = try await fixture()
        item.sourceLanguageCode = "pl"
        let sentences = ["Leon począł biegać po pokoju i trząść rękoma.",
            "— Co za lód w tych sercach!...", "co za chłód!...", "co za upodlenie!...",
            "— wołał — jeżeli nawet taki człowiek jak ty jeszcze nie ufa.",
            "Więc przypomnij sobie, coś już zrobił w tak krótkim czasie: tyle umiesz, że mógłbyś dzisiaj zdawać egzamin...",
            "— Co ja tam zrobię!...", "— westchnął Stach."]
        let text = sentences.joined(separator: "\n\n")
        let new: Set<String> = ["biegać", "upodlenie", "umiesz"]
        ReadingKnowledge.insert(try ReadingKnowledge.encode(VocabularyTokenizer.forms(in: text).subtracting(new)),
                                language: "pl", context: container.mainContext)
        try container.mainContext.save(); try vocabulary.reload(context: container.mainContext)
        let coordinator = BookAutoTranslationCoordinator(), service = SentenceAnalysisFixture()
        show(coordinator, text: text, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [[sentences[0], sentences[3], sentences[5]]])
        XCTAssertEqual(pages.map(\.sourceLanguage), ["pl"])
        XCTAssertEqual(coordinator.retainedNewForms, new)
        coordinator.setMode(.off)
    }

    func testOldParagraphAnchorIsIgnoredWithoutRemovingValidSentenceCache() async throws {
        let (container, item, vocabulary) = try await fixture()
        let text = "Cats run. Dogs sleep!"
        for source in [text, "Cats run."] {
            let cached = SentenceTranslation(text: source, sourceLanguage: "en", targetLanguage: "ru", translation: "Saved")
            container.mainContext.insert(cached)
            container.mainContext.insert(BookSentenceTranslation(itemID: item.id, scope: "full",
                documentDigest: SentenceTranslation.digest(text), range: NSRange(location: 0, length: source.utf16.count),
                translationKey: cached.key))
        }
        try container.mainContext.save()
        let coordinator = BookAutoTranslationCoordinator(), service = SentenceAnalysisFixture()
        show(coordinator, text: text, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        XCTAssertEqual(coordinator.translations.map(\.text), ["Cats run."])
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [["Dogs sleep!"]], "A sentence already translated is not sent again")
        XCTAssertEqual(coordinator.translations.map(\.text), ["Cats run.", "Dogs sleep!"])
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<SentenceTranslation>()), 3)
        coordinator.setMode(.off)
    }

    func testCacheReusesAcrossBooksButPreservesWhitespacePunctuationAndLanguages() async throws {
        let (container, item, vocabulary) = try await fixture()
        let first = BookAutoTranslationCoordinator(), service = SentenceAnalysisFixture()
        show(first, text: "Cats run.", item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        first.setMode(.tap)
        try await waitFor { first.pendingCount == 0 }
        first.close()
        let other = LearningItem(id: UUID(), title: "Other", mediaKind: "audio", mediaFilename: "",
                                 transcriptFilename: "other.txt", duration: 0, segments: [])
        other.sourceLanguageCode = "en"; other.readingVocabularyMigrationVersion = 1
        container.mainContext.insert(other); try container.mainContext.save()
        // A fresh vocabulary snapshot models reuse with a new/independently restored knowledge set.
        let fresh = ReadingVocabularyStore()
        await fresh.start(context: container.mainContext)
        for batch in try container.mainContext.fetch(FetchDescriptor<ReadVocabularyBatch>()) { container.mainContext.delete(batch) }
        try container.mainContext.save()
        try fresh.reload(context: container.mainContext)
        let cached = SentenceTranslation.key(text: "CATS RUN.", sourceLanguage: "en", targetLanguage: "ru")
        XCTAssertEqual(cached, SentenceTranslation.key(text: "Cats run.", sourceLanguage: "en", targetLanguage: "ru"))
        XCTAssertNotEqual(cached, SentenceTranslation.key(text: "Cats  run.", sourceLanguage: "en", targetLanguage: "ru"))
        XCTAssertNotEqual(cached, SentenceTranslation.key(text: "Cats run!", sourceLanguage: "en", targetLanguage: "ru"))
        XCTAssertNotEqual(cached, SentenceTranslation.key(text: "Cats run.", sourceLanguage: "pl", targetLanguage: "ru"))
        // Seed another occurrence with one new word, then reuse it in another scope.
        let second = BookAutoTranslationCoordinator()
        show(second, text: "CATS RUN.", item: other, vocabulary: fresh, context: container.mainContext, service: service)
        second.setMode(.tap)
        try await waitFor { second.pendingCount == 0 }
        let pages = await service.pages
        XCTAssertEqual(pages.count, 1)
        XCTAssertEqual(second.translations.count, 1)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<BookSentenceTranslation>()), 2)
        second.close()
        let reopened = BookAutoTranslationCoordinator()
        show(reopened, text: "Cats run.", range: NSRange(location: 0, length: 4), item: item,
             vocabulary: vocabulary, context: container.mainContext, service: service)
        XCTAssertEqual(reopened.translations.count, 1)
        XCTAssertTrue(reopened.retainedNewForms.isEmpty)
        show(reopened, text: "Changed text.", item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        XCTAssertTrue(reopened.translations.isEmpty, "Old offsets must not attach to replaced text")
        reopened.close()
    }

    func testCancellationRejectsLateResultAndUnblocksManualTurns() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = BookAutoTranslationCoordinator(), service = DeferredSentenceFixture()
        show(coordinator, text: "Cats run.", item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        for _ in 0..<100 {
            if await service.calls == 1 { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertTrue(coordinator.blocksManualTurn)
        coordinator.setMode(.off)
        XCTAssertTrue(coordinator.requestManualTurn())
        await service.finish()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertTrue(coordinator.translations.isEmpty)
        XCTAssertTrue(vocabulary.forms(for: "en").isEmpty)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<SentenceTranslation>()), 0)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<BookSentenceTranslation>()), 0)
    }

    func testFailureReleasesLockAndExplicitRetryUsesOriginalSentenceSet() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = BookAutoTranslationCoordinator()
        let service = SentenceAnalysisFixture(failuresRemaining: 1)
        show(coordinator, text: "Cats. Cats!", item: item, vocabulary: vocabulary, context: container.mainContext,
             service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        XCTAssertNotNil(coordinator.errorMessage)
        XCTAssertNil(coordinator.limitReached)
        XCTAssertTrue(coordinator.requestManualTurn())
        XCTAssertEqual(vocabulary.forms(for: "en"), [], "The page failed as a whole")
        XCTAssertEqual(coordinator.translations.count, 0)
        coordinator.retry()
        try await waitFor { coordinator.pendingCount == 0 }
        XCTAssertNil(coordinator.errorMessage)
        XCTAssertEqual(coordinator.translations.count, 2)
        XCTAssertEqual(vocabulary.forms(for: "en"), ["cats"])
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [["Cats.", "Cats!"], ["Cats.", "Cats!"]])
        coordinator.setMode(.off)
    }

    func testPersistenceFailureRollsBackCacheAnchorAndLearnedWordsTogether() async throws {
        let (container, item, vocabulary) = try await fixture(commitSave: { _ in throw ContextAnalysisError.persistence })
        let coordinator = BookAutoTranslationCoordinator()
        show(coordinator, text: "Cats run.", item: item, vocabulary: vocabulary, context: container.mainContext, service: SentenceAnalysisFixture())
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        XCTAssertNotNil(coordinator.errorMessage)
        XCTAssertTrue(vocabulary.forms(for: "en").isEmpty)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<SentenceTranslation>()), 0)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<BookSentenceTranslation>()), 0)
        XCTAssertEqual(try ReadingKnowledge.forms(context: container.mainContext)["en"] ?? [], [])
        coordinator.setMode(.off)
    }

    func testAudioCanAdvanceWhileOldPageRequestFinishesWithItsOriginalAnchor() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = BookAutoTranslationCoordinator(), service = DeferredSentenceFixture()
        let text = "Cats run. Dogs sleep."
        show(coordinator, text: text, range: NSRange(location: 0, length: 9), item: item,
             vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        for _ in 0..<100 {
            if await service.calls == 1 { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        // Audio does not call requestManualTurn; it announces its newly visible page.
        show(coordinator, text: text, range: NSRange(location: 10, length: 11), item: item,
             vocabulary: vocabulary, context: container.mainContext, service: service)
        await service.finish()
        for _ in 0..<100 {
            if await service.calls == 2 { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        await service.finish()
        try await waitFor { coordinator.pendingCount == 0 }
        XCTAssertEqual(coordinator.translations.map(\.range), [NSRange(location: 0, length: 9), NSRange(location: 10, length: 11)])
        XCTAssertEqual(coordinator.retainedNewForms, ["dogs", "sleep"])
        coordinator.setMode(.off)
    }

    func testCachedPreviewSavesWholeSentenceWithoutCallingService() async throws {
        let (container, item, _) = try await fixture()
        let service = SentenceAnalysisFixture()
        var preview = SelectionTranslationPreview(selectedText: "Cats run.", sourceLanguageCode: "en",
            context: .init(text: "Cats run.", selection: NSRange(location: 0, length: 9)),
            sourceItemID: item.id, sourceTitle: item.title, audioRange: nil)
        preview.cachedTranslation = "Коты бегут."
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.start(service: service)
        coordinator.saveToDictionary(context: container.mainContext, service: service)
        let entries = try container.mainContext.fetch(FetchDescriptor<DictionaryEntry>())
        XCTAssertEqual(entries.count, 1)
        XCTAssertEqual(entries.first?.text, "Cats run.")
        XCTAssertEqual(entries.first?.translationText, "Коты бегут.")
        let requests = await service.requests
        XCTAssertTrue(requests.isEmpty)
    }

    func testModeIsRememberedPerBookAndVerticalLayoutPausesIt() async throws {
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "auto-translation-\(UUID().uuidString)"))
        let itemID = UUID()
        let first = BookAutoTranslationCoordinator(defaults: defaults)
        first.open(itemID: itemID); first.setMode(.tap); first.close()
        let reopened = BookAutoTranslationCoordinator(defaults: defaults)
        reopened.open(itemID: itemID)
        XCTAssertEqual(reopened.mode, .tap)
        XCTAssertFalse(reopened.enabled, "Translation starts once a page is visible")
        let another = BookAutoTranslationCoordinator(defaults: defaults)
        another.open(itemID: UUID())
        XCTAssertEqual(another.mode, .off)
        reopened.leavePages()
        XCTAssertEqual(reopened.mode, .tap, "Vertical scrolling pauses the work; the book keeps its mode")
        XCTAssertFalse(reopened.enabled)
        reopened.close(); reopened.open(itemID: itemID)
        XCTAssertEqual(reopened.mode, .tap)
    }

    func testFullSentenceModeRetainsLongTextWithoutChangingOrdinarySelectionLimit() throws {
        let text = String(repeating: "hello ", count: 100) + "world."
        let selection = SelectionContext(text: text, selection: NSRange(location: 0, length: text.utf16.count))
        XCTAssertThrowsError(try ContextAnalysisRequestBuilder.build(.init(subject: .preview(UUID()), revision: 1,
            expectedSelectedText: text, context: selection, sourceLanguage: "en", targetLanguage: "ru")))
        let request = try ContextAnalysisRequestBuilder.build(.init(subject: .preview(UUID()), revision: 1,
            expectedSelectedText: text, context: selection, sourceLanguage: "en", targetLanguage: "ru", translationOnly: true))
        XCTAssertEqual(request.selectedText, text)
        XCTAssertEqual(try ContextAnalysisRequestBuilder.reducing(request).selectedText, text)
        XCTAssertTrue(request.wordsToExplain.isEmpty)
        try TranslationPayload(request).validate(kind: "context")
    }

    func testRepaginationKeepsVisitHighlightsAndDoesNotRetranslateSavedSentences() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = BookAutoTranslationCoordinator(), service = SentenceAnalysisFixture()
        let text = "Cats run. Dogs sleep."
        show(coordinator, text: text, range: NSRange(location: 0, length: 9), item: item,
             vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        coordinator.pageVisible(NSRange(location: 0, length: text.utf16.count), document: document(text), item: item,
            scope: "full", vocabulary: vocabulary, context: container.mainContext, service: service, newVisit: false)
        try await waitFor { coordinator.pendingCount == 0 }
        XCTAssertEqual(coordinator.retainedNewForms, ["cats", "run", "dogs", "sleep"])
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [["Cats run."], ["Dogs sleep."]])
        coordinator.setMode(.off)
    }

    func testTimedCueBreaksDoNotSplitSentencesAcrossPages() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = BookAutoTranslationCoordinator(), service = SentenceAnalysisFixture()
        let transcript = TranscriptDocument(segments: [
            .init(start: 0, end: 1, text: "The cat"),
            .init(start: 1, end: 2, text: "runs quickly.")])
        coordinator.pageVisible(transcript.ranges[0], document: transcript, item: item, scope: "track:one",
            vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [["The cat runs quickly."]])
        XCTAssertEqual(vocabulary.forms(for: "en"), ["the", "cat", "runs", "quickly"])
        coordinator.pageVisible(transcript.ranges[1], document: transcript, item: item, scope: "track:one",
            vocabulary: vocabulary, context: container.mainContext, service: service)
        XCTAssertTrue(coordinator.retainedNewForms.isEmpty)
        XCTAssertEqual(coordinator.translations.count, 1)
        let afterTurn = await service.pages
        XCTAssertEqual(afterTurn.count, 1)
        coordinator.setMode(.off)
    }

    func testExistingStoreUpgradesAndSavedAnchorsSurviveContainerReopen() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let url = directory.appending(path: "reader.store"), itemID = UUID()
        let text = "Cats run.", range = NSRange(location: 0, length: 9)
        do {
            let schema = Schema([LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self,
                                 ReadVocabularyBatch.self, UserActivityEvent.self])
            let legacy = try ModelContainer(for: schema, configurations: ModelConfiguration(schema: schema, url: url))
            let item = LearningItem(id: itemID, title: "Existing book", mediaKind: "audio", mediaFilename: "",
                                    transcriptFilename: "book.txt", duration: 0, segments: [])
            item.sourceLanguageCode = "en"; item.readingVocabularyMigrationVersion = 1
            item.readingCharacterOffset = 41
            legacy.mainContext.insert(item); try legacy.mainContext.save()
        }
        let schema = Schema([LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self,
            ReadVocabularyBatch.self, UserActivityEvent.self, SentenceTranslation.self, BookSentenceTranslation.self, SelectionAnswer.self])
        do {
            let upgraded = try ModelContainer(for: schema, configurations: ModelConfiguration(schema: schema, url: url))
            let item = try XCTUnwrap(upgraded.mainContext.fetch(FetchDescriptor<LearningItem>()).first)
            XCTAssertEqual(item.readingCharacterOffset, 41)
            let cached = SentenceTranslation(text: text, sourceLanguage: "en", targetLanguage: "ru", translation: "Коты бегут.")
            upgraded.mainContext.insert(cached)
            upgraded.mainContext.insert(BookSentenceTranslation(itemID: itemID, scope: "full",
                documentDigest: SentenceTranslation.digest(text), range: range, translationKey: cached.key))
            ReadingKnowledge.insert(try ReadingKnowledge.encode(["cats", "run"]), language: "en", context: upgraded.mainContext)
            try upgraded.mainContext.save()
        }
        let reopened = try ModelContainer(for: schema, configurations: ModelConfiguration(schema: schema, url: url))
        let item = try XCTUnwrap(reopened.mainContext.fetch(FetchDescriptor<LearningItem>()).first)
        let vocabulary = ReadingVocabularyStore()
        await vocabulary.start(context: reopened.mainContext)
        let coordinator = BookAutoTranslationCoordinator()
        show(coordinator, text: text, range: NSRange(location: 0, length: 4), item: item,
             vocabulary: vocabulary, context: reopened.mainContext, service: SentenceAnalysisFixture())
        XCTAssertFalse(coordinator.enabled)
        XCTAssertEqual(coordinator.translations.first?.translation, "Коты бегут.")
        XCTAssertEqual(coordinator.translations.first?.range, range)
        XCTAssertTrue(coordinator.retainedNewForms.isEmpty)
        XCTAssertEqual(vocabulary.forms(for: "en"), ["cats", "run"])
    }

    // MARK: One request per page

    private static let limits = PlanLimits(trialRequests: 100, premiumRequests: 5000, questionsPerDay: 30, pageSentencesPerRequest: 3,
                                           alignmentHours: 20, alignmentsPerDay: 10, storageGigabytes: 10, downloadGigabytesPerDay: 5)

    /// What `GET /v1/me` answers about the requests of the account.
    @MainActor private final class Account {
        /// The requests left by each answer in turn; the last one is repeated.
        var remaining: [Int] = []
        private(set) var asked = 0
        func answer() -> LibraryAllowance? {
            asked += 1
            let value = remaining.count > 1 ? remaining.removeFirst() : remaining.first
            return value.map { BookAutoTranslationTests.account(remaining: $0) }
        }
    }

    private static func account(remaining: Int, limit: Int = 100) -> LibraryAllowance {
        LibraryAllowance(premium: false, premiumExpiresAt: nil, modelRequests: .init(limit: limit, used: limit - remaining, remaining: remaining),
                         limits: limits)
    }

    private func coordinator(_ account: Account = Account()) -> BookAutoTranslationCoordinator {
        BookAutoTranslationCoordinator(defaults: UserDefaults(suiteName: "auto-translation-\(UUID().uuidString)")!,
                                       networkIsUnmetered: { true }, account: { account.answer() }, sentencesPerUnit: { 3 })
    }

    /// Sentences with a word of their own each, so each is new to the reader; `walks` makes them longer.
    private func sentences(_ count: Int, walks: Int = 1) -> [String] {
        (0..<count).map { index in
            let name = String(UnicodeScalar(UInt8(97 + index / 26))) + String(UnicodeScalar(UInt8(97 + index % 26)))
            return "Zebra\(name) " + Array(repeating: "walks", count: walks).joined(separator: " ") + "."
        }
    }

    func testAPageLongerThanOneRequestIsSentInSeveral() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = coordinator(), service = SentenceAnalysisFixture()
        let all = sentences(30)
        show(coordinator, text: all.joined(separator: " "), item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [Array(all.prefix(24)), Array(all.suffix(6))], "At most 24 sentences a request, in reading order")
        XCTAssertEqual(coordinator.translations.map(\.text), all, "Shown per sentence, as before")
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<SentenceTranslation>()), 30, "Cached per sentence")
        XCTAssertNil(coordinator.errorMessage)
        coordinator.setMode(.off)
    }

    func testAPageOfLongSentencesIsCutByItsTextAtAWholeNumberOfUnits() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = coordinator(), service = SentenceAnalysisFixture()
        // Nine sentences of about 280 UTF-16 units: seven fit 2000 units, six cost the same two units.
        let all = sentences(9, walks: 45)
        XCTAssertTrue(all.allSatisfy { (270...290).contains($0.utf16.count) }, "\(all[0].utf16.count)")
        show(coordinator, text: all.joined(separator: " "), item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [Array(all.prefix(6)), Array(all.suffix(3))])
        XCTAssertTrue(pages.allSatisfy { PageTranslationRequest.fits($0.sentences) })
        XCTAssertEqual(coordinator.translations.count, 9)
        coordinator.setMode(.off)
    }

    func testOnlyTheSentencesWithoutATranslationAreSentAndEachIsSentOnce() async throws {
        let (container, item, vocabulary) = try await fixture()
        // Translated earlier, by a tap or in another book: on the device, without a place in this book.
        container.mainContext.insert(SentenceTranslation(text: "Dogs sleep.", sourceLanguage: "en", targetLanguage: "ru", translation: "Собаки спят."))
        try container.mainContext.save()
        let coordinator = coordinator(), service = SentenceAnalysisFixture()
        let text = "Cats run. Dogs sleep. Birds sing. Cats run."
        show(coordinator, text: text, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [["Cats run.", "Birds sing."]])
        XCTAssertEqual(coordinator.translations.map(\.translation),
                       ["Перевод: Cats run.", "Собаки спят.", "Перевод: Birds sing.", "Перевод: Cats run."])
        XCTAssertEqual(vocabulary.forms(for: "en"), ["cats", "run", "dogs", "sleep", "birds", "sing"])
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<SentenceTranslation>()), 3)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<BookSentenceTranslation>()), 4)
        coordinator.setMode(.off)
    }

    func testASentenceTooLongForAPageIsRefusedAsBeforeAndTheOthersAreTranslated() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = coordinator(), service = SentenceAnalysisFixture()
        let long = (0..<300).map { "long\(String(UnicodeScalar(UInt8(97 + $0 % 26))))" }.joined(separator: " ") + "."
        XCTAssertGreaterThan(long.utf16.count, ContextAnalysisLimits.maximumSentenceUTF16)
        show(coordinator, text: "Cats run. \(long) Dogs sleep.", item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages, alone = await service.requests
        XCTAssertEqual(pages.map(\.sentences), [["Cats run.", "Dogs sleep."]])
        XCTAssertEqual(alone.count, 0, "It is refused on the device")
        XCTAssertEqual(coordinator.errorMessage, "This sentence is too long for automatic translation.")
        XCTAssertEqual(coordinator.translations.map(\.text), ["Cats run.", "Dogs sleep."])
        coordinator.setMode(.off)
    }

    func testAnUnusableTranslationFailsItsSentenceOnly() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = coordinator(), service = SentenceAnalysisFixture()
        await service.answerNothing(for: "Dogs sleep.")
        show(coordinator, text: "Cats run. Dogs sleep.", item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        XCTAssertEqual(coordinator.translations.map(\.text), ["Cats run."])
        XCTAssertEqual(coordinator.errorMessage, ContextAnalysisError.invalidOutput.userMessage)
        await service.answerNothing(for: nil)
        coordinator.retry()
        try await waitFor { coordinator.pendingCount == 0 }
        let pages = await service.pages
        XCTAssertEqual(pages.map(\.sentences), [["Cats run.", "Dogs sleep."], ["Dogs sleep."]])
        XCTAssertEqual(coordinator.translations.count, 2)
        XCTAssertNil(coordinator.errorMessage)
        coordinator.setMode(.off)
    }

    func testPagesAheadAreSentPageByPageAndLearnNothing() async throws {
        let (container, item, vocabulary) = try await fixture()
        let coordinator = coordinator(), service = SentenceAnalysisFixture()
        coordinator.setOptions(.init(onlyNewWords: true, audioFirst: true, prefetch: true))
        let text = "Cats run. Dogs sleep. Birds sing. Fish swim."
        let pages = [NSRange(location: 0, length: 9), NSRange(location: 10, length: 23), NSRange(location: 34, length: 10)]
        coordinator.pageVisible(pages[0], document: document(text), item: item, scope: "full", vocabulary: vocabulary,
                                context: container.mainContext, service: service, lookahead: Array(pages.dropFirst()))
        coordinator.setMode(.tap)
        try await waitFor { coordinator.translations.count == 4 }
        let sent = await service.pages
        XCTAssertEqual(sent.map(\.sentences), [["Cats run."], ["Dogs sleep.", "Birds sing."], ["Fish swim."]])
        XCTAssertEqual(vocabulary.forms(for: "en"), ["cats", "run"], "Only the visible page is learnt")
        // The next page is on the device already: shown and learnt without a request.
        coordinator.pageVisible(pages[1], document: document(text), item: item, scope: "full", vocabulary: vocabulary,
                                context: container.mainContext, service: service, lookahead: [pages[2]])
        try await waitFor { coordinator.pendingCount == 0 && vocabulary.forms(for: "en").count == 6 }
        let later = await service.pages
        XCTAssertEqual(later.count, 3)
        coordinator.setMode(.off)
    }

    // MARK: When the requests run out

    func testUsedUpFreeRequestsStopTheBookUntilTheAccountHasRequestsAgain() async throws {
        let (container, item, vocabulary) = try await fixture()
        let account = Account(); account.remaining = [0]
        let coordinator = coordinator(account), service = SentenceAnalysisFixture()
        coordinator.setOptions(.init(onlyNewWords: true, audioFirst: true, prefetch: true))
        await service.refuse(.trialExhausted)
        // "Fish swim." was translated ahead before the requests ran out.
        container.mainContext.insert(SentenceTranslation(text: "Fish swim.", sourceLanguage: "en", targetLanguage: "ru", translation: "Рыбы плавают."))
        try container.mainContext.save()
        let text = "Cats run. Dogs sleep. Birds sing. Fish swim."
        let pages = [NSRange(location: 0, length: 21), NSRange(location: 22, length: 22)]
        coordinator.pageVisible(pages[0], document: document(text), item: item, scope: "full", vocabulary: vocabulary,
                                context: container.mainContext, service: service, lookahead: [pages[1]])
        coordinator.setMode(.tap)
        try await waitFor { coordinator.limitReached != nil && coordinator.pendingCount == 0 && account.asked == 1 }
        XCTAssertEqual(coordinator.limitReached, .trialExhausted)
        XCTAssertNil(coordinator.errorMessage, "One line, and no \"Retry\"")
        XCTAssertTrue(coordinator.requestManualTurn(), "The page can be turned")
        var sent = await service.pages
        XCTAssertEqual(sent.map(\.sentences), [["Cats run.", "Dogs sleep."]], "Nothing is sent after the refusal, ahead neither")
        XCTAssertEqual(vocabulary.forms(for: "en"), [])

        coordinator.retry()
        coordinator.pageVisible(pages[1], document: document(text), item: item, scope: "full", vocabulary: vocabulary,
                                context: container.mainContext, service: service)
        try await waitFor { coordinator.pendingCount == 0 && coordinator.translations.count == 1 }
        sent = await service.pages
        XCTAssertEqual(sent.count, 1, "The next page asks for nothing")
        XCTAssertEqual(coordinator.translations.map(\.translation), ["Рыбы плавают."], "What is on the device is still shown")
        XCTAssertEqual(coordinator.limitReached, .trialExhausted, "“Birds sing.” has no translation")
        XCTAssertEqual(account.asked, 1, "The backend is asked once")

        // An answer that shows no requests changes nothing; Premium bought on the page of the line does.
        coordinator.accountAnswered(Self.account(remaining: 0))
        coordinator.accountAnswered(nil)
        XCTAssertEqual(coordinator.limitReached, .trialExhausted)
        await service.refuse(nil)
        coordinator.accountAnswered(Self.account(remaining: 5000, limit: 5000))
        XCTAssertNil(coordinator.limitReached)
        try await waitFor { coordinator.pendingCount == 0 && coordinator.translations.count == 2 }
        sent = await service.pages
        XCTAssertEqual(sent.map(\.sentences), [["Cats run.", "Dogs sleep."], ["Birds sing."]])
        coordinator.setMode(.off)
    }

    /// A page costs a unit for every three sentences and is admitted only whole: the few requests left pay for a shorter page.
    func testTheLastRequestsAreUsedForAShorterPage() async throws {
        let (container, item, vocabulary) = try await fixture()
        let account = Account(); account.remaining = [1, 0]
        let coordinator = coordinator(account), service = SentenceAnalysisFixture()
        await service.refuse(.monthlyLimitReached, over: 3)
        let all = sentences(7)
        show(coordinator, text: all.joined(separator: " "), item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { account.asked == 2 && coordinator.pendingCount == 0 && coordinator.limitReached != nil }
        let sent = await service.pages
        XCTAssertEqual(sent.map(\.sentences.count), [7, 3, 4], "The whole page, what one request pays for, the rest")
        XCTAssertEqual(coordinator.translations.map(\.text), Array(all.prefix(3)))
        XCTAssertEqual(coordinator.limitReached, .monthlyLimitReached)
        // The first day of the month.
        await service.refuse(nil)
        coordinator.accountAnswered(Self.account(remaining: 5000, limit: 5000))
        try await waitFor { coordinator.pendingCount == 0 && coordinator.translations.count == 7 }
        XCTAssertNil(coordinator.limitReached)
        coordinator.setMode(.off)
    }

    /// The backend says a request is left and refuses the page that request pays for: the same answer again proves nothing, and
    /// the book stays stopped instead of asking in a circle.
    func testARefusalThatTheAnswerDoesNotExplainIsNotRepeated() async throws {
        let (container, item, vocabulary) = try await fixture()
        let account = Account(); account.remaining = [1]
        let coordinator = coordinator(account), service = SentenceAnalysisFixture()
        await service.refuse(.trialExhausted)
        let all = sentences(7)
        show(coordinator, text: all.joined(separator: " "), item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { account.asked == 2 && coordinator.pendingCount == 0 && coordinator.limitReached != nil }
        try await Task.sleep(for: .milliseconds(100))
        let sent = await service.pages
        XCTAssertEqual(sent.map(\.sentences.count), [7, 3])
        XCTAssertEqual(account.asked, 2)
        XCTAssertEqual(coordinator.limitReached, .trialExhausted)
        coordinator.accountAnswered(Self.account(remaining: 1))
        XCTAssertEqual(coordinator.limitReached, .trialExhausted)
        coordinator.setMode(.off)
    }

    func testTheAttemptsOfADayStopTheBookUntilItIsOpenedAgain() async throws {
        let (container, item, vocabulary) = try await fixture()
        let account = Account(); account.remaining = [4000]
        let coordinator = coordinator(account), service = SentenceAnalysisFixture()
        await service.refuse(.dailyAttemptsReached)
        let text = "Cats run. Dogs sleep."
        show(coordinator, text: text, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.limitReached != nil && coordinator.pendingCount == 0 }
        XCTAssertEqual(coordinator.limitReached, .dailyAttemptsReached)
        XCTAssertFalse(ContextAnalysisError.dailyAttemptsReached.needsPremium, "Plain text: Premium does not lift it")
        coordinator.accountAnswered(Self.account(remaining: 4000, limit: 5000))
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertEqual(coordinator.limitReached, .dailyAttemptsReached, "The requests of the month say nothing about the day")
        XCTAssertEqual(account.asked, 0)
        var sent = await service.pages
        XCTAssertEqual(sent.count, 1)

        // The book is opened again the next day.
        coordinator.close()
        await service.refuse(nil)
        show(coordinator, text: text, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        try await waitFor { coordinator.pendingCount == 0 && coordinator.translations.count == 2 }
        XCTAssertNil(coordinator.limitReached)
        sent = await service.pages
        XCTAssertEqual(sent.count, 2)
        coordinator.setMode(.off)
    }

    func testPagesAheadStopSilently() async throws {
        let (container, item, vocabulary) = try await fixture()
        let account = Account(); account.remaining = [0]
        let coordinator = coordinator(account), service = SentenceAnalysisFixture()
        coordinator.setOptions(.init(onlyNewWords: true, audioFirst: true, prefetch: true))
        container.mainContext.insert(SentenceTranslation(text: "Cats run.", sourceLanguage: "en", targetLanguage: "ru", translation: "Коты бегут."))
        try container.mainContext.save()
        await service.refuse(.trialExhausted)
        let text = "Cats run. Dogs sleep. Birds sing."
        let pages = [NSRange(location: 0, length: 9), NSRange(location: 10, length: 11), NSRange(location: 22, length: 11)]
        coordinator.pageVisible(pages[0], document: document(text), item: item, scope: "full", vocabulary: vocabulary,
                                context: container.mainContext, service: service, lookahead: Array(pages.dropFirst()))
        coordinator.setMode(.tap)
        try await waitFor { account.asked == 1 && coordinator.pendingCount == 0 }
        XCTAssertNil(coordinator.limitReached, "The visible page lacks nothing")
        XCTAssertNil(coordinator.errorMessage)
        var sent = await service.pages
        XCTAssertEqual(sent.map(\.sentences), [["Dogs sleep."]], "The page after it is not asked for")
        // The line appears on the page that lacks its translations.
        coordinator.pageVisible(pages[1], document: document(text), item: item, scope: "full", vocabulary: vocabulary,
                                context: container.mainContext, service: service, lookahead: [pages[2]])
        try await waitFor { coordinator.limitReached == .trialExhausted && coordinator.pendingCount == 0 }
        sent = await service.pages
        XCTAssertEqual(sent.count, 1)
        coordinator.setMode(.off)
    }
}
