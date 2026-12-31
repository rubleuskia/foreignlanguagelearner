import CryptoKit
import SwiftUI

protocol WordExplanationServing: Sendable {
    func explain(_ input: WordExplanationInput) async throws -> WordExplanation
}

actor WordExplanationCache {
    struct Record: Codable, Sendable {
        let key: String
        let value: WordExplanation
        /// When the answer was kept. Not in a library backup: a restored answer is as good as a new one.
        var savedAt: Date? = nil
    }
    /// About two megabytes. The term of an answer ends its life, not the number of words looked up.
    private static let maximumRecords = 2_000
    /// What the format of the library backup holds.
    private static let maximumBackupRecords = 200
    private var records: [Record] = []
    private let file: URL?

    /// Not in Caches, which the system empties when it needs room: these answers are paid for.
    static var directory: URL? { FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first }

    static var defaultFile: URL? {
        directory?.appendingPathComponent("WordExplanations-v1.json")
    }

    nonisolated static func backupRecords(at file: URL?) throws -> [Record] {
        guard let file, FileManager.default.fileExists(atPath: file.path) else { return [] }
        return try valid(JSONDecoder().decode([Record].self, from: Data(contentsOf: file)))
            .suffix(maximumBackupRecords).map { Record(key: $0.key, value: $0.value) }
    }

    private static func valid(_ records: [Record], now: Date = .now) -> [Record] {
        let oldest = AnswerCache.oldest(now: now)
        return records.filter { ($0.savedAt ?? .distantPast) >= oldest && (try? $0.value.validated()) != nil }
    }

    nonisolated static func restoreRecords(_ records: [Record], at file: URL?) throws {
        guard let file else { return }
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(records.map { Record(key: $0.key, value: $0.value, savedAt: .now) }).write(to: file, options: .atomic)
    }

    init(directory: URL? = WordExplanationCache.directory) {
        file = directory?.appendingPathComponent("WordExplanations-v1.json")
    }

    /// The file is the truth: a restore replaces it and a reset deletes it while the app's service actor is alive.
    private func reload(now: Date) {
        guard let file else { return }
        guard FileManager.default.fileExists(atPath: file.path) else { records = []; return }
        if let data = try? Data(contentsOf: file), let saved = try? JSONDecoder().decode([Record].self, from: data) {
            records = Self.valid(saved, now: now)
        }
    }

    /// The server chooses the model and prompt, so explanations depend on the server contract version.
    static let version = "word-explanation-v4"

    static func key(for input: WordExplanationInput) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        var bytes = try encoder.encode(input)
        bytes.append(contentsOf: "|\(version)".utf8)
        return SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
    }

    func value(for key: String, now: Date = .now) -> WordExplanation? {
        reload(now: now)
        return records.first { $0.key == key }?.value
    }

    func store(_ value: WordExplanation, for key: String) throws {
        reload(now: .now)
        let value = try value.validated()
        records.removeAll { $0.key == key }
        records.append(.init(key: key, value: value, savedAt: .now))
        records = Array(records.suffix(Self.maximumRecords))
        // Disk failure must not hide a successful explanation.
        if let file, let data = try? JSONEncoder().encode(records) {
            try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: file, options: .atomic)
        }
    }
}

actor WordExplanationService: WordExplanationServing {
    private let cache = WordExplanationCache()

    func explain(_ input: WordExplanationInput) async throws -> WordExplanation {
        let key = try WordExplanationCache.key(for: input)
        try Task.checkCancellation()
        if let cached = await cache.value(for: key) { return cached }
        try await ContextAnalysisSettings.requireCloudAnalysis()
        let result = try await AccountTranslationClient.shared.explain(input)
        try Task.checkCancellation()
        try await cache.store(result, for: key)
        return result
    }
}

private struct WordExplanationServiceKey: EnvironmentKey {
    static let defaultValue: any WordExplanationServing = WordExplanationService()
}

extension EnvironmentValues {
    var wordExplanationService: any WordExplanationServing {
        get { self[WordExplanationServiceKey.self] }
        set { self[WordExplanationServiceKey.self] = newValue }
    }
}
