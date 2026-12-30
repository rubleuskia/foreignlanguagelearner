import SwiftData
import XCTest
@testable import ForeignLanguageLearner

private actor CountingAnalysisService: ContextAnalysisServing {
    private(set) var calls = 0
    let error: ContextAnalysisError?
    init(error: ContextAnalysisError? = nil) { self.error = error }
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        calls += 1
        if let error { throw error }
        return .init(directTranslation: "молния", contextExplanation: "zamek — zamek — молния")
    }
}

@MainActor
final class SelectionDictionarySaveTests: XCTestCase {
    private func fixture() throws -> (ModelContainer, LearningItem, SelectionTranslationPreview) {
        let container = try ModelContainer(for: Schema(ProfileSession.schema),
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let item = LearningItem(id: UUID(), title: "Story", mediaKind: "audio",
                                mediaFilename: "track.m4a", transcriptFilename: "story.srt",
                                duration: 100, segments: [])
        container.mainContext.insert(item)
        try container.mainContext.save()
        let source = "Zepsuł się zamek w kurtce."
        var preview = SelectionTranslationPreview(
            selectedText: "zamek", sourceLanguageCode: "pl",
            context: .init(text: source, selection: (source as NSString).range(of: "zamek")),
            sourceItemID: item.id, sourceTitle: item.title, audioRange: 3...5,
            sourceTrackID: "track-2", segmentIndex: 4
        )
        preview.phraseAudioRange = 1...8
        return (container, item, preview)
    }

    private func waitUntilFinished(_ coordinator: SelectionTranslationCoordinator) async throws {
        for _ in 0..<100 {
            if coordinator.currentRequest() == nil { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Analysis did not finish")
    }

    func testSaveStoresPhraseAtOnceAndContextualResultFillsItOnce() async throws {
        let (container, _, preview) = try fixture()
        let context = container.mainContext
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        let service = CountingAnalysisService()
        coordinator.saveToDictionary(context: context, service: service)
        coordinator.saveToDictionary(context: context, service: service)
        let saved = try context.fetch(FetchDescriptor<DictionaryEntry>())
        XCTAssertEqual(saved.count, 1, "Saving must not wait for translation")
        XCTAssertNil(saved.first?.translationText)
        XCTAssertEqual(saved.first?.translationStatus, .pending)
        XCTAssertEqual(saved.first?.contextText, preview.context?.text)
        try await waitUntilFinished(coordinator)
        coordinator.saveToDictionary(context: context, service: service)
        let entries = try context.fetch(FetchDescriptor<DictionaryEntry>())
        XCTAssertEqual(entries.count, 1)
        let entry = try XCTUnwrap(entries.first)
        XCTAssertEqual(entry.id, coordinator.savedEntryID)
        XCTAssertEqual(entry.text, preview.selectedText)
        XCTAssertEqual(entry.translationText, "молния")
        XCTAssertEqual(entry.translationOrigin, .openAI)
        XCTAssertEqual(entry.translationStatus, .ready)
        XCTAssertEqual(entry.contextSelectedTranslationText, entry.translationText)
        XCTAssertEqual(entry.contextTranslationText, "zamek — zamek — молния")
        XCTAssertEqual(entry.sourceTrackID, "track-2")
        XCTAssertEqual(entry.audioStart, 3)
        XCTAssertEqual(entry.audioEnd, 5)
        XCTAssertEqual(entry.phraseAudioStart, 1)
        XCTAssertEqual(entry.phraseAudioEnd, 8)
        XCTAssertEqual(entry.segmentIndex, 4)
        XCTAssertEqual(entry.contextText, preview.context?.text)
        XCTAssertEqual(entry.localSourceItemID, preview.sourceItemID)
        let calls = await service.calls
        XCTAssertEqual(calls, 1)
        let exported = try DictionaryTransferService.export(entries: entries, includeContext: true)
        XCTAssertEqual(try DictionaryTransferService.decode(exported.data).entries.first?.translation.origin, "openAI")
    }

    func testPreviewCanBeClosedAndReopenedForSavingWithoutAnotherRequest() async throws {
        let (container, _, preview) = try fixture()
        let cache = SelectionTranslationCache()
        let coordinator = cache.coordinator(for: preview)
        let service = CountingAnalysisService()
        coordinator.start(service: service)
        XCTAssertTrue(cache.coordinator(for: preview) === coordinator,
                      "Sheet reevaluation must retain an in-flight coordinator")
        try await waitUntilFinished(coordinator)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<DictionaryEntry>()), 0)
        coordinator.dismiss()
        let reopened = cache.coordinator(for: preview)
        XCTAssertTrue(reopened === coordinator)
        reopened.saveToDictionary(context: container.mainContext, service: service)
        XCTAssertNotNil(reopened.savedEntryID)
        let calls = await service.calls
        XCTAssertEqual(calls, 1)
        let differentContext = SelectionTranslationPreview(
            selectedText: "zamek", sourceLanguageCode: "pl",
            context: .init(text: "Stary zamek.", selection: NSRange(location: 6, length: 5)),
            sourceItemID: preview.sourceItemID, sourceTitle: preview.sourceTitle, audioRange: nil)
        XCTAssertFalse(cache.coordinator(for: differentContext) === coordinator)
    }

    /// The same word in the same sentence costs one request: after another word, and after the book was closed and opened.
    func testAnAnswerIsKeptForTheNextTimeTheSelectionIsOpened() async throws {
        let (container, _, preview) = try fixture()
        let context = container.mainContext, service = CountingAnalysisService()
        func open(_ preview: SelectionTranslationPreview, in cache: SelectionTranslationCache) async throws -> SelectionTranslationCoordinator {
            let coordinator = cache.coordinator(for: preview)
            coordinator.start(service: service, context: context)
            try await waitUntilFinished(coordinator)
            return coordinator
        }
        func other(_ text: String, sentence: String) -> SelectionTranslationPreview {
            SelectionTranslationPreview(selectedText: text, sourceLanguageCode: "pl",
                context: .init(text: sentence, selection: (sentence as NSString).range(of: text)),
                sourceItemID: preview.sourceItemID, sourceTitle: preview.sourceTitle, audioRange: nil)
        }
        let cache = SelectionTranslationCache()
        _ = try await open(preview, in: cache)
        _ = try await open(other("kurtce", sentence: "Zepsuł się zamek w kurtce."), in: cache)
        var calls = await service.calls
        XCTAssertEqual(calls, 2)
        for cache in [cache, SelectionTranslationCache()] {
            let again = try await open(preview, in: cache)
            XCTAssertEqual(again.status, .ready)
            XCTAssertEqual(again.selectedTranslation, "молния")
            XCTAssertEqual(again.contextExplanation, "zamek — zamek — молния")
        }
        calls = await service.calls
        XCTAssertEqual(calls, 2, "Neither another word nor a closed book costs a second request")
        _ = try await open(other("zamek", sentence: "Stary zamek stoi na wzgórzu."), in: cache)
        calls = await service.calls
        XCTAssertEqual(calls, 3, "In another sentence the word may mean something else")
    }

    /// Deleted in the dictionary while the book stayed open, the phrase is saved anew and costs no second request.
    func testAPhraseDeletedInTheDictionaryIsSavedAgain() async throws {
        let (container, _, preview) = try fixture()
        let context = container.mainContext, service = CountingAnalysisService()
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.saveToDictionary(context: context, service: service)
        try await waitUntilFinished(coordinator)
        context.delete(try XCTUnwrap(context.fetch(FetchDescriptor<DictionaryEntry>()).first))
        try context.save()
        coordinator.saveToDictionary(context: context, service: service)
        XCTAssertEqual(try context.fetch(FetchDescriptor<DictionaryEntry>()).map(\.translationText), ["молния"])
        let calls = await service.calls
        XCTAssertEqual(calls, 1)
    }

    /// An answer saved with a phrase that is in the dictionary without a translation asks for one; a translation of the learner stays.
    func testASavedPhraseWithoutATranslationIsFilled() async throws {
        let (container, item, preview) = try fixture()
        let context = container.mainContext, service = CountingAnalysisService()
        let entry = DictionaryEntry(text: "zamek", item: item, segmentIndex: nil)
        context.insert(entry); try context.save()
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.fill(entry, context: context, service: service)
        try await waitUntilFinished(coordinator)
        XCTAssertEqual(entry.translationText, "молния")
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<DictionaryEntry>()), 1)
        entry.translationText = "застёжка"; entry.translationOrigin = .manual
        coordinator.fill(entry, context: context, service: service)
        XCTAssertEqual(entry.translationText, "застёжка")
    }

    func testAPhraseIsFoundWithoutThePunctuationAtItsEdges() throws {
        let (container, item, _) = try fixture()
        let context = container.mainContext
        let sentence = DictionaryEntry(text: "Zepsuł się zamek, niestety.", item: item, segmentIndex: nil)
        context.insert(sentence); try context.save()
        func find(_ text: String, _ language: String = "pl") -> UUID? { DictionaryEntry.find(text, language: language, in: context)?.id }
        for text in ["Zepsuł się zamek, niestety", "„Zepsuł  się\nzamek, niestety.”", " Zepsuł się zamek, niestety…"] {
            XCTAssertEqual(find(text), sentence.id, text)
        }
        XCTAssertNil(find("Zepsuł się zamek niestety"), "Punctuation inside is a part of the phrase")
        XCTAssertNil(find("zamek"), "A word of the sentence is another phrase")
        XCTAssertNil(find("Zepsuł się zamek, niestety.", "en"))
        XCTAssertEqual(DictionaryEntry.identity("…"), "…")
    }

    func testTheSameQuestionKeepsItsLatestAnswer() throws {
        let (container, item, _) = try fixture()
        let entry = DictionaryEntry(text: "zamek", item: item, segmentIndex: nil)
        container.mainContext.insert(entry)
        entry.keep(.init(question: "Grammar", answer: "old", sentence: "Zamek."))
        entry.keep(.init(question: "Grammar", answer: "elsewhere", sentence: "Stary zamek."))
        entry.keep(.init(question: "Grammar", answer: "new", sentence: "Zamek."))
        XCTAssertEqual(entry.questions.map(\.answer), ["elsewhere", "new"])
        XCTAssertNil(entry.userNote, "The note is the learner's own")
    }

    func testUnconfiguredTranslationStillSavesWithoutAnyErrorAlert() async throws {
        let (container, _, preview) = try fixture()
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.saveToDictionary(context: container.mainContext,
                                     service: CountingAnalysisService(error: .missingConfiguration))
        XCTAssertNotNil(coordinator.savedEntryID)
        try await waitUntilFinished(coordinator)
        XCTAssertEqual(coordinator.failureCode, .missingConfiguration)
        XCTAssertEqual(coordinator.status, .failed(ContextAnalysisError.missingConfiguration.userMessage))
        XCTAssertNil(coordinator.errorMessage, "Translation failures are shown inline, not as a second alert")
        let entry = try XCTUnwrap(container.mainContext.fetch(FetchDescriptor<DictionaryEntry>()).first)
        XCTAssertEqual(entry.text, preview.selectedText)
        XCTAssertNil(entry.translationText)
        XCTAssertEqual(entry.contextText, preview.context?.text)
    }

    func testLateResultFillsSavedEntryAfterSheetCloses() throws {
        let (container, _, preview) = try fixture()
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.saveToDictionary(context: container.mainContext, service: CountingAnalysisService())
        let pending = try XCTUnwrap(coordinator.currentRequest())
        coordinator.dismiss()
        XCTAssertNotNil(coordinator.currentRequest(), "A request that fills a saved entry survives closing the sheet")
        coordinator.acceptResult(token: pending.token, previewID: preview.id,
                                 result: .init(directTranslation: "late", contextExplanation: "late"))
        let entry = try XCTUnwrap(container.mainContext.fetch(FetchDescriptor<DictionaryEntry>()).first)
        XCTAssertEqual(entry.translationText, "late")
    }

    func testUnsavedRequestIsAbandonedOnDismiss() throws {
        let (container, _, preview) = try fixture()
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.start(service: CountingAnalysisService())
        let pending = try XCTUnwrap(coordinator.currentRequest())
        coordinator.dismiss()
        coordinator.acceptResult(token: pending.token, previewID: preview.id,
                                 result: .init(directTranslation: "late", contextExplanation: "late"))
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<DictionaryEntry>()), 0)
        XCTAssertNil(coordinator.selectedTranslation)
    }

    func testUndoRemovesSavedEntryAndIgnoresLateResult() throws {
        let (container, _, preview) = try fixture()
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.saveToDictionary(context: container.mainContext, service: CountingAnalysisService())
        let pending = try XCTUnwrap(coordinator.currentRequest())
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<DictionaryEntry>()), 1)
        coordinator.undoSave()
        XCTAssertNil(coordinator.savedEntryID)
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<DictionaryEntry>()), 0)
        coordinator.acceptResult(token: pending.token, previewID: preview.id,
                                 result: .init(directTranslation: "late", contextExplanation: "late"))
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<DictionaryEntry>()), 0)
        coordinator.saveToDictionary(context: container.mainContext, service: CountingAnalysisService())
        let entry = try XCTUnwrap(container.mainContext.fetch(FetchDescriptor<DictionaryEntry>()).first)
        XCTAssertEqual(entry.translationText, "late", "Saving again reuses the finished result")
    }

    func testFunctionWordOnlyResultCanBeSavedWithoutBreakdown() throws {
        let (container, item, _) = try fixture()
        let preview = SelectionTranslationPreview(
            selectedText: "ale i", sourceLanguageCode: "pl",
            context: .init(text: "ale i", selection: NSRange(location: 0, length: 5)),
            sourceItemID: item.id, sourceTitle: item.title, audioRange: nil)
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        coordinator.saveToDictionary(context: container.mainContext, service: CountingAnalysisService())
        let pending = try XCTUnwrap(coordinator.currentRequest())
        coordinator.acceptResult(token: pending.token, previewID: preview.id,
                                 result: .init(directTranslation: "но и", contextExplanation: ""))
        XCTAssertEqual(coordinator.status, .ready)
        XCTAssertNotNil(coordinator.savedEntryID)
        let entry = try XCTUnwrap(container.mainContext.fetch(FetchDescriptor<DictionaryEntry>()).first)
        XCTAssertEqual(entry.translationText, "но и")
        XCTAssertEqual(entry.contextTranslationText, "")
    }

    func testAppDeclaresBackgroundAudio() {
        XCTAssertTrue((Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String] ?? []).contains("audio"))
    }
}

