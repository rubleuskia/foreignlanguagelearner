import Foundation
import AVFoundation

actor MediaImportService {
    struct Imported: Sendable {
        let id: UUID
        let title: String
        let mediaKind: String
        let mediaFilename: String
        let transcriptFilename: String
        let duration: Double
        let document: TranscriptDocument
    }

    static func directory(for id: UUID) -> URL {
        ProfileStorage.url(.library).appending(path: id.uuidString, directoryHint: .isDirectory)
    }

    /// Copies the files into the library folder under a journal, so a launch after a kill removes a copy that was never
    /// saved. The caller saves the book and calls `complete`, or gives the files up with `discard`.
    func importFiles(media: URL, transcript: URL) async throws -> Imported {
        let mediaAccess = media.startAccessingSecurityScopedResource()
        let transcriptAccess = transcript.startAccessingSecurityScopedResource()
        defer {
            if mediaAccess { media.stopAccessingSecurityScopedResource() }
            if transcriptAccess { transcript.stopAccessingSecurityScopedResource() }
        }
        let values = try transcript.resourceValues(forKeys: [.fileSizeKey])
        guard (values.fileSize ?? 0) <= 10_000_000 else {
            throw TranscriptParser.ParseError.invalid("Choose a transcript smaller than 10 MB.")
        }
        let document = try TranscriptParser.parse(String(contentsOf: transcript, encoding: .utf8), extension: transcript.pathExtension)
        let id = UUID()
        let directory = Self.directory(for: id)
        ImportsInProgress.begin(id)
        do {
            try ImportJournal(transactionID: id, itemID: id, state: .prepared).write()
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let mediaName = "media.\(media.pathExtension.lowercased())"
            let transcriptName = "transcript.\(transcript.pathExtension.lowercased())"
            let destination = directory.appending(path: mediaName)
            try FileManager.default.copyItem(at: media, to: destination)
            try FileManager.default.copyItem(at: transcript, to: directory.appending(path: transcriptName))
            let asset = AVURLAsset(url: destination)
            guard try await asset.load(.isPlayable) else {
                throw TranscriptParser.ParseError.invalid("This media format cannot be played on this device.")
            }
            let duration = try await asset.load(.duration).seconds
            guard duration.isFinite, duration > 0 else {
                throw TranscriptParser.ParseError.invalid("The media has no valid duration.")
            }
            let isVideo = try await !asset.loadTracks(withMediaType: .video).isEmpty
            return Imported(id: id, title: media.deletingPathExtension().lastPathComponent,
                            mediaKind: isVideo ? "video" : "audio", mediaFilename: mediaName,
                            transcriptFilename: transcriptName, duration: duration, document: document)
        } catch {
            discard(id)
            throw error
        }
    }

    /// The book is saved: its files stay.
    func complete(_ id: UUID) {
        try? FileManager.default.removeItem(at: ImportJournal.url(for: id))
        ImportsInProgress.end(id)
    }

    func discard(_ id: UUID) {
        try? FileManager.default.removeItem(at: Self.directory(for: id))
        complete(id)
    }
}
