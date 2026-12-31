import Foundation
import SwiftData

struct TranscriptSegment: Codable, Equatable, Sendable {
    var start: Double?
    var end: Double?
    var text: String
}

struct LearningPart: Codable, Equatable, Sendable, Identifiable {
    var id: UUID
    var start: Double
    var end: Double
    var isCompleted: Bool
    var lastPosition: Double

    init(id: UUID = UUID(), start: Double, end: Double, isCompleted: Bool = false, lastPosition: Double? = nil) {
        self.id = id
        self.start = start
        self.end = end
        self.isCompleted = isCompleted
        self.lastPosition = lastPosition ?? start
    }
}

enum TrackAlignmentStatus: String, Codable, Sendable, CaseIterable {
    case aligned
    case reviewRequired = "review-required"
    case untimed

    var hasTimedTranscript: Bool { self != .untimed }
}

struct LearningTrack: Codable, Equatable, Sendable, Identifiable {
    var id: String
    var title: String
    var mediaFilename: String
    var subtitleFilename: String?
    var wordTimingsFilename: String?
    var duration: Double
    var alignmentStatus: TrackAlignmentStatus
    var lastPosition: Double
    var isCompleted: Bool
    /// The place in this chapter's transcript the person went to away from the audio (UTF-16 offset); nil while the
    /// text follows the audio. The reader opens at this place, and without one at the audio.
    var readingCharacterOffset: Int?

    init(id: String, title: String, mediaFilename: String, subtitleFilename: String? = nil,
         duration: Double, alignmentStatus: TrackAlignmentStatus = .untimed,
         lastPosition: Double = 0, isCompleted: Bool = false, wordTimingsFilename: String? = nil) {
        self.id = id
        self.title = title
        self.mediaFilename = mediaFilename
        self.subtitleFilename = subtitleFilename
        self.wordTimingsFilename = wordTimingsFilename
        self.duration = duration
        self.alignmentStatus = alignmentStatus
        self.lastPosition = lastPosition
        self.isCompleted = isCompleted
    }
}

struct BookMediaDescriptor: Equatable, Sendable {
    struct Track: Equatable, Sendable, Identifiable {
        let id: String
        let title: String
        let mediaFilename: String
        let subtitleFilename: String?
        let duration: Double
        let alignmentStatus: TrackAlignmentStatus
    }

    let tracks: [Track]
    let isLegacy: Bool

    @MainActor init(item: LearningItem) {
        if item.tracks.isEmpty && item.hasAudio {
            tracks = [.init(id: "legacy", title: item.title, mediaFilename: item.mediaFilename,
                            subtitleFilename: item.transcriptFilename, duration: item.duration,
                            alignmentStatus: item.segments.first?.start == nil ? .untimed : .aligned)]
            isLegacy = true
        } else {
            tracks = item.tracks.map {
                .init(id: $0.id, title: $0.title, mediaFilename: $0.mediaFilename,
                      subtitleFilename: $0.subtitleFilename, duration: $0.duration,
                      alignmentStatus: $0.alignmentStatus)
            }
            isLegacy = false
        }
    }

    func track(id: String?) -> Track? {
        guard let id else { return isLegacy ? tracks.first : nil }
        return tracks.first { $0.id == id }
    }
}

enum LearningPartPlanner {
    static func makeParts(segments: [TranscriptSegment], duration: Double, targetDuration: Double) -> [LearningPart] {
        guard duration > 0, targetDuration > 0,
              segments.contains(where: { $0.start != nil && $0.end != nil }) else { return [] }
        let cueEnds = segments.compactMap(\.end).filter { $0 > 0 && $0 < duration }.sorted()
        var parts: [LearningPart] = []
        var start = 0.0
        while duration - start > targetDuration {
            let target = start + targetDuration
            let boundary = cueEnds.min(by: { abs($0 - target) < abs($1 - target) }) ?? target
            guard boundary > start else { break }
            parts.append(LearningPart(start: start, end: boundary))
            start = boundary
        }
        if start < duration { parts.append(LearningPart(start: start, end: duration)) }
        return parts.count > 1 ? parts : []
    }
}

