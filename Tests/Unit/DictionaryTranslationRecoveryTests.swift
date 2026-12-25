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
