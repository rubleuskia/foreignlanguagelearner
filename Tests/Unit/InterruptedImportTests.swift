import AVFoundation
import SwiftData
import XCTest
@testable import ForeignLanguageLearner

/// R2-IOS1-01: what an import leaves behind when the app is killed in the middle of it. "Killed" is a state on disk that
/// no import of this process owns; the recovery at launch removes it.
@MainActor final class InterruptedImportTests: XCTestCase {
    private let manager = FileManager.default
    private var cleanup: [URL] = []

    override func tearDown() async throws {
        for url in cleanup { try? manager.removeItem(at: url) }
        cleanup = []
    }

    private func context() throws -> ModelContext {
        ModelContext(try ModelContainer(for: Schema(ProfileSession.schema),
                                        configurations: ModelConfiguration(isStoredInMemoryOnly: true)))
    }

    private func staging(_ id: UUID) throws -> URL {
        let directory = BookImportService.stagingRoot.appending(path: id.uuidString)
        cleanup.append(directory)
        try manager.createDirectory(at: directory.appending(path: "book"), withIntermediateDirectories: true)
        try Data("audio".utf8).write(to: directory.appending(path: "book/one.mp3"))
        return directory
    }

    private func journal(_ data: Data, id: UUID, root: URL) throws -> URL {
        try manager.createDirectory(at: root, withIntermediateDirectories: true)
        let url = root.appending(path: "\(id.uuidString).json")
        cleanup.append(url)
        try data.write(to: url)
        return url
    }

    func testRecoveryRemovesTheStagedFilesOfAnImportKilledBeforeItsJournal() throws {
        let orphan = try staging(UUID())
        try LibraryRecoveryService.recover(context: context())
        XCTAssertFalse(manager.fileExists(atPath: orphan.path), "Files of an interrupted import stay on disk forever")
    }

    func testRecoveryKeepsTheFilesOfAnImportInProgress() async throws {
        let text = manager.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        cleanup.append(text)
        try Data("A small story.".utf8).write(to: text)
        let service = BookImportService()
        let preview = try await service.previewFiles(audio: nil, text: text)
        try LibraryRecoveryService.recover(context: context())
        // The import goes on after the recovery and still finds its files.
        let prepared = try await service.prepare(preview, title: "Story", orderedTracks: [],
            transcriptPath: preview.selectedTranscript, externalTranscript: nil)
        XCTAssertTrue(manager.fileExists(atPath: prepared.stagedBookDirectory.path))
        await service.cancel(preview)
        XCTAssertFalse(manager.fileExists(atPath: prepared.stagedBookDirectory.path))
    }

    func testRecoveryKeepsAPublishedImportUntilItIsSaved() async throws {
        let text = manager.temporaryDirectory.appending(path: "\(UUID().uuidString).txt")
        cleanup.append(text)
        try Data("A small story.".utf8).write(to: text)
        let service = BookImportService()
        let preview = try await service.previewFiles(audio: nil, text: text)
        let prepared = try await service.prepare(preview, title: "Story", orderedTracks: [],
            transcriptPath: preview.selectedTranscript, externalTranscript: nil)
        try await service.movePreparedToLibrary(prepared)
        let final = MediaImportService.directory(for: prepared.itemID)
        cleanup.append(final)
        try LibraryRecoveryService.recover(context: context())
        XCTAssertTrue(manager.fileExists(atPath: final.path), "The book is in the library folder and is about to be saved")
        await service.rollback(prepared)
        XCTAssertFalse(manager.fileExists(atPath: final.path))
    }

    /// A journal the recovery could not read (the device is locked, the file is damaged) still owns its files.
    func testRecoveryKeepsFilesNamedByAnUnreadableJournal() throws {
        let transaction = UUID()
        let owned = try staging(transaction)
        let url = try journal(Data("damaged".utf8), id: transaction, root: ImportJournal.root)
        try LibraryRecoveryService.recover(context: context())
        XCTAssertTrue(manager.fileExists(atPath: owned.path))
        XCTAssertTrue(manager.fileExists(atPath: url.path))
        // A resource journal names its staging folder inside, so while one is unreadable nothing is removed.
        try manager.removeItem(at: url)
        let resource = try journal(Data("damaged".utf8), id: UUID(), root: BookResourceJournal.root)
        try LibraryRecoveryService.recover(context: context())
        XCTAssertTrue(manager.fileExists(atPath: owned.path))
        try manager.removeItem(at: resource)
        try LibraryRecoveryService.recover(context: context())
        XCTAssertFalse(manager.fileExists(atPath: owned.path))
    }

    /// The same defect one screen away: audio or video with subtitles is copied straight into the library folder.
    func testRecoveryRemovesAnUnsavedImportOfAudioWithSubtitles() async throws {
        let source = manager.temporaryDirectory.appending(path: UUID().uuidString)
        try manager.createDirectory(at: source, withIntermediateDirectories: true)
        cleanup.append(source)
        let media = source.appending(path: "media.wav"), transcript = source.appending(path: "one.srt")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 8000, channels: 1))
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 8000))
        buffer.frameLength = 8000
        do { let file = try AVAudioFile(forWriting: media, settings: format.settings); try file.write(from: buffer) }
        try Data("1\n00:00:00,000 --> 00:00:01,000\nKot\n".utf8).write(to: transcript)

        let imported = try await MediaImportService().importFiles(media: media, transcript: transcript)
        let directory = MediaImportService.directory(for: imported.id)
        cleanup.append(directory)
        cleanup.append(ImportJournal.url(for: imported.id))
        try LibraryRecoveryService.recover(context: context())
        XCTAssertTrue(manager.fileExists(atPath: directory.path), "The import is still going on in this process")
        XCTAssertTrue(manager.fileExists(atPath: ImportJournal.url(for: imported.id).path),
                      "Without a journal a killed import leaves its media in the library folder forever")
    }
}