struct TranscriptDocument: Sendable {
    let segments: [TranscriptSegment]
    let sourceIndices: [Int]
    let text: String
    let ranges: [NSRange]
    let wordTimings: [TranscriptWordTiming]

    init(segments: [TranscriptSegment], sourceIndices: [Int]? = nil, wordTimings: [TranscriptWordTiming] = []) {
        self.segments = segments
        self.wordTimings = wordTimings
        self.sourceIndices = sourceIndices ?? Array(segments.indices)
        self.text = segments.map(\.text).joined(separator: "\n\n")
        var offset = 0
        self.ranges = segments.map {
            let length = ($0.text as NSString).length
            defer { offset += length + 2 }
            return NSRange(location: offset, length: length)
        }
    }
    /// Its segments are the cues of the audio, not the paragraphs of a text.
    var isTimed: Bool { segments.contains { $0.start != nil } }

    // Last-started segment wins for overlapping subtitles; gaps have no highlight.
    func activeSegment(at time: Double) -> Int? {
        var low = 0
        var high = segments.count
        while low < high {
            let middle = (low + high) / 2
            guard let start = segments[middle].start else { return nil }
            if start <= time { low = middle + 1 } else { high = middle }
        }
        guard low > 0, let end = segments[low - 1].end, time < end else { return nil }
        return low - 1
    }

    /// The phrase that marks the audio's place in the text: the one being spoken, the last one spoken during a pause,
    /// or the first one before the narrator starts. Unlike `activeSegment`, it exists at every moment of a timed text.
    func audioSegment(at time: Double) -> Int? {
        guard segments.first?.start != nil else { return nil }
        return segments.lastIndex { ($0.start ?? .infinity) <= time } ?? 0
    }
}

@Model final class LearningItem {
    var builtinLibraryID: String? = nil
    /// Added from the reader's own files, not from the catalog.
    var isOwnBook: Bool { builtinLibraryID == nil }
    var youtubeVideoID: String? = nil
    var youtubeSourceURL: String? = nil
    var isYouTube: Bool { youtubeVideoID != nil }
    var youtubeURL: URL? {
        guard let youtubeVideoID,
              YouTubeLink.videoID(from: "https://www.youtube.com/watch?v=\(youtubeVideoID)") == youtubeVideoID else { return nil }
        if let youtubeSourceURL, YouTubeLink.videoID(from: youtubeSourceURL) == youtubeVideoID {
            return URL(string: youtubeSourceURL)
        }
        return URL(string: "https://www.youtube.com/watch?v=\(youtubeVideoID)")
    }
    // Defaults keep existing stores readable. Empty filenames represent absent resources.
    var resourceRevision: String = ""
    var coverFilename: String = ""
    var bundledCoverName: String = "cover-books"
    /// Stored form of `readingPlace`, shared with the backup format and Android: 0 is "no place left".
    var readingCharacterOffset: Int = 0
    /// The place in the text the person left (UTF-16 offset); nil when there is none. In a timed text it is set only by
    /// going away from the audio, and the reader opens at the audio without it.
    var readingPlace: Int? {
        get { readingCharacterOffset > 0 ? readingCharacterOffset : nil }
        // The very beginning is a place too; one character later is the same page and line.
        set { readingCharacterOffset = newValue.map { max(1, $0) } ?? 0 }
    }
    var sourceLanguageLockedByHistory: Bool = false
    var isSourceLanguageLocked: Bool { sourceLanguageLockedByHistory || hasReadingCompletion }
    var hasAudio: Bool { !mediaFilename.isEmpty || !tracks.isEmpty }
    var hasText: Bool { !transcriptFilename.isEmpty || !segments.isEmpty || tracks.contains { $0.subtitleFilename != nil } }
    var resourceStatus: String {
        if youtubeVideoID != nil { return "YouTube · Synchronized" }
        if !hasAudio { return "Text only" }
        if !hasText { return "Audio only" }
        if tracks.isEmpty { return segments.contains { $0.start != nil } ? "Synchronized" : "Without synchronization" }
        switch BookSynchronizationState.resolve(tracks) {
        case .synced: return "Synchronized"
        // Review flags from alignment stay in Book files (⋮ menu); the learner reports a sync issue from the player.
        case .reviewRequired: return "Synchronized"
        case .partlySynced: return "Partly synchronized"
        case .untimed: return "Without synchronization"
        }
    }
    var isBookCompleted: Bool = false
    var readingVocabularyMigrationVersion: Int = 0

