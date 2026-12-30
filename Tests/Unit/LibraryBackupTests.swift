import Foundation
import SwiftData
import XCTest
@testable import ForeignLanguageLearner

final class LibraryBackupTests: XCTestCase {
    func testExportFilenameUsesTheLearnersCalendarDay() throws {
        let lateEvening = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-23T23:33:00Z"))
        XCTAssertEqual(LibraryBackupView.exportFilename(on: lateEvening, in: try XCTUnwrap(TimeZone(identifier: "Europe/Warsaw"))),
                       "library-backup-2026-12-24.json")
        XCTAssertEqual(LibraryBackupView.exportFilename(on: lateEvening, in: try XCTUnwrap(TimeZone(identifier: "UTC"))),
                       "library-backup-2026-12-23.json")
    }

    @MainActor private func container(url: URL? = nil) throws -> ModelContainer {
        let schema = Schema([LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self, ReadVocabularyBatch.self, UserActivityEvent.self])
        let configuration = url.map { ModelConfiguration(schema: schema, url: $0) }
            ?? ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        return try ModelContainer(for: schema, configurations: [configuration])
    }

    @MainActor private func book(_ title: String = "Original title", text: String = "To jest tekst książki.") throws -> LearningItem {
        let item = LearningItem(id: UUID(), title: title, mediaKind: "audio", mediaFilename: "",
            transcriptFilename: "book.txt", duration: 100, segments: [], tracks: [
                .init(id: "one", title: "One", mediaFilename: "one.m4a", subtitleFilename: "one.srt", duration: 40,
                      wordTimingsFilename: "one.words.json"),
                .init(id: "two", title: "Two", mediaFilename: "two.m4a", subtitleFilename: "two.srt", duration: 60)
            ])
        let root = MediaImportService.directory(for: item.id)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try text.write(to: root.appending(path: "book.txt"), atomically: true, encoding: .utf8)
        try Data(repeating: 1, count: 40).write(to: root.appending(path: "one.m4a"))
        try Data(repeating: 2, count: 60).write(to: root.appending(path: "two.m4a"))
        return item
    }

    /// The identity of a book is its text and the bytes of its audio: the duration a decoder reports for the same MP3
    /// differs between platforms, so it must not take part.
    @MainActor func testFingerprintFollowsAudioFileSizesNotDecodedDurations() throws {
        let item = try book(), twin = try book(); defer { cleanup(item, twin) }
        twin.tracks[0].duration = 40.026
        XCTAssertEqual(try LibraryBackupService.fingerprint(item), try LibraryBackupService.fingerprint(twin))
        try Data(repeating: 1, count: 41).write(to: MediaImportService.directory(for: twin.id).appending(path: "one.m4a"))
        XCTAssertNotEqual(try LibraryBackupService.fingerprint(item), try LibraryBackupService.fingerprint(twin))
        try FileManager.default.removeItem(at: MediaImportService.directory(for: twin.id).appending(path: "one.m4a"))
        XCTAssertThrowsError(try LibraryBackupService.fingerprint(twin))
    }

    @MainActor private func cleanup(_ items: LearningItem...) {
        for item in items { try? FileManager.default.removeItem(at: MediaImportService.directory(for: item.id)) }
    }

    @MainActor private func entry(_ item: LearningItem, text: String = "zamek") -> DictionaryEntry {
        let value = DictionaryEntry(text: text, item: item, segmentIndex: 0,
            context: .init(text: "Stary \(text) stoi na wzgórzu.", selection: NSRange(location: 6, length: text.utf16.count)),
            audioStart: 2, audioEnd: 4, sourceTrackID: "two")
        value.translationText = "замок"; value.translationStatus = .ready
        value.learningLevel = 3; value.levelChangedAt = Date(timeIntervalSince1970: 1234)
        value.questions = [.init(question: "Почему так?", answer: "Потому что.", sentence: "Stary zamek.")]
        value.userNote = "Personal note"; value.selectedSenseText = "крепость"
        value.contextTranslationText = "zamek — zamek — замок"
        value.contextSelectedTranslationText = "старый замок"
        value.manualAudioStart = 1.5; value.manualAudioEnd = 4.5
        value.phraseAudioStart = 1; value.phraseAudioEnd = 8
        return value
    }

