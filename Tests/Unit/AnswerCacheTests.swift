import SwiftData
import XCTest
@testable import ForeignLanguageLearner

private actor PreciseService: ContextAnalysisServing {
    private(set) var usual = 0, precise = 0
    private var error: ContextAnalysisError?
    func fail(_ error: ContextAnalysisError?) { self.error = error }
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        usual += 1
        if let error { throw error }
        return .init(directTranslation: "в разорванной стороне", contextExplanation: "rwany — rwać — рваный")
    }
    func analyzePrecisely(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        precise += 1
        if let error { throw error }
        return .init(directTranslation: "сорванный в далёком краю", contextExplanation: "rwany — rwać — срывать")
    }
}

@MainActor final class AnswerCacheTests: XCTestCase {
    private var container: ModelContainer!
    private var context: ModelContext { container.mainContext }
    private var item: LearningItem!
    private let consent = ContextAnalysisSettings.isCloudAnalysisEnabled()

    override func setUp() async throws {
        container = try ModelContainer(for: Schema(ProfileSession.schema), configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        item = LearningItem(id: UUID(), title: "Alicja", mediaKind: "audio", mediaFilename: "a.m4a", transcriptFilename: "a.srt", duration: 10, segments: [])
        container.mainContext.insert(item)
        ContextAnalysisSettings.setCloudAnalysisEnabled(true)
    }

    override func tearDown() async throws { ContextAnalysisSettings.setCloudAnalysisEnabled(consent) }

    private var preview: SelectionTranslationPreview {
        let sentence = "Niech leży niczym suchy kwiat w odległej rwany stronie."
        return .init(selectedText: "rwany", sourceLanguageCode: "pl",
                     context: .init(text: sentence, selection: (sentence as NSString).range(of: "rwany")),
                     sourceItemID: item.id, sourceTitle: item.title, audioRange: nil)
    }

    private func wait(_ condition: @MainActor () throws -> Bool) async throws {
        for _ in 0..<200 {
            if try condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Nothing happened in two seconds")
    }

    private func opened(_ service: PreciseService) async throws -> SelectionTranslationCoordinator {
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.start(service: service, context: context)
        try await wait { coordinator.status == .ready }
        return coordinator
    }

    /// The precise answer costs many requests: it takes the place of the usual one, in the dictionary too, and is asked for once.
    func testAPreciseTranslationReplacesTheUsualOneAndIsKept() async throws {
        let service = PreciseService()
        let earlier = SelectionTranslationCoordinator(preview: preview)
        earlier.saveToDictionary(context: context, service: service)
        try await wait { earlier.status == .ready }
        let coordinator = try await opened(service)
        XCTAssertFalse(coordinator.isPrecise)
        coordinator.translatePrecisely(service: service, context: context)
        coordinator.translatePrecisely(service: service, context: context)
        XCTAssertEqual(coordinator.selectedTranslation, "в разорванной стороне", "the usual one stays until the precise one comes")
        try await wait { coordinator.isPrecise }
        XCTAssertEqual(coordinator.selectedTranslation, "сорванный в далёком краю")
        XCTAssertEqual(try context.fetch(FetchDescriptor<DictionaryEntry>()).map(\.translationText), ["сорванный в далёком краю"])
        let again = try await opened(service)
        XCTAssertTrue(again.isPrecise)
        XCTAssertEqual(again.selectedTranslation, "сорванный в далёком краю")
        again.translatePrecisely(service: service, context: context)
        let entry = try XCTUnwrap(context.fetch(FetchDescriptor<DictionaryEntry>()).first)
        ContextualTranslationCoordinator().translateContext(for: entry, context: context, service: service, fresh: true)
        XCTAssertEqual(entry.contextSelectedTranslationText, "сорванный в далёком краю", "Refresh does not put the usual one back")
        let calls = await (service.usual, service.precise)
        XCTAssertEqual(calls.0, 1)
        XCTAssertEqual(calls.1, 1)
    }

    func testAFailedPreciseTranslationLeavesTheUsualOne() async throws {
        let service = PreciseService(), coordinator = try await opened(service)
        await service.fail(.monthlyLimitReached)
        coordinator.translatePrecisely(service: service, context: context)
        try await wait { coordinator.preciseStatus == .failed(.monthlyLimitReached) }
        XCTAssertEqual(coordinator.status, .ready)
        XCTAssertEqual(coordinator.selectedTranslation, "в разорванной стороне")
        XCTAssertFalse(coordinator.isPrecise)
    }

    func testAnAnswerIsAskedForAgainAfterAMonth() async throws {
        let service = PreciseService()
        _ = try await opened(service)
        let answer = try XCTUnwrap(context.fetch(FetchDescriptor<SelectionAnswer>()).first)
        answer.createdAt = .now.addingTimeInterval(-29 * 86_400)
        _ = try await opened(service)
        var calls = await service.usual
        XCTAssertEqual(calls, 1)
        answer.createdAt = .now.addingTimeInterval(-31 * 86_400)
        _ = try await opened(service)
        calls = await service.usual
        XCTAssertEqual(calls, 2)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<SelectionAnswer>()), 1)
    }