    var readingProgress: Double {
        if isBookCompleted { return 1 }
        let chapters: [(Double, Bool)] = tracks.isEmpty
            ? parts.map { ($0.end - $0.start, $0.isCompleted) }
            : tracks.map { ($0.duration, $0.isCompleted) }
        let valid = chapters.filter { $0.0.isFinite && $0.0 > 0 }
        let total = valid.reduce(0) { $0 + $1.0 }
        guard total > 0 else { return 0 }
        return valid.filter { $0.1 }.reduce(0) { $0 + $1.0 } / total
    }

    var hasReadingCompletion: Bool { isBookCompleted || tracks.contains(where: \.isCompleted) || parts.contains(where: \.isCompleted) }

    /// The book was opened, or carries the traces of being read: an audio position, a place in the text or a read chapter,
    /// which a restored backup brings too. `lastTrackID` is not one of them: a download and an import set it to the first
    /// chapter of a book nobody has opened (R4-IOS2-05).
    var isStarted: Bool {
        lastPlayedAt != nil || hasReadingCompletion || lastPosition > 0 || readingCharacterOffset > 0
            || tracks.contains { $0.lastPosition > 0 }
    }
    /// The books the library shows under "In progress"; only these are offered in "Continue reading".
    var isInProgress: Bool { isStarted && !isBookCompleted && readingProgress < 1 }

    /// The book of "Continue reading": of the books in progress the one opened last. A book with a place but without the
    /// time of opening comes after them, and of such books the first in the given order, which is the newest.
    static func continueReading(in items: [LearningItem]) -> LearningItem? {
        let reading = items.filter(\.isInProgress)
        return reading.filter { $0.lastPlayedAt != nil }
            .max { ($0.lastPlayedAt ?? .distantPast) < ($1.lastPlayedAt ?? .distantPast) } ?? reading.first
    }

    @Attribute(.unique) var id: UUID
    var title: String
    var createdAt: Date
    var mediaKind: String
    var mediaFilename: String
    var transcriptFilename: String
    var duration: Double
    var lastPosition: Double
    var segments: [TranscriptSegment]
    var parts: [LearningPart] = []
    var sourceLanguageCode: String = "pl"
    var tracks: [LearningTrack] = []
    var lastTrackID: String? = nil
    /// When the book was last opened for reading or played. Backups of both platforms carry it under this name.
    var lastPlayedAt: Date? = nil

    init(id: UUID, title: String, mediaKind: String, mediaFilename: String,
         transcriptFilename: String, duration: Double, segments: [TranscriptSegment], parts: [LearningPart] = [], sourceLanguageCode: String = "pl",
         tracks: [LearningTrack] = [], lastTrackID: String? = nil) {
        self.id = id
        self.title = title
        self.createdAt = .now
        self.mediaKind = mediaKind
        self.mediaFilename = mediaFilename
        self.transcriptFilename = transcriptFilename
        self.duration = duration
        self.lastPosition = 0
        self.segments = segments
        self.parts = parts
        self.sourceLanguageCode = sourceLanguageCode
        self.tracks = tracks
        self.lastTrackID = lastTrackID
    }

