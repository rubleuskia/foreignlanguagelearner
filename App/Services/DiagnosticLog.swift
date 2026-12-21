import Foundation
import OSLog

/// Only typed diagnostic metadata is accepted: never tokens, selected text or responses.
actor DiagnosticLog {
    struct Entry: Codable, Sendable {
        var timestamp = Date()
        let event: String
        var error: ContextAnalysisError? = nil
        var requestID: UUID? = nil
        var httpStatus: Int? = nil
        /// The backend's error code, such as `ADMISSION_UNAVAILABLE`.
        var serverCode: String? = nil
    }

    static let shared = DiagnosticLog()
    private let fileURL: URL
    private let maximumEntries: Int
    private let logger = Logger(subsystem: "com.rubleuskia.foreignlanguagelearner", category: "Diagnostics")

    init(fileURL: URL = URL.applicationSupportDirectory.appending(path: "Diagnostics/context-log.json"),
         maximumEntries: Int = 200) {
        self.fileURL = fileURL
        self.maximumEntries = max(1, maximumEntries)
    }

    func record(_ entry: Entry) {
        do {
            var entries = try readEntries()
            entries.append(entry)
            entries = Array(entries.suffix(maximumEntries))
            try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(),
                                                    withIntermediateDirectories: true)
            try encoded(entries).write(to: fileURL, options: [.atomic])
        } catch {
            logger.error("Could not persist diagnostic log: \(String(describing: type(of: error)), privacy: .public)")
        }
    }

    func export() throws -> Data { try encoded(readEntries()) }

    private func readEntries() throws -> [Entry] {
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return [] }
        // A log written by another build (for example with an error code that no longer exists) is diagnostic data only:
        // start a new one instead of losing every later entry.
        return (try? JSONDecoder().decode([Entry].self, from: Data(contentsOf: fileURL))) ?? []
    }

    private func encoded(_ entries: [Entry]) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return try encoder.encode(entries)
    }
}