final class DiagnosticLogTests: XCTestCase {
    func testLogSurvivesReopenAndExportsBoundedMetadata() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let url = directory.appending(path: "logs.json")
        let log = DiagnosticLog(fileURL: url, maximumEntries: 2)
        await log.record(.init(event: "first", error: .timeout))
        await log.record(.init(event: "second", error: .decodingFailure, httpStatus: 200, serverCode: "INVALID_OUTPUT"))
        await log.record(.init(event: "third", error: .invalidOutput))
        let reopened = DiagnosticLog(fileURL: url)
        let data = try await reopened.export()
        let entries = try JSONDecoder().decode([DiagnosticLog.Entry].self, from: data)
        XCTAssertEqual(entries.map(\.event), ["second", "third"])
        XCTAssertEqual(entries.first?.error, .decodingFailure)
        XCTAssertEqual(entries.first?.httpStatus, 200)
        let objects = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [[String: Any]])
        let allowed = Set(["timestamp", "event", "error", "requestID", "httpStatus", "serverCode"])
        XCTAssertTrue(objects.allSatisfy { Set($0.keys).isSubset(of: allowed) })
    }

    func testUnreadableLogFromAnotherBuildIsReplacedByNewEntries() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let url = directory.appending(path: "logs.json")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data(#"[{"timestamp":0,"event":"old","error":"personalKeyRequired"}]"#.utf8).write(to: url)
        let log = DiagnosticLog(fileURL: url)
        await log.record(.init(event: "new", error: .timeout))
        let entries = try JSONDecoder().decode([DiagnosticLog.Entry].self, from: try await log.export())
        XCTAssertEqual(entries.map(\.event), ["new"])
    }
}