    func partIndex(containing position: Double) -> Int {
        parts.firstIndex(where: { position >= $0.start && position < $0.end }) ?? 0
    }
}

@Model final class DictionaryEntry {
    var id: UUID
    var text: String
    var sourceItemID: UUID
    var sourceTitle: String
    var segmentIndex: Int?
    var createdAt: Date
    var sourceLanguageCode: String = "pl"
    var targetLanguageCode: String = "ru"
    var translationText: String?
    var translationOriginRaw: String?
    var translationStatusRaw: String = TranslationStatus.pending.rawValue
    var translationErrorCode: String?
    var translationUpdatedAt: Date?
    var translationRevision: Int = 0
    var learningLevel: Int = 1
    var levelChangedAt: Date? = nil
    var localSourceItemID: UUID?
    var audioStart: Double?
    var audioEnd: Double?
    var phraseAudioStart: Double? = nil
    var phraseAudioEnd: Double? = nil
    var manualPhraseAudioStart: Double? = nil
    var manualPhraseAudioEnd: Double? = nil
    var manualAudioStart: Double? = nil
    var manualAudioEnd: Double? = nil
    var sourceTrackID: String? = nil
    var contextText: String?
    var contextSelectionLocation: Int?
    var contextSelectionLength: Int?
    var contextSelectedTranslationText: String?
    var contextTranslationText: String?
    var contextAnalysisUpdatedAt: Date?
    var contextAnalysisRevision: Int = 0
    /// The saved answers were reset: the phrase shows the translation it has and asks for a new one when it is opened.
    var needsFreshTranslation: Bool = false
    var wordHelpItems: [WordHelpItem] = []
    var wordHelpUpdatedAt: Date?
    var selectedSenseText: String?
    var userNote: String?
    /// Optional in the store, so that a store made before this field opens.
    private var savedQuestions: [SavedQuestion]? = nil
    /// Questions about this phrase with their answers, oldest first.
    var questions: [SavedQuestion] {
        get { savedQuestions ?? [] }
        set { savedQuestions = newValue.isEmpty ? nil : newValue }
    }

    init(text: String, item: LearningItem, segmentIndex: Int?, context: SelectionContext? = nil,
         audioStart: Double? = nil, audioEnd: Double? = nil, sourceTrackID: String? = nil) {
        id = UUID()
        self.text = Self.normalized(text)
        sourceItemID = item.id
        sourceTitle = item.title
        self.segmentIndex = segmentIndex
        createdAt = .now
        levelChangedAt = .distantPast
        sourceLanguageCode = item.sourceLanguageCode
        localSourceItemID = item.id
        self.audioStart = audioStart
        self.audioEnd = audioEnd
        self.sourceTrackID = sourceTrackID
        contextText = context?.text
        contextSelectionLocation = context?.selection.location
        contextSelectionLength = context?.selection.length
    }

    init(id: UUID, text: String, sourceItemID: UUID, sourceTitle: String, createdAt: Date,
         sourceLanguageCode: String, targetLanguageCode: String, translationText: String?,
         translationUpdatedAt: Date?, learningLevel: Int, context: SelectionContext?) {
        self.id = id
        self.text = Self.normalized(text)
        self.sourceItemID = sourceItemID
        self.sourceTitle = sourceTitle
        self.segmentIndex = nil
        self.createdAt = createdAt
        self.sourceLanguageCode = sourceLanguageCode
        self.targetLanguageCode = targetLanguageCode
        self.translationText = translationText
        self.translationOriginRaw = translationText == nil ? nil : TranslationOrigin.imported.rawValue
        self.translationStatusRaw = translationText == nil ? TranslationStatus.pending.rawValue : TranslationStatus.ready.rawValue
        self.translationUpdatedAt = translationUpdatedAt
        self.learningLevel = min(4, max(1, learningLevel))
        self.audioStart = nil
        self.audioEnd = nil
        self.sourceTrackID = nil
        self.contextText = context?.text
        self.contextSelectionLocation = context?.selection.location
        self.contextSelectionLength = context?.selection.length
    }

