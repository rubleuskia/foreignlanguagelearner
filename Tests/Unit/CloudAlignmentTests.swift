import Foundation
import XCTest
import ZIPFoundation
@testable import ForeignLanguageLearner

final class CloudAlignmentTests: XCTestCase {
    private func directory() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }
    func testUnsupportedFormatAndOversizeRejectedBeforeCopy() throws {
        let root = try directory()
        defer { try? FileManager.default.removeItem(at: root) }
        let unsupported = root.appending(path: "text.pdf")
        try Data("text".utf8).write(to: unsupported)
        XCTAssertThrowsError(try CloudAlignmentFiles.stage(unsupported, audio: false, directory: root))
        let audio = root.appending(path: "large.mp3")
        FileManager.default.createFile(atPath: audio.path, contents: nil)
        let handle = try FileHandle(forWritingTo: audio)
        try handle.truncate(atOffset: UInt64(CloudAlignmentFiles.maximumBytes + 1)); try handle.close()
        XCTAssertThrowsError(try CloudAlignmentFiles.stage(audio, audio: true, directory: root))
    }
    /// The only bound on the size is the service's own, 2 GB for the archive; the old 100 MB is gone.
    func testAudioIsAcceptedUpToTheSizeTheServiceTakes() throws {
        useInterfaceLanguage("en")
        XCTAssertEqual(CloudAlignmentFiles.maximumBytes, 2_000_000_000)
        let root = try directory()
        defer { try? FileManager.default.removeItem(at: root) }
        func audio(_ name: String, bytes: Int) throws -> URL {
            let url = root.appending(path: name)
            FileManager.default.createFile(atPath: url.path, contents: nil)
            let handle = try FileHandle(forWritingTo: url)
            try handle.truncate(atOffset: UInt64(bytes)); try handle.close()
            return url
        }
        let staged = try CloudAlignmentFiles.stage(try audio("long.mp3", bytes: 100_000_001), audio: true, directory: root).name
        XCTAssertEqual(try root.appending(path: staged).resourceValues(forKeys: [.fileSizeKey]).fileSize, 100_000_001)
        XCTAssertThrowsError(try CloudAlignmentFiles.stage(try audio("huge.mp3", bytes: 2_000_000_001), audio: true, directory: root)) {
            XCTAssertEqual($0.localizedDescription, "Audio must be between 1 byte and 2 GB.")
        }
        XCTAssertEqual(CloudAlignmentService.message(for: "INPUT_TOO_LARGE"), "Audio and text together exceed 2 GB. Choose smaller files.")
        // The whole archive goes up in one request, which must not end before a slow connection (1 Mbit/s) has sent it.
        XCTAssertGreaterThanOrEqual(CloudAlignmentService.uploadTimeout, TimeInterval(CloudAlignmentFiles.maximumBytes) * 8 / 1_000_000)
    }
    /// The service learns the length of the audio only after decoding it, so the book fails after it was accepted.
    func testABookLongerThanTheHoursLeftIsExplained() throws {
        useInterfaceLanguage("en")
        let failed = try JSONDecoder().decode(CloudAlignmentJob.self, from: Data("""
            {"job_id":"j","title":"Book","language":"pl","status":"failed","progress":20,"error_code":"ALIGNMENT_HOURS_LIMIT"}
            """.utf8))
        XCTAssertEqual(CloudAlignmentService.message(for: try XCTUnwrap(failed.error_code)),
                       "This book is longer than the synchronization hours left this month. New hours start on the 1st.")
        useInterfaceLanguage("ru")
        XCTAssertEqual(CloudAlignmentService.message(for: "ALIGNMENT_HOURS_LIMIT"),
                       "Эта книга длиннее, чем осталось часов синхронизации в этом месяце. Новые появятся 1-го числа.")
        useInterfaceLanguage("pl")
        XCTAssertEqual(CloudAlignmentService.message(for: "DOWNLOAD_LIMIT_REACHED"), "Osiągnięto dzisiejszy limit pobierania. Spróbuj jutro.")
    }
    @MainActor func testSeveralAudioFilesAreOrderedByNameAndPackedWithTheText() async throws {
        let root = try directory()
        defer { try? FileManager.default.removeItem(at: root) }
        let inputs = root.appending(path: "picked"), drafts = root.appending(path: "draft")
        try FileManager.default.createDirectory(at: inputs, withIntermediateDirectories: true)
        let urls = ["10.mp3", "2.mp3", "1.mp3"].map { inputs.appending(path: $0) }
        for url in urls { try Data(url.lastPathComponent.utf8).write(to: url) }
        let text = inputs.appending(path: "My book.txt")
        try Data("A long book".utf8).write(to: text)
        let model = CloudAlignmentModel(directory: drafts)
        await model.selectAudio(urls)
        XCTAssertFalse(model.canSubmit)
        await model.selectText(text)
        XCTAssertNil(model.error)
        XCTAssertEqual(model.draft.audio.map(\.name), ["1.mp3", "2.mp3", "10.mp3"])
        XCTAssertEqual(model.draft.title, "My book")
        XCTAssertTrue(model.canSubmit)
        let staged = model.draft.audio.map(\.file)
        let package = try CloudAlignmentFiles.package(audio: staged, text: try XCTUnwrap(model.draft.text), directory: drafts)
        XCTAssertGreaterThan(package.bytes, 0); XCTAssertEqual(package.sha256.count, 64)
        let output = try Archive(url: drafts.appending(path: "input.zip"), accessMode: .read)
        func content(_ name: String) throws -> Data {
            var data = Data()
            _ = try output.extract(try XCTUnwrap(output[name])) { data.append($0) }
            return data
        }
        XCTAssertEqual(String(data: try content("audio-0001.mp3"), encoding: .utf8), "2.mp3")
        let manifest = try XCTUnwrap(JSONSerialization.jsonObject(with: content("input.json")) as? [String: Any])
        XCTAssertEqual(manifest["text"] as? String, "text.txt")
        XCTAssertEqual(manifest["audio"] as? [String], ["audio-0000.mp3", "audio-0001.mp3", "audio-0002.mp3"])
        // Choosing again replaces the staged copies.
        await model.selectAudio([urls[2]])
        XCTAssertEqual(model.draft.audio.count, 1)
        for file in staged { XCTAssertFalse(FileManager.default.fileExists(atPath: drafts.appending(path: file).path)) }
    }
    /// R3-PAR-06: a title taken from the text file follows the next chosen file; a typed one stays.
    @MainActor func testTheTitleFollowsTheTextFileUntilItIsTyped() async throws {
        let root = try directory()
        defer { try? FileManager.default.removeItem(at: root) }
        let first = root.appending(path: "Alpha.txt"), second = root.appending(path: "Beta.txt")
        for url in [first, second] { try Data("A long book".utf8).write(to: url) }
        let drafts = root.appending(path: "draft"), model = CloudAlignmentModel(directory: drafts)
        await model.selectText(first)
        XCTAssertEqual(model.draft.title, "Alpha")
        // The file is replaced after the app was closed and opened again.
        let reopened = CloudAlignmentModel(directory: drafts)
        await reopened.selectText(second)
        XCTAssertEqual(reopened.draft.title, "Beta")
        reopened.draft.title = "My own title"
        await reopened.selectText(first)
        XCTAssertEqual(reopened.draft.title, "My own title")
    }

    /// R3-IOS1-03
    func testADamagedEPUBIsExplainedInTheInterfaceLanguage() throws {
        useInterfaceLanguage("ru")
        let root = try directory()
        defer { try? FileManager.default.removeItem(at: root) }
        let epub = root.appending(path: "book.epub")
        try Data("This is not an archive".utf8).write(to: epub)
        XCTAssertThrowsError(try CloudAlignmentFiles.stage(epub, audio: false, directory: root)) {
            XCTAssertEqual($0.localizedDescription, "Некорректный файл EPUB.")
        }
    }

    func testArchivesAreNotAcceptedAsAudio() throws {
        let root = try directory()
        defer { try? FileManager.default.removeItem(at: root) }
        let zip = root.appending(path: "tracks.zip")
        try Data("PK".utf8).write(to: zip)
        XCTAssertThrowsError(try CloudAlignmentFiles.stage(zip, audio: true, directory: root))
    }
    @MainActor func testDraftAndRemoteStatusSurviveModelRecreation() throws {
        let root = try directory()
        defer { try? FileManager.default.removeItem(at: root) }
        let model = CloudAlignmentModel(directory: root)
        model.draft.title = "Book"; model.draft.audio = [.init(file: "saved.mp3", name: "Chapter.mp3", sha256: "00")]; model.draft.text = "saved.txt"
        model.draft.job = CloudAlignmentJob(job_id: "saved-id", title: "Book", language: "en",
            status: "aligning", progress: 35, error_code: nil)
        try model.save()
        let restored = CloudAlignmentModel(directory: root)
        XCTAssertEqual(restored.draft.job?.status, "aligning")
        XCTAssertEqual(restored.draft.audio, model.draft.audio)
        XCTAssertEqual(restored.draft.key, model.draft.key)
        XCTAssertTrue(restored.locked)
    }

    func testBusyServersShowTheQueuePlaceAndTheTimeLeft() throws {
        // UI tests can persist Russian; these assertions exercise the English texts.
        let previousLanguage = UserDefaults.standard.string(forKey: AppLanguage.key)
        UserDefaults.standard.set("en", forKey: AppLanguage.key)
        defer {
            if let previousLanguage { UserDefaults.standard.set(previousLanguage, forKey: AppLanguage.key) }
            else { UserDefaults.standard.removeObject(forKey: AppLanguage.key) }
        }
        let busy = try JSONDecoder().decode(CloudAlignmentJob.self, from: Data("""
            {"job_id":"j","title":"Book","language":"pl","status":"queued","progress":5,"attempts":0,
             "queue_position":3,"workers_busy":true,"remaining_seconds":4800}
            """.utf8))
        XCTAssertEqual(busy.statusText, "All alignment servers are busy. Your book is #3 in the queue.")
        XCTAssertEqual(busy.remainingText, "About 1 hr, 20 min left")
        XCTAssertEqual(busy.statusLine, "All alignment servers are busy. Your book is #3 in the queue. · About 1 hr, 20 min left")
        var waiting = busy; waiting.workers_busy = false
        XCTAssertEqual(waiting.statusText, "Waiting in queue: #3")
        waiting.queue_position = 1
        XCTAssertEqual(waiting.statusText, "Waiting in queue")
        // Jobs from a server without estimates, and finished jobs, show no time.
        let old = CloudAlignmentJob(job_id: "o", title: "Book", language: "pl", status: "aligning", progress: 40, error_code: nil)
        XCTAssertNil(old.remainingText)
        XCTAssertEqual(old.statusLine, "Aligning book")
        let done = CloudAlignmentJob(job_id: "d", title: "Book", language: "pl", status: "succeeded", progress: 100, error_code: nil,
                                     remaining_seconds: 30)
        XCTAssertNil(done.remainingText)
        XCTAssertEqual(CloudAlignmentJob.duration(5), "1 min")
        XCTAssertEqual(CloudAlignmentJob.duration(27 * 3600 + 3599), "1 day, 4 hr")
    }
}