    @MainActor func testNewPhoneRoundTripPersistsProgressSettingsKnowledgeAndRelinksPhraseAudio() throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let sourceSuite = "BackupSource.\(UUID())", targetSuite = "BackupTarget.\(UUID())"
        let sourceDefaults = try XCTUnwrap(UserDefaults(suiteName: sourceSuite))
        let targetDefaults = try XCTUnwrap(UserDefaults(suiteName: targetSuite))
        defer { sourceDefaults.removePersistentDomain(forName: sourceSuite); targetDefaults.removePersistentDomain(forName: targetSuite) }
        let source = try container()
        let original = try book(text: "Private source text never embedded in backup.")
        let replacement = try book("Different title", text: "Private source text never embedded in backup.")
        let sourceDirectory = MediaImportService.directory(for: original.id)
        let replacementDirectory = MediaImportService.directory(for: replacement.id)
        let replacementID = replacement.id
        defer {
            try? FileManager.default.removeItem(at: sourceDirectory)
            try? FileManager.default.removeItem(at: replacementDirectory)
            withExtendedLifetime(source) { }
        }
        original.createdAt = Date(timeIntervalSince1970: 100)
        original.sourceLanguageCode = "pl"
        original.bundledCoverName = "cover-ornate"
        original.builtinLibraryID = "lalka"
        original.isBookCompleted = true; original.readingVocabularyMigrationVersion = 1
        original.lastTrackID = "two"; original.lastPosition = 52
        original.lastPlayedAt = Date(timeIntervalSince1970: 1234)
        original.tracks[0].isCompleted = true; original.tracks[0].lastPosition = 40
        original.tracks[1].lastPosition = 12
        let first = entry(original)
        let second = entry(original, text: "dom")
        source.mainContext.insert(original); source.mainContext.insert(first); source.mainContext.insert(second)
        source.mainContext.insert(ReadVocabularyWord(languageCode: "pl", normalizedForm: "zamek", firstLearnedAt: .distantPast))
        ReadingKnowledge.insert(try ReadingKnowledge.encode(["dom"]), language: "pl", context: source.mainContext)
        ContextAnalysisSettings.setCloudAnalysisEnabled(true, in: sourceDefaults)
        sourceDefaults.set("en", forKey: AppLanguage.key)
        targetDefaults.set("ru", forKey: AppLanguage.key)
        sourceDefaults.set(12.5, forKey: "learning.cooldown.level.1")
        var round = LearningRoundState(selection: .five, selectedIDs: [first.id, second.id], sourceLanguage: "pl")
        _ = round.recordAnswer(entryID: first.id, presentationID: round.currentPresentationID, right: false)
        LearningRoundCheckpoint.save(round, defaults: sourceDefaults)
        let sourceCache = directory.appending(path: "source-cache.json")
        let targetCache = directory.appending(path: "target-cache.json")
        let explanation = WordExplanation(definition: "Определение.", meaningInContext: "Здесь это крепость.",
            examples: [.init(phrase: "Nowy zamek przyciąga wielu turystów każdego lata.", translation: "Новый замок привлекает много туристов каждое лето.")])
        try WordExplanationCache.restoreRecords([.init(key: String(repeating: "a", count: 64), value: explanation)], at: sourceCache)
        let file = try LibraryBackupService.export(context: source.mainContext, defaults: sourceDefaults, cacheURL: sourceCache)
        XCTAssertFalse(String(decoding: file.data, as: UTF8.self).contains("Private source text"))
        let document = try LibraryBackupService.decode(file.data)
        XCTAssertEqual(document.books.count, 1)
        XCTAssertEqual(document.wordExplanations.first?.value, explanation)
        let store = directory.appending(path: "target.store")
        let target = try container(url: store)
        defer { withExtendedLifetime(target) { } }
        target.mainContext.insert(replacement)
        let unrelated = entry(replacement, text: "inne")
        target.mainContext.insert(unrelated)
        try target.mainContext.save()
        let preview = try LibraryBackupService.preview(document, context: target.mainContext)
        XCTAssertTrue(preview.canRestore)
        XCTAssertEqual(preview.matches[original.id], replacement.id)
        _ = try LibraryBackupService.restore(preview, context: target.mainContext, defaults: targetDefaults, cacheURL: targetCache)
        // Repeat import must remain idempotent with old source UUIDs in the portable file.
        _ = try LibraryBackupService.restore(preview, context: target.mainContext, defaults: targetDefaults, cacheURL: targetCache)
        let reopened = try container(url: store)
        let restoredBook = try XCTUnwrap(reopened.mainContext.fetch(FetchDescriptor<LearningItem>()).first)
        XCTAssertEqual(restoredBook.id, replacementID)
        XCTAssertEqual(restoredBook.title, original.title)
        XCTAssertEqual(restoredBook.createdAt, original.createdAt)
        XCTAssertTrue(restoredBook.isBookCompleted)
        XCTAssertEqual(restoredBook.readingVocabularyMigrationVersion, 1)
        XCTAssertEqual(restoredBook.lastPosition, 52)
        XCTAssertEqual(restoredBook.lastTrackID, "two")
        XCTAssertEqual(restoredBook.lastPlayedAt, original.lastPlayedAt)
        XCTAssertEqual(restoredBook.bundledCoverName, "cover-ornate")
        XCTAssertEqual(restoredBook.builtinLibraryID, "lalka")
        XCTAssertTrue(restoredBook.tracks[0].isCompleted)
        XCTAssertEqual(restoredBook.tracks[1].lastPosition, 12)
        XCTAssertEqual(restoredBook.tracks[0].wordTimingsFilename, "one.words.json")
        let entries = try reopened.mainContext.fetch(FetchDescriptor<DictionaryEntry>())
        XCTAssertEqual(entries.count, 3)
        let restoredEntry = try XCTUnwrap(entries.first { $0.id == first.id })
        XCTAssertEqual(restoredEntry.localSourceItemID, replacementID)
        XCTAssertEqual(restoredEntry.sourceItemID, replacementID)
        XCTAssertEqual(restoredEntry.sourceTrackID, "two")
        XCTAssertEqual(restoredEntry.manualAudioStart, 1.5)
        XCTAssertEqual(restoredEntry.phraseAudioEnd, 8)
        XCTAssertEqual(restoredEntry.learningLevel, 3)
        XCTAssertEqual(restoredEntry.levelChangedAt, first.levelChangedAt)
        XCTAssertEqual(restoredEntry.userNote, first.userNote)
        XCTAssertEqual(restoredEntry.questions, first.questions)
        XCTAssertEqual(restoredEntry.questions.count, 1)
        XCTAssertEqual(restoredEntry.contextTranslationText, first.contextTranslationText)
        let words = try ReadingKnowledge.words(context: reopened.mainContext)
        XCTAssertEqual(Set(words.map(\.normalizedForm)), ["zamek", "dom"])
        XCTAssertEqual(LearningRoundCheckpoint.load(defaults: targetDefaults), round)
        XCTAssertFalse(ContextAnalysisSettings.isCloudAnalysisEnabled(in: targetDefaults), "Consent does not travel in a backup")
        XCTAssertEqual(targetDefaults.string(forKey: AppLanguage.key), "en")
        XCTAssertEqual(LearningCooldown.hours(level: 1, defaults: targetDefaults), 12.5)
        XCTAssertEqual(try WordExplanationCache.backupRecords(at: targetCache).first?.value, explanation)
    }

    /// R3-PAR-02: the text of a chapter stands where it stood in the backup, like its audio.
    @MainActor func testRestoreReturnsEveryChapterToItsSavedPlace() throws {
        let store = try container()
        let item = try book(); defer { cleanup(item); withExtendedLifetime(store) { } }
        item.lastTrackID = "two"; item.lastPosition = 52
        item.tracks[0].readingCharacterOffset = 120
        item.tracks[1].lastPosition = 12
        store.mainContext.insert(item)
        let document = try LibraryBackupService.decode(LibraryBackupService.export(context: store.mainContext, cacheURL: nil).data)
        func restore() throws {
            _ = try LibraryBackupService.restore(LibraryBackupService.preview(document, context: store.mainContext),
                                                 context: store.mainContext, cacheURL: nil)
        }
        try restore()
        XCTAssertEqual(item.tracks.map(\.readingCharacterOffset), [120, nil], "Nothing changed since the backup, so nothing is lost")
        // The person leafs through both chapters without playing.
        item.tracks[0].readingCharacterOffset = 700
        item.tracks[1].readingCharacterOffset = 900
        try restore()
        XCTAssertEqual(item.tracks.map(\.readingCharacterOffset), [120, nil], "The second chapter followed the audio in the backup")
        XCTAssertEqual(item.tracks[1].lastPosition, 12)
    }

    /// A catalog book closed after Premium must not open by a backup edited to name a free catalog book.
    @MainActor func testABackupDoesNotMoveABookToAnotherCatalogBook() throws {
        let store = try container()
        let item = try book(), own = try book("Own book", text: "Inny tekst."); defer { cleanup(item, own); withExtendedLifetime(store) { } }
        item.builtinLibraryID = "lalka"; own.builtinLibraryID = "antek"
        store.mainContext.insert(item); store.mainContext.insert(own)
        let file = try LibraryBackupService.export(context: store.mainContext, cacheURL: nil)
        let edited = String(decoding: file.data, as: UTF8.self).replacingOccurrences(of: "\"lalka\"", with: "\"free-book\"")
        XCTAssertTrue(edited.contains("\"free-book\""))
        // The second book has no mark on this device: it takes the one of the backup.
        own.builtinLibraryID = nil
        let document = try LibraryBackupService.decode(Data(edited.utf8))
        _ = try LibraryBackupService.restore(LibraryBackupService.preview(document, context: store.mainContext),
                                             context: store.mainContext, cacheURL: nil)
        XCTAssertEqual(item.builtinLibraryID, "lalka")
        XCTAssertEqual(own.builtinLibraryID, "antek")
    }

    @MainActor func testBackgroundExportIncludesUnsavedEditsAndRunsOffTheMainContext() async throws {
        let db = try container()
        let item = try book(); defer { cleanup(item) }
        db.mainContext.insert(item)
        db.mainContext.insert(entry(item))
        XCTAssertTrue(db.mainContext.hasChanges)

        let file = try await LibraryBackupService.exportInBackground(context: db.mainContext)

        XCTAssertFalse(db.mainContext.hasChanges)
        let document = try LibraryBackupService.decode(file.data)
        XCTAssertEqual(document.books.map(\.id), [item.id])
        XCTAssertEqual(document.books.first?.fingerprint, try LibraryBackupService.fingerprint(item))
        XCTAssertEqual(try DictionaryTransferService.decode(document.dictionary).entries.map(\.text), ["zamek"])
    }

    @MainActor func testMissingDifferentEditionAndAmbiguousBooksBlockRestore() throws {
        let source = try container(), target = try container()
        let original = try book(), wrongEdition = try book(text: "Different text with same title.")
        let copy1 = try book(), copy2 = try book()
        defer { cleanup(original, wrongEdition, copy1, copy2) }
        source.mainContext.insert(original)
        let file = try LibraryBackupService.export(context: source.mainContext, cacheURL: nil)
        let document = try LibraryBackupService.decode(file.data)
        XCTAssertFalse(try LibraryBackupService.preview(document, context: target.mainContext).canRestore)
        target.mainContext.insert(wrongEdition)
        XCTAssertFalse(try LibraryBackupService.preview(document, context: target.mainContext).canRestore)
        target.mainContext.insert(copy1); target.mainContext.insert(copy2)
        let ambiguous = try LibraryBackupService.preview(document, context: target.mainContext)
        XCTAssertFalse(ambiguous.canRestore)
        XCTAssertThrowsError(try LibraryBackupService.restore(ambiguous, context: target.mainContext, cacheURL: nil))
        target.mainContext.delete(copy2)
        try target.mainContext.save()
        let preview = try LibraryBackupService.preview(document, context: target.mainContext)
        XCTAssertTrue(preview.canRestore)
        // A changed transcript between preview and Apply must not receive the saved progress.
        try "Changed again".write(to: MediaImportService.directory(for: copy1.id).appending(path: "book.txt"), atomically: true, encoding: .utf8)
        XCTAssertThrowsError(try LibraryBackupService.restore(preview, context: target.mainContext, cacheURL: nil))
    }

    @MainActor func testFailedSaveRollsBackModelsCacheAndSettings() throws {
        enum Failure: Error { case disk }
        let source = try container(), target = try container()
        let original = try book(), replacement = try book("Local title")
        defer { cleanup(original, replacement) }
        original.isBookCompleted = true; original.lastPosition = 20
        original.tracks[0].isCompleted = true
        source.mainContext.insert(original)
        let incoming = entry(original)
        source.mainContext.insert(incoming)
        source.mainContext.insert(ReadVocabularyWord(languageCode: "pl", normalizedForm: "zamek"))
        let suite = "BackupFailure.\(UUID())", defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(7.5, forKey: "learning.cooldown.level.1")
        let document = try LibraryBackupService.decode(LibraryBackupService.export(context: source.mainContext, cacheURL: nil).data)
        target.mainContext.insert(replacement)
        let local = entry(replacement)
        local.id = incoming.id; local.learningLevel = 1; local.userNote = "Local note"
        target.mainContext.insert(local)
        try target.mainContext.save()
        let cacheURL = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        let previousCache = Data("[]".utf8)
        try previousCache.write(to: cacheURL)
        defer { try? FileManager.default.removeItem(at: cacheURL) }
        let preview = try LibraryBackupService.preview(document, context: target.mainContext)
        XCTAssertThrowsError(try LibraryBackupService.restore(preview, context: target.mainContext,
            defaults: defaults, cacheURL: cacheURL, save: { _ in throw Failure.disk }))
        XCTAssertEqual(local.learningLevel, 1)
        XCTAssertEqual(local.userNote, "Local note")
        XCTAssertEqual(local.localSourceItemID, replacement.id)
        XCTAssertEqual(replacement.title, "Local title")
        XCTAssertFalse(replacement.isBookCompleted)
        XCTAssertFalse(replacement.tracks[0].isCompleted)
        XCTAssertEqual(replacement.lastPosition, 0)
        XCTAssertTrue(try ReadingKnowledge.words(context: target.mainContext).isEmpty)
        XCTAssertEqual(LearningCooldown.hours(level: 1, defaults: defaults), 7.5)
        XCTAssertEqual(try Data(contentsOf: cacheURL), previousCache)
        try target.mainContext.save()
    }

    /// iPhone → Android → iPhone: the event comes back on a whole millisecond, the nearest one, and must still be the
    /// same event.
    @MainActor func testActivityIdentityIgnoresSubMillisecondDateDifferences() throws {
        let source = try container(), target = try container()
        let original = try book(), replacement = try book()
        defer { cleanup(original, replacement) }
        let fine = Date(timeIntervalSince1970: 1_700_000_000.000_999_5)
        let rounded = Date(timeIntervalSince1970: 1_700_000_000.001)
        let id = UUID(), entryID = UUID()
        let record = ActivityRecord(id: id, language: "pl", date: fine, kind: "level", entryID: entryID,
                                    phrase: "zamek", translation: "замок", fromLevel: 1, toLevel: 2, origin: "round")
        source.mainContext.insert(original)
        source.mainContext.insert(UserActivityEvent(record))
        try source.mainContext.save()
        var document = try LibraryBackupService.decode(LibraryBackupService.export(context: source.mainContext, cacheURL: nil).data)
        document.activity = [ActivityRecord(id: id, language: "pl", date: rounded, kind: "level", entryID: entryID,
                                            phrase: "zamek", translation: "замок", fromLevel: 1, toLevel: 2, origin: "round")]
        target.mainContext.insert(replacement)
        var local = record; local.date = fine
        target.mainContext.insert(UserActivityEvent(local))
        try target.mainContext.save()
        let preview = try LibraryBackupService.preview(document, context: target.mainContext)
        XCTAssertNoThrow(try LibraryBackupService.restore(preview, context: target.mainContext, cacheURL: nil))
        var changed = document
        changed.activity = [ActivityRecord(id: id, language: "pl", date: rounded.addingTimeInterval(0.001), kind: "level",
                                           entryID: entryID, phrase: "zamek", translation: "замок", fromLevel: 1, toLevel: 2, origin: "round")]
        let conflicting = try LibraryBackupService.preview(changed, context: target.mainContext)
        XCTAssertThrowsError(try LibraryBackupService.restore(conflicting, context: target.mainContext, cacheURL: nil))
    }

    /// The file rounds every date to a millisecond. Restoring one's own backup must bring nothing new, and the next
    /// export must carry the same dates; a level event must stay on the date of its phrase, which is how undo finds it.
    @MainActor func testOwnBackupRestoresWithoutNewWordsAndWithoutMovingADate() throws {
        let suite = "OwnBackup.\(UUID())"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = try container(), clean = try container()
        defer { withExtendedLifetime((store, clean)) { } }
        let context = store.mainContext
        let item = try book(), twin = try book(); defer { cleanup(item, twin) }
        var random = SystemRandomNumberGenerator()
        func date() -> Date { Date(timeIntervalSinceReferenceDate: .random(in: 500_000_000...900_000_000, using: &random)) }
        item.createdAt = date(); item.lastPlayedAt = date()
        context.insert(item); clean.mainContext.insert(twin)
        for index in 0..<200 {
            let phrase = entry(item, text: "zamek\(index)")
            phrase.createdAt = date(); phrase.levelChangedAt = date(); phrase.translationUpdatedAt = date()
            context.insert(phrase)
            context.insert(UserActivityEvent(.init(language: "pl", date: phrase.levelChangedAt!, kind: "level",
                entryID: phrase.id, phrase: phrase.text, fromLevel: 1, toLevel: 3, origin: "practice")))
            ReadingKnowledge.insert(try ReadingKnowledge.encode(["słowo" + String(repeating: "a", count: index + 1)]),
                                    language: "pl", date: date(), context: context)
        }
        try context.save()
        func backup(_ context: ModelContext) throws -> LibraryBackupDocument {
            try LibraryBackupService.decode(LibraryBackupService.export(context: context, defaults: defaults, cacheURL: nil).data)
        }
        func restore(_ document: LibraryBackupDocument, _ context: ModelContext) throws {
            _ = try LibraryBackupService.restore(LibraryBackupService.preview(document, context: context),
                                                 context: context, defaults: defaults, cacheURL: nil)
        }
        func history(_ document: LibraryBackupDocument) throws -> [String: Date?] {
            let dictionary = try DictionaryTransferService.decode(document.dictionary)
            var dates: [String: Date?] = ["book": document.books[0].createdAt, "played": document.books[0].lastPlayedAt]
            for event in document.activity ?? [] { dates["event \(event.id)"] = event.date }
            for entry in dictionary.entries {
                dates["created \(entry.id)"] = entry.createdAt
                dates["level \(entry.id)"] = entry.levelChangedAt
                dates["translated \(entry.id)"] = entry.translation.updatedAt
            }
            for word in dictionary.readingVocabulary?.words ?? [] { dates["word \(word.normalizedForm)"] = word.firstLearnedAt }
            return dates
        }

        let first = try backup(context)
        try restore(first, context)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<ReadVocabularyBatch>()), 200)
        XCTAssertEqual(try history(backup(context)), try history(first))
        for _ in 0..<2 { try restore(first, clean.mainContext) }
        XCTAssertEqual(try clean.mainContext.fetchCount(FetchDescriptor<ReadVocabularyBatch>()), 200)
        XCTAssertEqual(try history(backup(clean.mainContext)), try history(first))
        for context in [context, clean.mainContext] {
            let events = try context.fetch(FetchDescriptor<UserActivityEvent>())
            let phrases = Dictionary(uniqueKeysWithValues: try context.fetch(FetchDescriptor<DictionaryEntry>()).map { ($0.id, $0) })
            XCTAssertEqual(events.count, 200)
            XCTAssertEqual(events.filter { phrases[$0.entryID!]?.levelChangedAt != $0.date }.count, 0)
        }
    }

    /// Android measures the same file up to half a millisecond longer (a frame for some MP3 files), so the position of
    /// a finished chapter can lie past the end here. It is the end of the chapter; a position further out is another file's.
    @MainActor func testFinishedChapterFromAPhoneThatMeasuresLongerFilesStaysFinished() throws {
        let suite = "Durations.\(UUID())"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        for (longer, accepted) in [(0.000_49, true), (0.072, true), (-0.000_49, true), (1.0, false)] {
            let source = try container(), target = try container()
            defer { withExtendedLifetime((source, target)) { } }
            let original = try book(), local = try book(); defer { cleanup(original, local) }
            original.tracks[0].duration += longer; original.tracks[1].duration += longer; original.duration += 2 * longer
            for index in 0..<2 {
                original.tracks[index].isCompleted = true
                original.tracks[index].lastPosition = original.tracks[index].duration
            }
            original.lastTrackID = "two"; original.lastPosition = original.duration; original.isBookCompleted = true
            source.mainContext.insert(original); target.mainContext.insert(local)
            try target.mainContext.save()
            let document = try LibraryBackupService.decode(
                LibraryBackupService.export(context: source.mainContext, defaults: defaults, cacheURL: nil).data)
            let preview = try LibraryBackupService.preview(document, context: target.mainContext)
            XCTAssertEqual(preview.canRestore, accepted, "longer by \(longer)")
            guard accepted, preview.canRestore else { continue }
            _ = try LibraryBackupService.restore(preview, context: target.mainContext, defaults: defaults, cacheURL: nil)
            XCTAssertEqual(local.tracks.map(\.lastPosition), [40, 60], "longer by \(longer)")
            XCTAssertEqual(local.lastPosition, 100, "longer by \(longer)")
            XCTAssertTrue(local.isBookCompleted && local.tracks.allSatisfy(\.isCompleted))
        }
    }

    @MainActor func testUnfinishedPositionsAreKeptAndForeignPositionsAreRejected() throws {
        let local = try book(); defer { cleanup(local) }
        let saved = LibraryBackupDocument.Book(id: UUID(), fingerprint: "", title: "Book", createdAt: .now, sourceLanguage: "pl",
            lastPosition: 52, lastTrackID: "two", isCompleted: false, migrationVersion: 0, parts: [],
            tracks: [.init(id: "one", lastPosition: 39.95, isCompleted: false), .init(id: "two", lastPosition: 12, isCompleted: true)])
        let kept = try XCTUnwrap(LibraryBackupService.aligned(saved, to: local))
        XCTAssertEqual(kept.tracks.map(\.lastPosition), [39.95, 12])
        XCTAssertEqual(kept.lastPosition, 52)
        var past = saved; past.tracks[0].lastPosition = 40.000_4
        XCTAssertEqual(LibraryBackupService.aligned(past, to: local)?.tracks[0].lastPosition, 40)
        var foreignTrack = saved; foreignTrack.tracks[0].lastPosition = 41
        var foreignBook = saved; foreignBook.lastPosition = 101
        var otherOrder = saved; otherOrder.tracks.reverse()
        var foreignPart = saved; foreignPart.parts = [.init(start: 0, end: 100.2)]
        for (index, foreign) in [foreignTrack, foreignBook, otherOrder, foreignPart].enumerated() {
            XCTAssertNil(LibraryBackupService.aligned(foreign, to: local), "case \(index)")
        }
    }

    @MainActor func testTheLastPartOfABookWithoutTracksEndsWhereTheFileEndsHere() throws {
        let local = LearningItem(id: UUID(), title: "Legacy", mediaKind: "audio", mediaFilename: "media.m4a",
            transcriptFilename: "transcript.srt", duration: 100, segments: [])
        let first = LearningPart(start: 0, end: 50, isCompleted: true, lastPosition: 50)
        let last = LearningPart(start: 50, end: 100.000_4, isCompleted: true, lastPosition: 100.000_4)
        let saved = LibraryBackupDocument.Book(id: UUID(), fingerprint: "", title: "Legacy", createdAt: .now, sourceLanguage: "pl",
            lastPosition: 100.000_4, lastTrackID: nil, isCompleted: true, migrationVersion: 0, parts: [first, last], tracks: [])
        let restored = try XCTUnwrap(LibraryBackupService.aligned(saved, to: local))
        XCTAssertEqual(restored.parts, [first, .init(id: last.id, start: 50, end: 100, isCompleted: true, lastPosition: 100)])
        XCTAssertEqual(restored.lastPosition, 100)
    }

    func testPreviewDateFollowsTheInterfaceLanguage() throws {
        let date = Date(timeIntervalSince1970: 1_798_070_400), utc = try XCTUnwrap(TimeZone(identifier: "UTC"))
        XCTAssertTrue(LibraryBackupView.previewDate(date, language: "ru", timeZone: utc).contains("дек"))
        XCTAssertTrue(LibraryBackupView.previewDate(date, language: "pl", timeZone: utc).contains("gru"))
        XCTAssertTrue(LibraryBackupView.previewDate(date, language: "en", timeZone: utc).contains("Dec"))
    }

    /// Every message a backup or a dictionary import can fail with is shown in the interface language.
    @MainActor func testBackupErrorsAreShownInTheInterfaceLanguage() throws {
        let stored = UserDefaults.standard.string(forKey: AppLanguage.key)
        UserDefaults.standard.set("ru", forKey: AppLanguage.key)
        defer { UserDefaults.standard.set(stored, forKey: AppLanguage.key) }
        func shown(_ body: () throws -> Void) -> String {
            do { try body(); return "no error" } catch { return AppLanguage.text(error.localizedDescription) }
        }
        let file = FileManager.default.temporaryDirectory.appending(path: "\(UUID()).json")
        XCTAssertEqual(shown { _ = try LibraryBackupView.read(file) }, "Не удалось прочитать резервную копию.")
        XCTAssertEqual(shown { _ = try LibraryBackupView.header(Data("garbage".utf8)) },
                       "Неподдерживаемый формат или версия резервной копии библиотеки.")
        XCTAssertEqual(shown { _ = try LibraryBackupService.decode(Data("{}".utf8)) },
                       "Файл не удалось разобрать как резервную копию библиотеки.")
        XCTAssertEqual(shown { _ = try DictionaryTransferService.decode(Data("{}".utf8)) }, "Не удалось прочитать файл словаря.")

        let store = try container(), empty = try container()
        defer { withExtendedLifetime((store, empty)) { } }
        let item = try book("Lalka"); defer { cleanup(item) }
        item.tracks[0].lastPosition = 39
        store.mainContext.insert(item)
        let phrase = entry(item)
        store.mainContext.insert(phrase)
        let event = UserActivityEvent(.init(language: "pl", date: .now, kind: "time", seconds: 5))
        store.mainContext.insert(event)
        let document = try LibraryBackupService.decode(LibraryBackupService.export(context: store.mainContext, cacheURL: nil).data)
        event.language = "en"
        XCTAssertEqual(shown {
            _ = try LibraryBackupService.restore(LibraryBackupService.preview(document, context: store.mainContext),
                                                 context: store.mainContext, cacheURL: nil)
        }, "История занятий в копии противоречит истории на этом устройстве.")
        phrase.text = "inny"
        item.tracks[0].duration = 30
        XCTAssertEqual(try LibraryBackupService.preview(document, context: store.mainContext).issues, [
            "Lalka: сохранённые позиции не подходят к этому изданию",
            "Другая запись словаря с тем же идентификатором: zamek"
        ])
        XCTAssertEqual(try LibraryBackupService.preview(document, context: empty.mainContext).issues,
                       ["Lalka: сначала импортируйте эту книгу"])
        phrase.learningLevel = 9
        XCTAssertEqual(shown { _ = try DictionaryTransferService.export(entries: [phrase], includeContext: false) },
                       "Некорректная запись словаря \(phrase.id.uuidString): неверный уровень изучения")
    }

    @MainActor func testLegacyPartsAndEmptyLibraryRoundTrip() throws {
        let source = try container(), target = try container()
        let original = LearningItem(id: UUID(), title: "Legacy", mediaKind: "audio", mediaFilename: "media.m4a",
            transcriptFilename: "transcript.srt", duration: 100,
            segments: [.init(start: 0, end: 100, text: "Tekst")],
            parts: [.init(start: 0, end: 50, isCompleted: true, lastPosition: 50), .init(start: 50, end: 100, lastPosition: 75)])
        let replacement = LearningItem(id: UUID(), title: "Renamed", mediaKind: "audio", mediaFilename: "media.m4a",
            transcriptFilename: "transcript.srt", duration: 100, segments: original.segments)
        defer { cleanup(original, replacement) }
        for item in [original, replacement] {
            let root = MediaImportService.directory(for: item.id)
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
            try Data(repeating: 3, count: 100).write(to: root.appending(path: "media.m4a"))
        }
        original.lastPosition = 75; source.mainContext.insert(original); target.mainContext.insert(replacement)
        let document = try LibraryBackupService.decode(LibraryBackupService.export(context: source.mainContext, cacheURL: nil).data)
        let preview = try LibraryBackupService.preview(document, context: target.mainContext)
        _ = try LibraryBackupService.restore(preview, context: target.mainContext, cacheURL: nil)
        XCTAssertEqual(replacement.parts, original.parts)
        XCTAssertEqual(replacement.readingProgress, 0.5)
        let empty = try container()
        let emptyDocument = try LibraryBackupService.decode(LibraryBackupService.export(context: empty.mainContext, cacheURL: nil).data)
        XCTAssertTrue(emptyDocument.books.isEmpty)
        XCTAssertTrue(try LibraryBackupService.preview(emptyDocument, context: empty.mainContext).canRestore)
    }

    @MainActor func testMalformedBackupsFailValidationBeforeMutation() throws {
        let source = try container()
        let item = try book(); defer { cleanup(item) }
        source.mainContext.insert(item)
        let data = try LibraryBackupService.export(context: source.mainContext, cacheURL: nil).data
        var object = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        object["schemaVersion"] = 999
        XCTAssertThrowsError(try LibraryBackupService.decode(JSONSerialization.data(withJSONObject: object)))
        object["schemaVersion"] = 1
        var settings = try XCTUnwrap(object["settings"] as? [String: Any])
        settings["cooldowns"] = [-1, 2, 3]; object["settings"] = settings
        XCTAssertThrowsError(try LibraryBackupService.decode(JSONSerialization.data(withJSONObject: object)))
        settings["cooldowns"] = [1, 2, 3]
        settings["interfaceLanguage"] = "de"; object["settings"] = settings
        XCTAssertThrowsError(try LibraryBackupService.decode(JSONSerialization.data(withJSONObject: object)))
        settings.removeValue(forKey: "interfaceLanguage"); object["settings"] = settings
        XCTAssertNoThrow(try LibraryBackupService.decode(JSONSerialization.data(withJSONObject: object)))
    }

    @MainActor func testOlderBackupWithModelAndPromptSettingsStillDecodes() throws {
        let source = try container()
        let data = try LibraryBackupService.export(context: source.mainContext, cacheURL: nil).data
        var object = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        var settings = try XCTUnwrap(object["settings"] as? [String: Any])
        XCTAssertEqual(Set(settings.keys).intersection(["model", "reasoningEffort", "translationPrompt", "wordPrompt"]), [])
        settings["model"] = "gpt-5-mini"; settings["reasoningEffort"] = "minimal"
        settings["translationPrompt"] = "Old prompt"; settings["wordPrompt"] = "Old word prompt"
        settings["cloudEnabled"] = true; object["settings"] = settings
        let document = try LibraryBackupService.decode(JSONSerialization.data(withJSONObject: object))
        XCTAssertEqual(document.settings.cooldowns.count, 3)
    }

    func testRunningCacheActorSeesImportedExplanations() async throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let cache = WordExplanationCache(directory: directory)
        let key = String(repeating: "b", count: 64)
        let missing = await cache.value(for: key)
        XCTAssertNil(missing)
        let value = WordExplanation(definition: "Meaning", meaningInContext: "Here", examples: [.init(phrase: "Sentence", translation: "Перевод")])
        try WordExplanationCache.restoreRecords([.init(key: key, value: value)], at: directory.appending(path: "WordExplanations-v1.json"))
        let restored = await cache.value(for: key)
        XCTAssertEqual(restored, value)
    }
}