    static func normalized(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    /// What makes two selections the same phrase: a sentence chosen with its full stop and without it is one entry.
    static func identity(_ text: String) -> String {
        let whole = normalized(text)
        let bare = whole.trimmingCharacters(in: .punctuationCharacters.union(.whitespaces))
        return bare.isEmpty ? whole : bare
    }

    func isPhrase(_ text: String, language: String) -> Bool {
        sourceLanguageCode == language && Self.identity(self.text) == Self.identity(text)
    }

    /// The entries that may be the phrase; `isPhrase` decides.
    static func candidates(for text: String) -> Predicate<DictionaryEntry> {
        let identity = identity(text)
        return #Predicate { $0.text.contains(identity) }
    }

    @MainActor static func find(_ text: String, language: String, in context: ModelContext) -> DictionaryEntry? {
        try? context.fetch(FetchDescriptor(predicate: candidates(for: text), sortBy: [SortDescriptor(\.createdAt)]))
            .first { $0.isPhrase(text, language: language) }
    }

    /// The same question about the same sentence keeps its latest answer.
    func keep(_ question: SavedQuestion) {
        questions = questions.filter { $0.question != question.question || $0.sentence != question.sentence } + [question]
    }

    var translationStatus: TranslationStatus {
        get { TranslationStatus(rawValue: translationStatusRaw) ?? .pending }
        set { translationStatusRaw = newValue.rawValue }
    }

    var translationOrigin: TranslationOrigin? {
        get { translationOriginRaw.flatMap(TranslationOrigin.init(rawValue:)) }
        set { translationOriginRaw = newValue?.rawValue }
    }

    var hasTranslation: Bool { translationText?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false }
    var isLearningEligible: Bool { isReviewEligible && learningLevel < 4 }
    /// Can appear in practice at all: learnt phrases return for a monthly check.
    var isReviewEligible: Bool { targetLanguageCode == "ru" && hasTranslation && translationStatus == .ready }

    /// The model made something this entry shows.
    var hasModelTranslation: Bool {
        translationOrigin == .openAI || contextSelectedTranslationText != nil || contextTranslationText != nil
    }

    func invalidateGeneratedContextAnalysis() {
        contextAnalysisRevision += 1
        contextSelectedTranslationText = nil
        contextTranslationText = nil
        contextAnalysisUpdatedAt = nil
        needsFreshTranslation = false
        wordHelpItems = []
        wordHelpUpdatedAt = nil
    }
}

enum TranslationStatus: String, Codable, Sendable { case pending, translating, needsDownload, ready, failed, unsupported }
enum TranslationOrigin: String, Codable, Sendable { case apple, manual, imported, openAI }

struct SelectionContext: Equatable, Sendable {
    var text: String
    var selection: NSRange
}

/// A question about a phrase in a sentence, and the answer to it.
struct SavedQuestion: Codable, Hashable, Sendable {
    var question: String
    var answer: String
    var sentence: String
}

struct WordHelpItem: Codable, Equatable, Sendable {
    var sourceText: String
    var translationText: String
    var isGrammarWord: Bool
    var polishDictionaryResult: PolishDictionaryResult? = nil
}

enum LearningLevel {
    static func adjusted(_ level: Int, correct: Bool) -> Int {
        correct ? min(4, max(1, level) + 1) : max(1, min(4, level) - 1)
    }

    static func title(_ level: Int) -> String {
        switch level { case 1: "New"; case 2: "Learning"; case 3: "Practising"; default: "Learnt" }
    }

    /// "2 of 4" in the interface language.
    static func progress(_ level: Int) -> String { AppLanguage.format("%d of %d", level, 4) }
}
