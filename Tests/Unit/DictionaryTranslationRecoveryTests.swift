import SwiftData
import Translation
import XCTest
@testable import ForeignLanguageLearner

/// R4-AND1-01: this device, not the file, says whether a phrase can be translated.
@MainActor final class DictionaryTranslationRecoveryTests: XCTestCase {
    private var container: ModelContainer!
    private var context: ModelContext { container.mainContext }

    override func setUp() async throws {
        container = try ModelContainer(for: LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self, ReadVocabularyBatch.self,
                                       UserActivityEvent.self, configurations: ModelConfiguration(isStoredInMemoryOnly: true))
    }

    private let all: [TranslationStatus] = [.pending, .translating, .needsDownload, .ready, .failed, .unsupported]

    @discardableResult private func add(_ text: String, _ status: TranslationStatus, source: String = "pl", translation: String? = nil) -> DictionaryEntry {
        let entry = DictionaryEntry(id: UUID(), text: text, sourceItemID: UUID(), sourceTitle: "Story", createdAt: .now, sourceLanguageCode: source,
                                    targetLanguageCode: "ru", translationText: translation, translationUpdatedAt: nil, learningLevel: 1, context: nil)
        entry.translationStatus = status
        entry.translationErrorCode = "unsupportedLanguagePair"
        context.insert(entry)
        return entry
    }

    private func document(_ entries: [DictionaryEntry]) throws -> DictionaryTransferDocument {
        try DictionaryTransferService.decode(DictionaryTransferService.export(entries: entries, includeContext: true, diagnosticEvents: []).data)
    }

    func testACopyCarriesNoTranslationStatusOfTheDeviceThatWroteIt() throws {
        let entries = all.map { add("zamek \($0.rawValue)", $0) } + [add("kot", .failed, translation: "кот")]
        let details = Dictionary(uniqueKeysWithValues: try document(entries).entries.map { ($0.text, $0.details!) })
        for entry in entries {
            XCTAssertEqual(details[entry.text]?.translationStatus, entry.hasTranslation ? .ready : .pending, entry.text)
            XCTAssertNil(details[entry.text]?.translationErrorCode ?? nil, entry.text)
        }
    }

    /// The copy of an older version or of a phone without a translator did record a status.
    func testARestoredPhraseWithoutATranslationIsTranslatedAnew() throws {
        for status in all {
            for mode in [DictionaryImportMode.restore, .merge] {
                let entry = add("zamek", .pending)
                let copy = try document([entry])
                var written = copy.entries[0]
                written.details?.translationStatus = status
                written.details?.translationErrorCode = "unsupportedLanguagePair"
                let file = DictionaryTransferDocument(format: copy.format, schemaVersion: copy.schemaVersion,
                                                      exportedAt: copy.exportedAt, entries: [written])
                if mode == .restore { entry.translationStatus = .unsupported } else { context.delete(entry); try context.save() }
                let existing = try context.fetch(FetchDescriptor<DictionaryEntry>())
                let pending = try DictionaryTransferService.apply(
                    DictionaryTransferService.preview(document: file, mode: mode, existing: existing), context: context)
                XCTAssertEqual(pending.map(\.text), ["zamek"], "\(status) \(mode)")
                XCTAssertEqual(pending.first?.translationStatus, .pending, "\(status) \(mode)")
                XCTAssertNil(pending.first?.translationErrorCode, "\(status) \(mode)")
                pending.forEach(context.delete); try context.save()
            }
        }
    }

    func testOpeningAProfileAsksThisDeviceAgain() async throws {
        let expected: [(LanguageAvailability.Status, TranslationStatus, String?)] = [
            (.installed, .pending, nil), (.supported, .needsDownload, nil), (.unsupported, .unsupported, "unsupportedLanguagePair")]
        for (answer, status, code) in expected {
            let waiting = [TranslationStatus.pending, .needsDownload, .unsupported].map { add("zamek \($0.rawValue)", $0) }
            let failed = add("pies", .failed), ready = add("kot", .ready, translation: "кот")
            let coordinator = DictionaryTranslationCoordinator(availability: { _, _ in answer })
            await coordinator.recover(context: context)
            for entry in waiting {
                XCTAssertEqual(entry.translationStatus, status, entry.text)
                XCTAssertEqual(entry.translationErrorCode, code, entry.text)
            }
            XCTAssertEqual(failed.translationStatus, .failed, "a failed one waits for its button")
            XCTAssertEqual(ready.translationStatus, .ready)
            XCTAssertEqual(coordinator.currentJob?.id, answer == .installed ? waiting.first { $0.id == coordinator.currentJob?.id }?.id : nil)
            XCTAssertEqual(coordinator.currentJob != nil, answer == .installed)
            try context.delete(model: DictionaryEntry.self); try context.save()
        }
    }