    func testOnlyExpiredAnswersAreDeleted() throws {
        for (text, days) in [("Stare.", 31.0), ("Nowe.", 1)] {
            let translation = SentenceTranslation(text: text, sourceLanguage: "pl", targetLanguage: "ru", translation: "x")
            translation.createdAt = .now.addingTimeInterval(-days * 86_400)
            context.insert(translation)
            context.insert(BookSentenceTranslation(itemID: item.id, scope: "a", documentDigest: "d",
                                                   range: NSRange(location: Int(days), length: 5), translationKey: translation.key))
        }
        try context.save()
        try AnswerCache.removeExpired(in: context)
        XCTAssertEqual(try context.fetch(FetchDescriptor<SentenceTranslation>()).map(\.sourceText), ["Nowe."])
        XCTAssertEqual(try context.fetch(FetchDescriptor<BookSentenceTranslation>()).map(\.location), [1])
    }

    func testListeningChoicesAreKept() throws {
        let input = ListeningInput(phrase: "Kot śpi.", dictionaryTranslation: "Кот спит.", sourceLanguage: "pl", targetLanguage: "ru")
        XCTAssertNil(ListeningAnswer.find(input, in: context))
        let choices = ListeningChoices(correct: "Кот спит.", distractors: ["а", "б", "в", "г"])
        ListeningAnswer.keep(choices, for: input, in: context)
        ListeningAnswer.keep(choices, for: input, in: context)
        XCTAssertEqual(ListeningAnswer.find(input, in: context), choices)
        XCTAssertNil(ListeningAnswer.find(.init(phrase: "Kot śpi.", dictionaryTranslation: "Котик спит.", sourceLanguage: "pl", targetLanguage: "ru"), in: context))
        try XCTUnwrap(context.fetch(FetchDescriptor<ListeningAnswer>()).first).createdAt = .now.addingTimeInterval(-31 * 86_400)
        XCTAssertNil(ListeningAnswer.find(input, in: context))
    }

    func testAnExplanationOfAWordIsKeptForAMonth() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = WordExplanationCache(directory: directory)
        let value = WordExplanation(definition: "Значение", meaningInContext: "Здесь", examples: [.init(phrase: "Kot", translation: "Кот")])
        for index in 0..<250 { try await cache.store(value, for: "key\(index)") }
        let first = await cache.value(for: "key0")
        XCTAssertEqual(first, value, "looking up other words does not push an answer out")
        let later = await cache.value(for: "key0", now: .now.addingTimeInterval(31 * 86_400))
        XCTAssertNil(later)
    }

    /// Reset: nothing kept is used again, and a phrase of the dictionary shows its translation until it is opened and gets a new one.
    func testAResetMakesSavedPhrasesAskAgainWhenTheyAreOpened() async throws {
        let service = PreciseService()
        let saved = SelectionTranslationCoordinator(preview: preview)
        saved.saveToDictionary(context: context, service: service)
        try await wait { saved.status == .ready }
        let entry = try XCTUnwrap(context.fetch(FetchDescriptor<DictionaryEntry>()).first)
        entry.translationText = "старый перевод"
        let own = DictionaryEntry(text: "kot", item: item, segmentIndex: nil)
        own.translationText = "кот"; own.translationOrigin = .manual; own.translationStatus = .ready
        context.insert(own)
        let words = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try Data("[]".utf8).write(to: words)
        let generation = AnswerCache.generation

        try AnswerCache.reset(in: context, words: words)
        XCTAssertFalse(FileManager.default.fileExists(atPath: words.path))
        XCTAssertGreaterThan(AnswerCache.generation, generation)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<SelectionAnswer>()), 0)
        XCTAssertEqual(entry.translationText, "старый перевод")
        XCTAssertTrue(entry.needsFreshTranslation)
        XCTAssertFalse(own.needsFreshTranslation)

        let page = ContextualTranslationCoordinator()
        await service.fail(.networkUnavailable)
        page.refreshIfNeeded(entry, context: context, service: service)
        try await wait { page.status == .idle }
        XCTAssertEqual(entry.translationText, "старый перевод", "without a connection the phrase keeps what it has and says nothing")
        XCTAssertTrue(entry.needsFreshTranslation)

        await service.fail(nil)
        page.refreshIfNeeded(entry, context: context, service: service)
        try await wait { !entry.needsFreshTranslation }
        XCTAssertEqual(entry.translationText, "в разорванной стороне")
        let calls = await service.usual
        page.refreshIfNeeded(entry, context: context, service: service)
        page.translateContext(for: entry, context: context, service: service)
        let same = await service.usual
        XCTAssertEqual(calls, same, "the answer is kept again")
        page.translateContext(for: entry, context: context, service: service, fresh: true)
        try await wait { page.status == .idle }
        let refreshed = await service.usual
        XCTAssertEqual(refreshed, calls + 1, "Refresh asks the model")
    }
}
