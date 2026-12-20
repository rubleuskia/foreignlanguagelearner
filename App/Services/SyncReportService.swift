import Foundation
import UIKit

/// What the user thinks is wrong with the highlighted text at the reported moment.
enum SyncReportKind: String, CaseIterable, Identifiable, Sendable {
    case early, late
    case wrongText = "wrong_text"
    case stuck, other
    var id: String { rawValue }
    var title: String {
        switch self {
        case .early: "Highlight runs ahead of the audio"
        case .late: "Highlight lags behind the audio"
        case .wrongText: "Highlighted text is not what is spoken"
        case .stuck: "Highlight is stuck or missing"
        case .other: "Something else"
        }
    }
}

/// An "out of sync here" report (`POST /v1/sync-reports`). It is captured when the user presses the button, so the playback
/// position and the cues around it describe that moment even if playback continues while the user writes a comment.
struct SyncReport: Encodable, Sendable, Equatable, Identifiable {
    var id: String { reportId }
    struct Book: Encodable, Sendable, Equatable {
        var title: String; var libraryId: String?; var language: String; var resourceRevision: String; var trackCount: Int
    }
    struct Track: Encodable, Sendable, Equatable {
        var id: String; var title: String; var index: Int; var duration: Double; var alignmentStatus: String; var hasWordTimings: Bool
    }
    struct Playback: Encodable, Sendable, Equatable { var position: Double; var rate: Double; var playing: Bool; var mode: String }
    struct Segment: Encodable, Sendable, Equatable { var index: Int; var start: Double?; var end: Double?; var text: String; var active: Bool }
    struct Word: Encodable, Sendable, Equatable { var text: String; var start: Double; var end: Double; var spoken: Bool }
    struct Client: Encodable, Sendable, Equatable { var appVersion: String; var os: String; var device: String; var locale: String }

    var schemaVersion = 1
    var reportId: String
    var kind: String
    var comment: String?
    var reportedAt: String
    var book: Book
    var track: Track
    var playback: Playback
    var segments: [Segment]
    var words: [Word]
    var client: Client

    /// The active cue (or the last cue started before the position) with three cues on each side, and up to 40 word timings
    /// around the position; texts are clipped to the server limits.
    static func capture(item: LearningItem, track: LearningTrack, document: TranscriptDocument, position: Double,
                        rate: Double, playing: Bool, mode: String, client: Client, now: Date = .now) -> SyncReport {
        let active = document.activeSegment(at: position)
        let anchor = active ?? document.segments.lastIndex { ($0.start ?? .infinity) <= position } ?? 0
        let window = document.segments.indices.isEmpty ? [] : Array(max(0, anchor - 3)...min(document.segments.count - 1, anchor + 3))
        let segments = window.map { index in
            let segment = document.segments[index]
            return Segment(index: document.sourceIndices.indices.contains(index) ? document.sourceIndices[index] : index,
                           start: finite(segment.start), end: finite(segment.end), text: clip(segment.text, 600), active: index == active)
        }
        let text = document.text as NSString
        let nearest = document.wordTimings.firstIndex { $0.end >= position } ?? max(0, document.wordTimings.count - 1)
        let lower = max(0, min(nearest - 20, document.wordTimings.count - 40))
        let words = document.wordTimings[lower..<min(document.wordTimings.count, lower + 40)].map {
            Word(text: NSMaxRange($0.range) <= text.length ? clip(text.substring(with: $0.range), 80) : "",
                 start: $0.start, end: $0.end, spoken: $0.isSpoken)
        }
        let trackIndex = item.tracks.firstIndex { $0.id == track.id } ?? 0
        return SyncReport(
            reportId: UUID().uuidString.lowercased(), kind: SyncReportKind.other.rawValue, comment: nil,
            reportedAt: ISO8601DateFormatter().string(from: now),
            book: .init(title: clip(item.title, 300), libraryId: item.builtinLibraryID, language: clip(item.sourceLanguageCode, 20),
                        resourceRevision: clip(item.resourceRevision, 120), trackCount: max(item.tracks.count, 1)),
            track: .init(id: clip(track.id, 200), title: clip(track.title, 300), index: trackIndex, duration: finite(track.duration) ?? 0,
                         alignmentStatus: track.alignmentStatus.rawValue, hasWordTimings: track.wordTimingsFilename != nil),
            playback: .init(position: max(0, finite(position) ?? 0), rate: rate > 0 ? rate : 1, playing: playing, mode: mode),
            segments: segments, words: Array(words), client: client)
    }

    @MainActor static func currentClient(bundle: Bundle = .main) -> Client {
        let version = bundle.infoDictionary?["CFBundleShortVersionString"] as? String ?? "unknown"
        let build = bundle.infoDictionary?["CFBundleVersion"] as? String ?? "unknown"
        var system = utsname(); uname(&system)
        let machine = withUnsafeBytes(of: &system.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
        return Client(appVersion: clip("\(version) (\(build))", 40), os: clip("\(UIDevice.current.systemName) \(UIDevice.current.systemVersion)", 40),
                      device: clip(machine.isEmpty ? UIDevice.current.model : machine, 40), locale: clip(Locale.current.identifier, 40))
    }

    func encoded() throws -> Data {
        let encoder = JSONEncoder()
        encoder.keyEncodingStrategy = .convertToSnakeCase
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return try encoder.encode(self)
    }

    private static func finite(_ value: Double?) -> Double? { value.flatMap { $0.isFinite && $0 >= 0 ? $0 : nil } }
    private static func clip(_ value: String, _ limit: Int) -> String {
        let clean = String(value.unicodeScalars.filter { !CharacterSet.controlCharacters.contains($0) || $0 == "\n" || $0 == "\t" }.map(Character.init))
        return clean.count <= limit ? clean : String(clean.prefix(limit))
    }
}

/// Sends sync reports to the operator API; the same report can be resent safely after a network error.
actor SyncReportService {
    private let authentication: OperatorSession
    private let client: any ContextAnalysisHTTPClient
    init(authentication: OperatorSession = .shared,
         client: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(session: URLSession(configuration: .ephemeral))) {
        self.authentication = authentication; self.client = client
    }

    func send(_ report: SyncReport) async throws {
        let body = try report.encoded()
        var lease = try await authentication.lease()
        func post(_ token: String) async throws -> (Data, HTTPURLResponse) {
            var request = URLRequest(url: BuiltinLibraryService.baseURL.appending(path: "v1/sync-reports"))
            request.httpMethod = "POST"
            request.httpBody = body
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            return try await client.data(for: request)
        }
        var (_, response) = try await post(lease.token)
        try await authentication.validate(lease)
        if response.statusCode == 401 {
            // The report id makes the retry idempotent.
            lease = try await authentication.lease(rejected: lease)
            (_, response) = try await post(lease.token)
            try await authentication.validate(lease)
        }
        switch response.statusCode {
        case 200, 201: return
        case 401: throw OperatorSessionError.signInRequired
        case 403: throw OperatorSessionError.denied
        default:
            throw NSError(domain: "SyncReport", code: response.statusCode, userInfo: [NSLocalizedDescriptionKey:
                AppLanguage.format("The report was not sent (%d). Please try again.", response.statusCode)])
        }
    }
}