extension LibraryBackupTests {
    @MainActor func testMultilingualOrphanEntriesCheckpointsAndPreferencesRoundTripTogether() throws {
        let source = try container(), target = try container()
        let sourceSuite = "MultiBackupSource.\(UUID())", targetSuite = "MultiBackupTarget.\(UUID())"
        let sourceDefaults = try XCTUnwrap(UserDefaults(suiteName: sourceSuite))
        let targetDefaults = try XCTUnwrap(UserDefaults(suiteName: targetSuite))
        defer { sourceDefaults.removePersistentDomain(forName: sourceSuite); targetDefaults.removePersistentDomain(forName: targetSuite) }
        let book = LearningItem(id: UUID(), title: "Deleted source", mediaKind: "audio", mediaFilename: "", transcriptFilename: "", duration: 0, segments: [])
        var expected: [String: LearningRoundState] = [:]
        for language in ["en-US", "pl"] {
            book.sourceLanguageCode = language
            let entry = DictionaryEntry(text: "same", item: book, segmentIndex: nil)
            entry.translationText = "перевод"; entry.translationStatus = .ready
            source.mainContext.insert(entry)
            let code = SourceLanguage.canonical(language)
            var round = LearningRoundState(selection: .five, selectedIDs: [entry.id], sourceLanguage: code)
            round.recordAnswer(entryID: entry.id, presentationID: round.currentPresentationID, right: false)
            expected[code] = round
            LearningRoundCheckpoint.save(round, defaults: sourceDefaults)
        }
        sourceDefaults.set("en", forKey: SourceLanguage.activeKey)
        sourceDefaults.set("it", forKey: SourceLanguage.importKey)
        let file = try LibraryBackupService.export(context: source.mainContext, defaults: sourceDefaults, cacheURL: nil)
        let document = try LibraryBackupService.decode(file.data)
        XCTAssertEqual(document.rounds?.count, 2)
        let preview = try LibraryBackupService.preview(document, context: target.mainContext)
        XCTAssertTrue(preview.canRestore)
        _ = try LibraryBackupService.restore(preview, context: target.mainContext, defaults: targetDefaults, cacheURL: nil)
        let entries = try target.mainContext.fetch(FetchDescriptor<DictionaryEntry>())
        XCTAssertEqual(entries.count, 2)
        XCTAssertEqual(Set(entries.map(\.sourceLanguageCode)), ["en-US", "pl"])
        for code in ["en", "pl"] {
            XCTAssertEqual(LearningRoundCheckpoint.load(language: code, entries: entries, defaults: targetDefaults), expected[code])
        }
        XCTAssertEqual(targetDefaults.string(forKey: SourceLanguage.activeKey), "en")
        XCTAssertEqual(targetDefaults.string(forKey: SourceLanguage.importKey), "it")
    }
}
