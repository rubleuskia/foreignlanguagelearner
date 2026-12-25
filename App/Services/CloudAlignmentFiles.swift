import CryptoKit
import Foundation
import ZIPFoundation

enum CloudAlignmentFiles {
    /// The service's bound on the ZIP of audio and text together (`BookRepository.ArchiveLimit`). It is technical: what a
    /// learner may synchronize is bounded by the Premium hours of the month.
    static let maximumBytes = 2_000_000_000
    static let audioExtensions: Set<String> = ["mp3", "m4a", "wav"]
    static var root: URL { URL.applicationSupportDirectory.appending(path: "CloudAlignment", directoryHint: .isDirectory) }
    /// Unfinished own books belong to the account that started them.
    static func drafts(profile: String) -> URL { root.appending(path: "Drafts/\(profile)", directoryHint: .isDirectory) }
    struct Package: Sendable { let bytes: Int; let sha256: String }
    static func invalid(_ text: String) -> NSError {
        NSError(domain: "CloudAlignment", code: 1, userInfo: [NSLocalizedDescriptionKey: AppLanguage.text(text)])
    }
    static func initialize(_ directory: URL = root) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var directory = directory
        var values = URLResourceValues(); values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
    }
    /// Copies a chosen file into the draft. `sha256` is of the bytes exactly as chosen, in lowercase hex: the catalog knows the
    /// provider's audio files by it.
    static func stage(_ source: URL, audio: Bool, directory: URL = root) throws -> (name: String, sha256: String) {
        let access = source.startAccessingSecurityScopedResource()
        defer { if access { source.stopAccessingSecurityScopedResource() } }
        let ext = source.pathExtension.lowercased()
        guard (audio ? audioExtensions : ["txt", "epub"]).contains(ext) else {
            throw invalid(audio ? "Choose MP3, M4A or WAV files." : "Choose UTF-8 TXT or EPUB.")
        }
        let limit = audio ? maximumBytes : 10_000_000
        let size = try source.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard size.isRegularFile == true, let bytes = size.fileSize, bytes > 0, bytes <= limit else {
            throw invalid(audio ? "Audio must be between 1 byte and 2 GB." : "Book text must be between 1 byte and 10 MB.")
        }
        try initialize(directory)
        let name = "\(UUID().uuidString).\(ext)"
        let target = directory.appending(path: name)
        do {
            let sha256 = try copy(source, to: target, limit: limit)
            if ext == "txt" {
                let data = try Data(contentsOf: target)
                guard let text = String(data: data, encoding: .utf8), !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                    throw invalid("Choose a nonempty UTF-8 TXT file.")
                }
            }
            if ext == "epub" {
                guard let archive = try? ArchiveReading.open(target) else { throw invalid("Invalid EPUB file.") }
                guard Array(archive).count <= 5000, archive.reduce(UInt64(0), { $0 + $1.uncompressedSize }) <= 200_000_000,
                      let entry = archive["mimetype"], entry.uncompressedSize < 100 else { throw invalid("Invalid EPUB file.") }
                var mime = Data()
                try ArchiveReading.extract(entry, from: archive) { mime.append($0) }
                guard String(data: mime, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines) == "application/epub+zip" else {
                    throw invalid("Invalid EPUB file.")
                }
            }
            return (name, sha256)
        } catch { try? FileManager.default.removeItem(at: target); throw error }
    }
    /// Returns the SHA-256 of the copied bytes, taken on the way: a file of 2 GB is read once.
    static func copy(_ source: URL, to target: URL, limit: Int) throws -> String {
        FileManager.default.createFile(atPath: target.path, contents: nil)
        let incoming = try FileHandle(forReadingFrom: source), output = try FileHandle(forWritingTo: target)
        defer { try? incoming.close(); try? output.close() }
        var count = 0, digest = SHA256()
        while let block = try incoming.read(upToCount: 1024 * 1024), !block.isEmpty {
            try Task.checkCancellation()
            count += block.count
            guard count <= limit else { throw invalid("File exceeds the size limit.") }
            digest.update(data: block)
            try output.write(contentsOf: block)
        }
        return digest.finalize().map { String(format: "%02x", $0) }.joined()
    }
    /// Packs the audio files, in the given order, and the text into the ZIP the service expects.
    static func package(audio: [String], text: String, directory: URL = root) throws -> Package {
        let temporary = directory.appending(path: "building-\(UUID())")
        try FileManager.default.createDirectory(at: temporary, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: temporary) }
        var names: [String] = []
        for (index, file) in audio.enumerated() {
            try Task.checkCancellation()
            let name = String(format: "audio-%04d.%@", index, URL(fileURLWithPath: file).pathExtension)
            try FileManager.default.copyItem(at: directory.appending(path: file), to: temporary.appending(path: name))
            names.append(name)
        }
        let textName = "text.\(URL(fileURLWithPath: text).pathExtension)"
        try FileManager.default.copyItem(at: directory.appending(path: text), to: temporary.appending(path: textName))
        let manifest: [String: Any] = ["schemaVersion": 1, "audio": names, "text": textName]
        try JSONSerialization.data(withJSONObject: manifest).write(to: temporary.appending(path: "input.json"))
        let output = temporary.appending(path: "input.zip")
        let zip = try Archive(url: output, accessMode: .create)
        for name in names + [textName, "input.json"] {
            try Task.checkCancellation()
            try zip.addEntry(with: name, relativeTo: temporary, compressionMethod: .deflate)
            guard (try output.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0) <= maximumBytes else {
                throw invalid("Audio and text together exceed 2 GB. Choose smaller files.")
            }
        }
        let result = try inspect(output)
        guard result.bytes <= maximumBytes else { throw invalid("Audio and text together exceed 2 GB. Choose smaller files.") }
        let final = directory.appending(path: "input.zip")
        if FileManager.default.fileExists(atPath: final.path) { try FileManager.default.removeItem(at: final) }
        try FileManager.default.moveItem(at: output, to: final)
        return result
    }
    static func inspect(_ url: URL) throws -> Package {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var digest = SHA256(), bytes = 0
        while let chunk = try file.read(upToCount: 1024 * 1024), !chunk.isEmpty {
            try Task.checkCancellation(); digest.update(data: chunk); bytes += chunk.count
        }
        return Package(bytes: bytes, sha256: digest.finalize().map { String(format: "%02x", $0) }.joined())
    }
}