    /// R5-LIVE-01: the account changes while the device still answers. A phrase of the closed store must not be read again.
    func testAProfileClosedWhileTheDeviceAnswersIsLeftAlone() async throws {
        let entries = (0..<3).map { add("zamek \($0)", .needsDownload) }
        try context.save()
        let gate = AsyncStream<Void>.makeStream(), asked = expectation(description: "asked")
        let coordinator = DictionaryTranslationCoordinator(availability: { _, _ in
            asked.fulfill()
            for await _ in gate.stream { break }
            return .installed
        })
        let recovery = Task { await coordinator.recover(context: context) }
        await fulfillment(of: [asked], timeout: 5)
        coordinator.close()
        gate.continuation.yield()
        await recovery.value
        XCTAssertEqual(entries.map(\.translationStatus), Array(repeating: .needsDownload, count: 3))
        XCTAssertNil(coordinator.currentJob)
        coordinator.enqueue(entries[0], context: context)
        XCTAssertNil(coordinator.currentJob, "nothing starts after the profile is closed")
    }

    /// R5-IOS1-08: every save reaches the queries of all screens, so an answer that changes nothing is not saved.
    func testAnAnswerThatChangesNothingIsNotSaved() async throws {
        for index in 0..<3 { add("zamek \(index)", .unsupported) }
        try context.save()
        let saves = Counter()
        let observer = NotificationCenter.default.addObserver(forName: ModelContext.didSave, object: context, queue: nil) { _ in saves.add() }
        defer { NotificationCenter.default.removeObserver(observer) }
        await DictionaryTranslationCoordinator(availability: { _, _ in .unsupported }).recover(context: context)
        XCTAssertEqual(saves.value, 0)
        await DictionaryTranslationCoordinator(availability: { _, _ in .supported }).recover(context: context)
        XCTAssertEqual(saves.value, 1, "all answers are written in one go")
    }

    func testOneLanguagePairIsAskedOnce() async throws {
        for index in 0..<3 { add("zamek \(index)", .pending) }
        add("castle", .pending, source: "en")
        let asked = Counter()
        await DictionaryTranslationCoordinator(availability: { _, _ in asked.add(); return .unsupported }).recover(context: context)
        XCTAssertEqual(asked.value, 2)
    }

    private final class Counter: @unchecked Sendable {
        private let lock = NSLock()
        private var count = 0
        var value: Int { lock.withLock { count } }
        func add() { lock.withLock { count += 1 } }
    }

    /// R5-IOS2-02: "Translate Again" keeps the translation, also the learner's own, until there is a new one.
    func testTranslateAgainKeepsTheTranslationUntilThereIsANewOne() async throws {
        for origin in [TranslationOrigin.manual, .imported, .apple] {
            let entry = add("kot", .ready, translation: "мой кот")
            entry.translationOrigin = origin
            let coordinator = DictionaryTranslationCoordinator(availability: { _, _ in .unsupported })
            try coordinator.force(entry, context: context)
            XCTAssertEqual(coordinator.replacements[entry.id], .translating)
            XCTAssertEqual(coordinator.currentJob?.replaces, true)
            XCTAssertEqual(entry.translationText, "мой кот")
            XCTAssertTrue(entry.isReviewEligible, "the phrase stays in practice")
            coordinator.cancel(entry.id)
            XCTAssertNil(coordinator.replacements[entry.id], "an edit ends the request")
            context.delete(entry)
        }
    }

    /// A phrase without a translation is asked for as before.
    func testTranslateNowForAPhraseWithoutATranslation() throws {
        let entry = add("kot", .pending)
        let coordinator = DictionaryTranslationCoordinator(availability: { _, _ in .installed })
        try coordinator.force(entry, context: context)
        XCTAssertEqual(entry.translationStatus, .translating)
        XCTAssertEqual(coordinator.currentJob?.replaces, false)
        XCTAssertTrue(coordinator.replacements.isEmpty)
    }

    /// R5-IOS1-04: SwiftUI starts a translation only for a configuration unlike the last one, so each job needs its own.
    func testEveryJobOfAPairHasAnotherConfiguration() async throws {
        let entry = add("kot", .ready, translation: "кот")
        let coordinator = DictionaryTranslationCoordinator(availability: { _, _ in .installed })
        try coordinator.force(entry, context: context)
        let first = try XCTUnwrap(coordinator.configuration)
        try coordinator.force(entry, context: context)
        for _ in 0..<1_000 where coordinator.currentJob?.revision != entry.translationRevision { await Task.yield() }
        XCTAssertEqual(coordinator.currentJob?.revision, entry.translationRevision)
        let second = try XCTUnwrap(coordinator.configuration)
        XCTAssertEqual(second.source, first.source)
        XCTAssertNotEqual(second, first)
    }

    func testAnInstalledPackRetriesEveryPhraseOfItsPair() throws {
        let entries = all.map { add("zamek \($0.rawValue)", $0) }
        let regional = add("regional", .unsupported, source: "pl-PL"), english = add("castle", .unsupported, source: "en")
        let translated = add("kot", .ready, translation: "кот")
        try context.save()
        let coordinator = DictionaryTranslationCoordinator(availability: { _, _ in .installed })
        coordinator.languagePackInstalled(source: "pl", target: "ru", context: context)
        for entry in entries + [regional] {
            let busy = entry.text == "zamek translating"
            XCTAssertEqual(entry.translationStatus, busy ? .translating : .pending, entry.text)
            XCTAssertEqual(entry.translationRevision, busy ? 0 : 1, entry.text)
        }
        XCTAssertEqual(english.translationStatus, .unsupported)
        XCTAssertEqual(translated.translationRevision, 0)
        XCTAssertNotNil(coordinator.currentJob)
    }
}
