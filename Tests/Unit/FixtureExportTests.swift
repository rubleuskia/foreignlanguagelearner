import Foundation
import SwiftData
import XCTest
@testable import ForeignLanguageLearner

/// Writes the shared golden fixtures under `Tests/Fixtures/` from the real iOS implementation.
///
/// The test is skipped unless `FIXTURE_EXPORT_DIR` names the output directory; regenerate the fixtures with
/// `TEST_RUNNER_FIXTURE_EXPORT_DIR=$PWD/Tests/Fixtures xcodebuild test ... -only-testing:ForeignLanguageLearnerTests/FixtureExportTests`.
/// The Android `core` module reads the same files in its golden tests, so every change here is a contract change.
final class FixtureExportTests: XCTestCase {
    private static let bookText = "Stary zamek stoi na wzgórzu.\nDom jest mały, ale ciepły. Życie 👨‍👩‍👧‍👦 toczy się dalej."
    private static let bookID = UUID(uuidString: "A1B2C3D4-0000-4000-8000-000000000001")!
    private static let zamekID = UUID(uuidString: "0D5F8C1E-3C2A-4B6D-9E7F-000000000002")!
    private static let domID = UUID(uuidString: "FF00AA11-2222-4333-8444-000000000003")!
    private static let date = Date(timeIntervalSince1970: 1_761_650_400) // 2025-10-28T11:20:00Z

    private var output: URL!

    override func setUpWithError() throws {
        guard let path = ProcessInfo.processInfo.environment["FIXTURE_EXPORT_DIR"], !path.isEmpty else {
            throw XCTSkip("Set FIXTURE_EXPORT_DIR to regenerate the shared fixtures.")
        }
        output = URL(fileURLWithPath: path, isDirectory: true)
    }

    @MainActor func testExportFixtures() throws {
        let schema = Schema([LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self, ReadVocabularyBatch.self, UserActivityEvent.self])
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let context = container.mainContext
        let book = try makeBook()
        defer { try? FileManager.default.removeItem(at: MediaImportService.directory(for: book.id)) }
        let zamek = entry(book, id: Self.zamekID, text: "zamek", location: 6, translation: "замок")
        let dom = entry(book, id: Self.domID, text: "Dom", location: 0, translation: "дом",
                        contextText: "Dom jest mały, ale ciepły.")
        dom.translationOrigin = .manual; dom.learningLevel = 1; dom.userNote = nil; dom.selectedSenseText = nil
        dom.contextTranslationText = nil; dom.contextSelectedTranslationText = nil
        dom.manualAudioStart = nil; dom.manualAudioEnd = nil; dom.phraseAudioStart = nil; dom.phraseAudioEnd = nil
        dom.audioStart = nil; dom.audioEnd = nil; dom.sourceTrackID = nil
        context.insert(book); context.insert(zamek); context.insert(dom)
        let words = [
            ReadVocabularyWord(languageCode: "pl", normalizedForm: "zamek", firstLearnedAt: .distantPast),
            ReadVocabularyWord(languageCode: "pl", normalizedForm: "dom", firstLearnedAt: Self.date),
            ReadVocabularyWord(languageCode: "en", normalizedForm: "castle", firstLearnedAt: Self.date.addingTimeInterval(86_400)),
        ]
        words.forEach(context.insert)
        try context.save()

        try exportDictionary(entries: [zamek, dom], words: words)
        try exportBackup(context: context, entries: [zamek, dom], book: book)
        try exportPackage()
        try exportTranscripts()
        try exportWordExplanations()
        try exportContextAnalysis()
    }

    // MARK: - Dictionary

