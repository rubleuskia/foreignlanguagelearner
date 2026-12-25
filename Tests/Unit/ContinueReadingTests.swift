import SwiftData
import XCTest
@testable import ForeignLanguageLearner

/// R4-IOS2-05: "Continue reading" offers only a book that somebody read. The same rule is written in the Android app.
final class ContinueReadingTests: XCTestCase {
    /// A book as a download and an import leave it: the first chapter is already the last one.
    private func downloaded(_ title: String = "Book") -> LearningItem {
        LearningItem(id: UUID(), title: title, mediaKind: "audio", mediaFilename: "", transcriptFilename: "book.txt",
                     duration: 100, segments: [], tracks: [
                        .init(id: "one", title: "One", mediaFilename: "one.m4a", duration: 40),
                        .init(id: "two", title: "Two", mediaFilename: "two.m4a", duration: 60)
                     ], lastTrackID: "one")
    }

    func testADownloadedBookNobodyOpenedIsNotOffered() {
        XCTAssertNil(LearningItem.continueReading(in: [downloaded()]))
        XCTAssertNil(LearningItem.continueReading(in: []))
    }

    func testAnyTraceOfReadingIsEnough() {
        let traces: [(String, (LearningItem) -> Void)] = [
            ("opened", { $0.lastPlayedAt = .now }),
            ("position in the book", { $0.lastPosition = 12 }),
            ("position in a chapter", { $0.tracks[1].lastPosition = 12 }),
            ("place in the text", { $0.readingPlace = 0 }),
            ("read chapter", { $0.tracks[0].isCompleted = true })
        ]
        for (name, leave) in traces {
            let item = downloaded(), untouched = downloaded()
            leave(item)
            XCTAssertEqual(LearningItem.continueReading(in: [untouched, item])?.id, item.id, name)
        }
    }

    func testAFinishedBookIsNotOffered() {
        let finished = downloaded(), chapterByChapter = downloaded()
        finished.lastPlayedAt = .now; finished.isBookCompleted = true
        chapterByChapter.lastPlayedAt = .now
        for index in chapterByChapter.tracks.indices { chapterByChapter.tracks[index].isCompleted = true }
        XCTAssertNil(LearningItem.continueReading(in: [finished, chapterByChapter]))
    }

    func testTheBookOpenedLastComesFirstThenTheNewestWithAPlace() {
        let newest = downloaded("Newest"), earlier = downloaded("Earlier"), latest = downloaded("Latest"), oldest = downloaded("Oldest")
        newest.lastPosition = 5; oldest.lastPosition = 50
        XCTAssertEqual(LearningItem.continueReading(in: [newest, oldest])?.title, "Newest")
        earlier.lastPlayedAt = Date(timeIntervalSince1970: 100)
        latest.lastPlayedAt = Date(timeIntervalSince1970: 200)
        XCTAssertEqual(LearningItem.continueReading(in: [newest, earlier, latest, oldest])?.title, "Latest")
    }

    /// A book downloaded again on a new phone is offered after its backup is restored if it was read, and only then.
    @MainActor func testARestoredBookIsOfferedIfItWasRead() throws {
        for read in [true, false] {
            let schema = Schema([LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self, ReadVocabularyBatch.self, UserActivityEvent.self])
            let store = try ModelContainer(for: schema, configurations: [.init(schema: schema, isStoredInMemoryOnly: true)])
            defer { withExtendedLifetime(store) { } }
            let item = downloaded(), directory = MediaImportService.directory(for: item.id)
            defer { try? FileManager.default.removeItem(at: directory) }
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            for name in ["book.txt", "one.m4a", "two.m4a"] { try Data(name.utf8).write(to: directory.appending(path: name)) }
            store.mainContext.insert(item)
            let opened = Date(timeIntervalSince1970: 1_234)
            if read { item.lastPlayedAt = opened }
            let document = try LibraryBackupService.decode(LibraryBackupService.export(context: store.mainContext, cacheURL: nil).data)
            item.lastPlayedAt = nil
            XCTAssertNil(LearningItem.continueReading(in: [item]))
            _ = try LibraryBackupService.restore(LibraryBackupService.preview(document, context: store.mainContext),
                                                 context: store.mainContext, cacheURL: nil)
            XCTAssertEqual(LearningItem.continueReading(in: [item])?.lastPlayedAt, read ? opened : nil)
        }
    }
}