    @MainActor private func exportDictionary(entries: [DictionaryEntry], words: [ReadVocabularyWord]) throws {
        let diagnostics = [PolishLookupDiagnosticEvent(timestamp: Self.date, operation: "definition", word: "zamek/ów",
            preferredLemma: "zamek", entryID: Self.zamekID, errorType: "timeout", errorDomain: "NSURLErrorDomain",
            errorCode: -1001, message: "The request timed out.")]
        let v3 = try DictionaryTransferService.export(entries: entries, includeContext: true, readingWords: words,
                                                      diagnosticEvents: diagnostics).data
        try write(v3, to: "dictionary/dictionary-v3.json")
        let translationsOnly = try DictionaryTransferService.export(entries: entries, includeContext: false,
                                                                    diagnosticEvents: []).data
        try write(translationsOnly, to: "dictionary/dictionary-v3-without-context.json")

        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: v3) as? [String: Any])
        root["exportedAt"] = "2026-10-17T19:03:54Z"
        root.removeValue(forKey: "readingVocabulary")
        root.removeValue(forKey: "diagnostics")
        var v2 = root; v2["schemaVersion"] = 2
        try write(try serialize(v2), to: "dictionary/dictionary-v2.json")
        var v1 = root; v1["schemaVersion"] = 1
        var legacyEntries = try XCTUnwrap(v1["entries"] as? [[String: Any]])
        for index in legacyEntries.indices {
            legacyEntries[index].removeValue(forKey: "details")
            legacyEntries[index]["createdAt"] = "2026-10-17T16:29:03Z"
        }
        v1["entries"] = legacyEntries
        try write(try serialize(v1), to: "dictionary/dictionary-v1.json")
        for version in [v1, v2] {
            XCTAssertNoThrow(try DictionaryTransferService.decode(try serialize(version)))
        }

        var wrongFormat = root; wrongFormat["format"] = "someone-else.dictionary"
        var unsupported = root; unsupported["schemaVersion"] = 4
        var duplicate = root
        let duplicated = try XCTUnwrap(duplicate["entries"] as? [[String: Any]])
        duplicate["entries"] = duplicated + [duplicated[0]]
        for (name, document) in [("dictionary-wrong-format", wrongFormat), ("dictionary-unsupported-version", unsupported),
                                 ("dictionary-duplicate-id", duplicate)] {
            let data = try serialize(document)
            XCTAssertThrowsError(try DictionaryTransferService.decode(data), name)
            try write(data, to: "invalid/\(name).json")
        }
    }

    // MARK: - Library backup

    @MainActor private func exportBackup(context: ModelContext, entries: [DictionaryEntry], book: LearningItem) throws {
        let suite = "FixtureExport.\(UUID())"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set("en", forKey: AppLanguage.key)
        defaults.set("pl", forKey: SourceLanguage.activeKey)
        defaults.set("en", forKey: SourceLanguage.importKey)
        defaults.set(12.5, forKey: "learning.cooldown.level.1")
        ContextAnalysisSettings.setCloudAnalysisEnabled(true, in: defaults)
        var polish = LearningRoundState(selection: .five, selectedIDs: [Self.zamekID, Self.domID],
                                        presentationID: UUID(uuidString: "11111111-1111-4111-8111-111111111111")!, sourceLanguage: "pl")
        _ = polish.recordAnswer(entryID: Self.zamekID, presentationID: polish.currentPresentationID, right: false,
                                nextPresentationID: UUID(uuidString: "22222222-2222-4222-8222-222222222222")!)
        LearningRoundCheckpoint.save(polish, defaults: defaults)
        let englishID = UUID(uuidString: "33333333-3333-4333-8333-333333333333")!
        let english = DictionaryEntry(text: "castle", item: book, segmentIndex: nil)
        english.id = englishID; english.sourceLanguageCode = "en"; english.createdAt = Self.date
        english.translationText = "замок"; english.translationStatus = .ready
        context.insert(english)
        var round = LearningRoundState(selection: .ten, selectedIDs: [englishID],
                                       presentationID: UUID(uuidString: "44444444-4444-4444-8444-444444444444")!, sourceLanguage: "en")
        _ = round.recordAnswer(entryID: englishID, presentationID: round.currentPresentationID, right: false,
                               nextPresentationID: UUID(uuidString: "66666666-6666-4666-8666-666666666666")!)
        LearningRoundCheckpoint.save(round, language: "en", defaults: defaults)
        let activity: [ActivityRecord] = [
            .init(id: UUID(uuidString: "77777777-7777-4777-8777-777777777777")!, language: "pl", date: Self.date, kind: "level",
                  entryID: Self.zamekID, phrase: "zamek", translation: "замок", fromLevel: 2, toLevel: 3, origin: "learning"),
            .init(id: UUID(uuidString: "88888888-8888-4888-8888-888888888888")!, language: "pl",
                  date: Self.date.addingTimeInterval(0.25), kind: "time", seconds: 42.5),
            .init(id: UUID(uuidString: "99999999-9999-4999-8999-999999999999")!, language: "en",
                  date: Self.date.addingTimeInterval(3_600), kind: "level", entryID: englishID, phrase: "castle",
                  translation: "замок", fromLevel: 3, toLevel: 2, origin: "manual", reverted: true),
        ]
        activity.map(UserActivityEvent.init).forEach(context.insert)
        try context.save()
        let cache = output.appending(path: "word-explanations/WordExplanations-v1.json")
        try WordExplanationCache.restoreRecords([.init(key: String(repeating: "a", count: 64), value: Self.explanation)], at: cache)
        let data = try LibraryBackupService.export(context: context, defaults: defaults, cacheURL: cache).data
        XCTAssertFalse(String(decoding: data, as: UTF8.self).contains("Stary zamek"), "Book text never leaves the device")
        try write(data, to: "backup/library-backup-v1.json")
        try write(Data(Self.bookText.utf8), to: "backup/book.txt")
        let fingerprint = try LibraryBackupService.fingerprint(book)
        try write(try serialize(["fingerprint": fingerprint, "audioBytes": [40, 60], "trackIDs": ["one", "two"]]),
                  to: "backup/fingerprint.json")

        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        root["schemaVersion"] = 2
        let wrongVersion = try serialize(root)
        XCTAssertThrowsError(try LibraryBackupService.decode(wrongVersion))
        try write(wrongVersion, to: "invalid/backup-unsupported-version.json")
        context.delete(english)
        try context.save()
    }

    // MARK: - Book package

    @MainActor private func exportPackage() throws {
        let transcript = Self.bookText
        let normalized = try BookTextNormalization.normalize(transcript)
        let wordCount = try BookTextNormalization.words(transcript).count
        let srt = "\u{FEFF}2\r\n00:00:03,000 --> 00:00:04,500\r\nDom jest mały, ale ciepły.\r\n\r\n1\r\n00:00:00,500 --> 00:00:02,000\r\nStary zamek\r\nstoi na wzgórzu.\r\n"
        let document = try TranscriptParser.parse(srt, extension: "srt")
        let tokens = document.text.split(whereSeparator: \.isWhitespace)
        let timing = WordAudioTimingFile(schemaVersion: 1, trackID: "one", audioSHA256: String(repeating: "0", count: 64),
            textSHA256: BookTextNormalization.sha256(try BookTextNormalization.normalize(document.text)),
            words: tokens.enumerated().map { .init(text: String($1), start: Double($0) * 0.5, end: Double($0) * 0.5 + 0.4) })
        _ = try timing.applying(to: document, trackID: "one", duration: 40)
        let encoder = JSONEncoder(); encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        let manifest = """
        {
          "format": "foreign-language-learner.book",
          "schemaVersion": 1,
          "title": "Zamek i dom",
          "sourceLanguage": "pl",
          "transcript": "transcript.txt",
          "textMapping": {
            "normalization": "\(BookTextNormalization.version)",
            "normalizedSHA256": "\(BookTextNormalization.sha256(normalized))",
            "wordCount": \(wordCount)
          },
          "tracks": [
            {"id": "one", "title": "One", "audio": "audio/one.m4a", "alignmentStatus": "aligned",
             "subtitle": "subtitles/one.srt", "wordTimings": "words/one.words.json", "textRange": {"startWord": 0, "endWord": 9}},
            {"id": "two", "title": "Two", "audio": "audio/two.m4a", "alignmentStatus": "untimed",
             "textRange": {"startWord": 9, "endWord": \(wordCount)}}
          ]
        }

        """
        _ = try BookManifestValidator.decode(Data(manifest.utf8), transcriptData: Data(transcript.utf8))
        try write(Data(manifest.utf8), to: "package/manifest.json")
        try write(Data(transcript.utf8), to: "package/transcript.txt")
        try write(Data(srt.utf8), to: "package/subtitles/one.srt")
        try write(try encoder.encode(timing), to: "package/words/one.words.json")
        let unknown = manifest.replacingOccurrences(of: "\"tracks\":", with: "\"extra\": true,\n  \"tracks\":")
        XCTAssertThrowsError(try BookManifestValidator.decode(Data(unknown.utf8)))
        try write(Data(unknown.utf8), to: "invalid/manifest-unknown-field.json")
        let traversal = manifest.replacingOccurrences(of: "audio/two.m4a", with: "../two.m4a")
        XCTAssertThrowsError(try BookManifestValidator.decode(Data(traversal.utf8)))
        try write(Data(traversal.utf8), to: "invalid/manifest-path-traversal.json")
    }

    // MARK: - Transcripts

    private struct ExpectedSegment: Codable { let start: Double?; let end: Double?; let text: String }

    @MainActor private func exportTranscripts() throws {
        let samples: [(String, String)] = [
            ("crlf-unicode.srt", "\u{FEFF}2\r\n00:00:03,000 --> 00:00:04,500\r\n世界 🌍\r\n\r\n1\r\n00:00:00,500 --> 00:00:02,000\r\nHello\r\nthere"),
            ("metadata-markup.vtt", "WEBVTT\n\nNOTE example\nignore this\n\nintro\n00:01.250 --> 00:03.000 align:start\n<v Speaker><b>Hello</b> &amp; goodbye\n\n00:04.000 --> 00:05.000\nNext"),
            ("whitespace-blocks.srt", "1\n00:00:00,000 --> 00:00:01,000\nFirst\n \t\n2\n00:00:01,000 --> 00:00:02,000\nSecond"),
            ("plain.txt", "Pierwsze zdanie.\n\nDrugie zdanie, bez czasu.\n"),
        ]
        let encoder = JSONEncoder(); encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        for (name, input) in samples {
            let document = try TranscriptParser.parse(input, extension: (name as NSString).pathExtension)
            try write(Data(input.utf8), to: "transcript/\(name)")
            let expected = document.segments.map { ExpectedSegment(start: $0.start, end: $0.end, text: $0.text) }
            try write(try encoder.encode(expected), to: "transcript/\(name).expected.json")
        }
        let invalid: [(String, String)] = [
            ("subtitles-missing-times.srt", "1\nmissing times\nHello"),
            ("subtitles-reversed.srt", "1\n00:00:03,000 --> 00:00:01,000\nHello"),
            ("subtitles-no-text.srt", "1\n00:00:00,000 --> 00:00:01,000"),
        ]
        for (name, input) in invalid {
            XCTAssertThrowsError(try TranscriptParser.parse(input, extension: "srt"), name)
            try write(Data(input.utf8), to: "invalid/\(name)")
        }
    }

    // MARK: - Word explanations

    private static let explanation = WordExplanation(definition: "Budowla obronna.", meaningInContext: "Здесь это крепость.",
        examples: [.init(phrase: "Nowy zamek przyciąga wielu turystów każdego lata.",
                         translation: "Новый замок привлекает много туристов каждое лето.")])

    @MainActor private func exportWordExplanations() throws {
        let input = WordExplanationInput(sourceWord: "zamek", lemma: "zamek", context: "Stary zamek stoi na wzgórzu.",
            selectionLocationUTF16: 6, selectionLengthUTF16: 5, sourceLanguage: "pl", targetLanguage: "ru")
        let encoder = JSONEncoder(); encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        struct KeyFixture: Codable { let input: WordExplanationInput; let key: String }
        try write(try encoder.encode(KeyFixture(input: input, key: try WordExplanationCache.key(for: input))),
                  to: "word-explanations/key.json")
    }

    // MARK: - Context analysis

    private struct ContextCase: Codable {
        let name: String
        let text: String
        let location: Int
        let length: Int
        let contextFragment: String
        let selectionLocationUTF16: Int
        let selectionLengthUTF16: Int
        let contextWasReduced: Bool
        let reducedFragment: String
        let reducedLocation: Int
    }

    @MainActor private func exportContextAnalysis() throws {
        let family = "👨‍👩‍👧‍👦"
        let long = String(repeating: "a", count: 698) + "zamek" + String(repeating: "b", count: 698)
        let clusters = String(repeating: family, count: 100) + "zamek" + String(repeating: family, count: 100)
        let samples: [(String, String, NSRange)] = [
            ("repeated", "📖 zamek i zamek.", NSRange(location: 11, length: 5)),
            ("combining", "Ae\u{0301}B zamek", NSRange(location: 5, length: 5)),
            ("reduced", long, NSRange(location: 698, length: 5)),
            ("clusters", clusters, (clusters as NSString).range(of: "zamek")),
            ("short-side", "x" + "zamek" + String(repeating: "b", count: 2_000), NSRange(location: 1, length: 5)),
        ]
        var cases: [ContextCase] = []
        for (name, text, range) in samples {
            let request = try ContextAnalysisRequestBuilder.build(.init(subject: .dictionaryEntry(Self.zamekID), revision: 1,
                expectedSelectedText: "zamek", context: .init(text: text, selection: range), sourceLanguage: "pl", targetLanguage: "ru"))
            let reduced = try ContextAnalysisRequestBuilder.reducing(request)
            cases.append(.init(name: name, text: text, location: range.location, length: range.length,
                contextFragment: request.contextFragment, selectionLocationUTF16: request.selectionLocationUTF16,
                selectionLengthUTF16: request.selectionLengthUTF16, contextWasReduced: request.contextWasReduced,
                reducedFragment: reduced.contextFragment, reducedLocation: reduced.selectionLocationUTF16))
        }
        let encoder = JSONEncoder(); encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        try write(try encoder.encode(cases), to: "context/context-analysis-requests.json")
    }

    // MARK: - Helpers

    @MainActor private func makeBook() throws -> LearningItem {
        let item = LearningItem(id: Self.bookID, title: "Zamek i dom", mediaKind: "audio", mediaFilename: "",
            transcriptFilename: "book.txt", duration: 100.0004, segments: [], sourceLanguageCode: "pl", tracks: [
                .init(id: "one", title: "One", mediaFilename: "one.m4a", subtitleFilename: "one.srt", duration: 40,
                      alignmentStatus: .aligned, lastPosition: 40, isCompleted: true, wordTimingsFilename: "one.words.json"),
                .init(id: "two", title: "Two", mediaFilename: "two.m4a", subtitleFilename: "two.srt", duration: 60.0004,
                      alignmentStatus: .reviewRequired, lastPosition: 12),
            ], lastTrackID: "two")
        item.createdAt = Self.date
        item.bundledCoverName = "cover-ornate"
        item.builtinLibraryID = "lalka"
        item.isBookCompleted = false
        item.readingVocabularyMigrationVersion = 1
        item.lastPosition = 52
        item.lastPlayedAt = Self.date.addingTimeInterval(1_234.5)
        item.readingCharacterOffset = 17
        item.sourceLanguageLockedByHistory = true
        item.parts = [.init(id: UUID(uuidString: "AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA")!, start: 0, end: 50, isCompleted: true, lastPosition: 50),
                      .init(id: UUID(uuidString: "BBBBBBBB-BBBB-4BBB-8BBB-BBBBBBBBBBBB")!, start: 50, end: 100.0004, lastPosition: 52)]
        let root = MediaImportService.directory(for: item.id)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try Self.bookText.write(to: root.appending(path: "book.txt"), atomically: true, encoding: .utf8)
        try Data(repeating: 1, count: 40).write(to: root.appending(path: "one.m4a"))
        try Data(repeating: 2, count: 60).write(to: root.appending(path: "two.m4a"))
        return item
    }

    @MainActor private func entry(_ item: LearningItem, id: UUID, text: String, location: Int, translation: String,
                                  contextText: String = "Stary zamek stoi na wzgórzu.") -> DictionaryEntry {
        let value = DictionaryEntry(text: text, item: item, segmentIndex: 0,
            context: .init(text: contextText, selection: NSRange(location: location, length: text.utf16.count)),
            audioStart: 2, audioEnd: 4, sourceTrackID: "two")
        value.id = id
        value.createdAt = Self.date
        value.translationText = translation; value.translationStatus = .ready; value.translationOrigin = .openAI
        value.translationUpdatedAt = Self.date.addingTimeInterval(1.5)
        value.learningLevel = 3; value.levelChangedAt = Self.date.addingTimeInterval(60)
        value.userNote = "Personal note with a / slash"; value.selectedSenseText = "крепость"
        value.contextTranslationText = "zamek — zamek — замок"
        value.contextSelectedTranslationText = "старый замок"
        value.contextAnalysisUpdatedAt = Self.date.addingTimeInterval(2)
        value.manualAudioStart = 1.5; value.manualAudioEnd = 4.5
        value.phraseAudioStart = 1; value.phraseAudioEnd = 8
        value.manualPhraseAudioStart = 0.5; value.manualPhraseAudioEnd = 8.5
        return value
    }

    private func serialize(_ object: Any) throws -> Data {
        try JSONSerialization.data(withJSONObject: object, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes])
    }

    private func write(_ data: Data, to path: String) throws {
        let url = output.appending(path: path)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: url)
    }
}
