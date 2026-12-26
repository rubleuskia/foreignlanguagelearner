import Foundation

enum PhraseAudioMode: String, CaseIterable, Identifiable {
    case selection, sentence
    var id: Self { self }
    var title: String { self == .selection ? "Selected word" : "Whole phrase" }
}

struct PhraseAudioSource: Equatable, Sendable {
    struct Identity: Equatable, Sendable {
        let itemID: UUID
        let trackID: String?
        let url: URL
        let range: ClosedRange<Double>
    }

    let identity: Identity
    let itemTitle: String
    var usesWordTimings = false
    var mode: PhraseAudioMode? = nil

    var playLabel: String { mode.map { "Play " + ($0 == .selection ? "selected word" : "whole phrase") } ?? (usesWordTimings ? "Play phrase" : "Play context") }
    var pauseLabel: String { mode.map { "Pause " + ($0 == .selection ? "selected word" : "whole phrase") } ?? (usesWordTimings ? "Pause phrase" : "Pause context") }
}

enum PhraseAudioSourceResolver {
    struct EntrySnapshot: Equatable, Sendable {
        let text: String
        let localSourceItemID: UUID?
        let sourceItemID: UUID
        let sourceTrackID: String?
        let segmentIndex: Int?
        let audioStart: Double?
        let audioEnd: Double?
        let phraseAudioStart: Double?
        let phraseAudioEnd: Double?
        let manualAudioStart: Double?
        let manualAudioEnd: Double?
        let manualPhraseAudioStart: Double?
        let manualPhraseAudioEnd: Double?

        init(_ entry: DictionaryEntry) {
            self.text = entry.text
            self.localSourceItemID = entry.localSourceItemID
            self.sourceItemID = entry.sourceItemID
            self.sourceTrackID = entry.sourceTrackID
            self.segmentIndex = entry.segmentIndex
            self.audioStart = entry.audioStart
            self.audioEnd = entry.audioEnd
            self.phraseAudioStart = entry.phraseAudioStart
            self.phraseAudioEnd = entry.phraseAudioEnd
            self.manualAudioStart = entry.manualAudioStart
            self.manualAudioEnd = entry.manualAudioEnd
            self.manualPhraseAudioStart = entry.manualPhraseAudioStart
            self.manualPhraseAudioEnd = entry.manualPhraseAudioEnd
        }
    }

    struct ItemSnapshot: Equatable, Sendable {
        let id: UUID
        let title: String
        let mediaFilename: String
        let duration: Double
        let segments: [TranscriptSegment]
        let resourceRevision: String
        let tracks: [LearningTrack]

        init(_ item: LearningItem) {
            self.id = item.id
            self.title = item.title
            self.mediaFilename = item.mediaFilename
            self.duration = item.duration
            self.segments = item.segments
            self.resourceRevision = item.resourceRevision
            // Playback position and completion do not change an audio source.
            tracks = item.tracks.map {
                var track = $0
                track.lastPosition = 0
                track.isCompleted = false
                return track
            }
        }
    }

    static func snapshots(_ items: [LearningItem], localID: UUID?, sourceID: UUID) -> [ItemSnapshot] {
        items.filter { $0.id == sourceID || $0.id == localID }.map(ItemSnapshot.init)
    }

    static func resolve(entry: DictionaryEntry, items: [LearningItem], mode: PhraseAudioMode = .selection,
                        ignoreManualRange: Bool = false, includePadding: Bool = true,
                        fileExists: (String) -> Bool = FileManager.default.fileExists(atPath:)) -> PhraseAudioSource? {
        resolve(entry: EntrySnapshot(entry), items: snapshots(items, localID: entry.localSourceItemID, sourceID: entry.sourceItemID),
                mode: mode, ignoreManualRange: ignoreManualRange, includePadding: includePadding, fileExists: fileExists)
    }

    static func resolve(preview: SelectionTranslationPreview, items: [LearningItem],
                        fileExists: (String) -> Bool = FileManager.default.fileExists(atPath:)) -> PhraseAudioSource? {
        resolve(preview: preview, items: snapshots(items, localID: nil, sourceID: preview.sourceItemID), fileExists: fileExists)
    }

    static func resolve(localSourceItemID: UUID?, sourceItemID: UUID, audioRange: ClosedRange<Double>?,
                        sourceTrackID: String? = nil, items: [LearningItem],
                        fileExists: (String) -> Bool = FileManager.default.fileExists(atPath:)) -> PhraseAudioSource? {
        resolve(localSourceItemID: localSourceItemID, sourceItemID: sourceItemID, audioRange: audioRange,
                sourceTrackID: sourceTrackID, items: snapshots(items, localID: localSourceItemID, sourceID: sourceItemID), fileExists: fileExists)
    }

    static func resolve(entry: EntrySnapshot, items: [ItemSnapshot], mode: PhraseAudioMode = .selection, ignoreManualRange: Bool = false, includePadding: Bool = true,
                        fileExists: (String) -> Bool = FileManager.default.fileExists(atPath:)) -> PhraseAudioSource? {
        if mode == .sentence {
            if !ignoreManualRange, entry.manualPhraseAudioStart != nil || entry.manualPhraseAudioEnd != nil {
                var source = manual(range(start: entry.manualPhraseAudioStart, end: entry.manualPhraseAudioEnd),
                                    entry: entry, items: items, mode: mode, fileExists: fileExists)
                source?.mode = .sentence
                return source
            }
            var source = resolve(localSourceItemID: entry.localSourceItemID, sourceItemID: entry.sourceItemID,
                audioRange: range(start: entry.phraseAudioStart, end: entry.phraseAudioEnd),
                sourceTrackID: entry.sourceTrackID, items: items, fileExists: fileExists)
            source = limited(source)
            if includePadding { source = padded(source, items: items) }
            source?.mode = .sentence
            return source
        }
        if !ignoreManualRange, entry.manualAudioStart != nil || entry.manualAudioEnd != nil {
            var source = manual(range(start: entry.manualAudioStart, end: entry.manualAudioEnd),
                                entry: entry, items: items, mode: mode, fileExists: fileExists)
            if entry.phraseAudioStart != nil { source?.mode = .selection }
            return source
        }
        let storedRange = range(start: entry.audioStart, end: entry.audioEnd)
        let item = items.first { $0.id == (entry.localSourceItemID ?? entry.sourceItemID) }
            ?? items.first { $0.id == entry.sourceItemID }
        var audioRange = storedRange
        var usesWordTimings = false
        if let item, let storedRange, let index = entry.segmentIndex {
            let document: TranscriptDocument?
            if item.tracks.isEmpty {
                document = TranscriptDocument(segments: item.segments)
            } else if let track = item.tracks.first(where: { $0.id == entry.sourceTrackID }) {
                document = try? TrackTranscriptLoader.load(track: track, directory: MediaImportService.directory(for: item.id))
            } else {
                document = nil
            }
            if let document {
                if let selection = PhraseAudioTiming.savedSelection(selectedText: entry.text, firstSegment: index,
                                                                   document: document, storedRange: storedRange),
                   let aligned = PhraseAudioTiming.wordRange(for: selection, in: document, duration: item.tracks.first(where: { $0.id == entry.sourceTrackID })?.duration ?? item.duration) {
                    audioRange = aligned
                    usesWordTimings = true
                } else {
                    audioRange = PhraseAudioTiming.removingLegacyPadding(
                        from: storedRange, selectedText: entry.text, firstSegment: index, document: document)
                }
            }
        }
        var source = resolve(localSourceItemID: entry.localSourceItemID,
                sourceItemID: entry.sourceItemID,
                audioRange: audioRange,
                sourceTrackID: entry.sourceTrackID,
                items: items, fileExists: fileExists)
        source = limited(source)
        if includePadding { source = padded(source, items: items) }
        source?.usesWordTimings = usesWordTimings
        if entry.phraseAudioStart != nil { source?.mode = .selection }
        return source
    }

    static func resolve(preview: SelectionTranslationPreview, items: [ItemSnapshot],
                        fileExists: (String) -> Bool = FileManager.default.fileExists(atPath:)) -> PhraseAudioSource? {
        var source = resolve(localSourceItemID: preview.sourceItemID,
                sourceItemID: preview.sourceItemID,
                audioRange: preview.audioRange,
                sourceTrackID: preview.sourceTrackID,
                items: items, fileExists: fileExists)
        if let item = items.first(where: { $0.id == preview.sourceItemID }),
           let track = item.tracks.first(where: { $0.id == preview.sourceTrackID }),
           let document = try? TrackTranscriptLoader.load(track: track, directory: MediaImportService.directory(for: item.id)),
           let index = preview.segmentIndex, let storedRange = preview.audioRange,
           let selection = PhraseAudioTiming.savedSelection(selectedText: preview.selectedText, firstSegment: index,
                                                            document: document, storedRange: storedRange),
           let aligned = PhraseAudioTiming.wordRange(for: selection, in: document, duration: track.duration) {
            source = resolve(localSourceItemID: item.id, sourceItemID: item.id, audioRange: aligned,
                             sourceTrackID: track.id, items: items, fileExists: fileExists)
            source?.usesWordTimings = true
        }
        return padded(source, items: items)
    }

    static func resolve(localSourceItemID: UUID?, sourceItemID: UUID,
                        audioRange: ClosedRange<Double>?, sourceTrackID: String? = nil,
                        items: [ItemSnapshot],
                        fileExists: (String) -> Bool = FileManager.default.fileExists(atPath:)) -> PhraseAudioSource? {
        let item = localSourceItemID.flatMap { localID in items.first { $0.id == localID } }
            ?? items.first { $0.id == sourceItemID }
        guard let item else { return nil }
        let mediaFilename: String
        let duration: Double
        let sourceDescription: String
        if item.tracks.isEmpty {
            guard sourceTrackID == nil else { return nil }
            mediaFilename = item.mediaFilename
            duration = item.duration
            sourceDescription = item.title
        } else {
            guard let sourceTrackID,
                  let track = item.tracks.first(where: { $0.id == sourceTrackID }) else { return nil }
            mediaFilename = track.mediaFilename
            duration = track.duration
            sourceDescription = "\(item.title) · \(track.title)"
        }
        guard duration.isFinite, duration > 0,
              let audioRange, audioRange.lowerBound.isFinite, audioRange.upperBound.isFinite,
              audioRange.lowerBound >= 0,
              let end = DecodedDuration.clamped(audioRange.upperBound, to: duration),
              end > audioRange.lowerBound else { return nil }
        let url = MediaImportService.directory(for: item.id).appending(path: mediaFilename)
        guard fileExists(url.path) else { return nil }
        return PhraseAudioSource(identity: .init(itemID: item.id, trackID: sourceTrackID,
                                                  url: url, range: audioRange.lowerBound...end),
                                 itemTitle: sourceDescription)
    }

    /// A manual range corrects the automatic clip, so it plays only inside `PhraseAudioTiming.manualWindow` around it.
    /// A range that is invalid, or lies wholly outside the window, plays nothing: it never becomes the automatic clip.
    private static func manual(_ range: ClosedRange<Double>?, entry: EntrySnapshot, items: [ItemSnapshot],
                               mode: PhraseAudioMode, fileExists: (String) -> Bool) -> PhraseAudioSource? {
        guard let source = resolve(localSourceItemID: entry.localSourceItemID, sourceItemID: entry.sourceItemID,
                                   audioRange: range, sourceTrackID: entry.sourceTrackID, items: items, fileExists: fileExists),
              let automatic = resolve(entry: entry, items: items, mode: mode, ignoreManualRange: true, fileExists: fileExists),
              let duration = duration(of: source, items: items) else { return nil }
        let window = PhraseAudioTiming.manualWindow(around: automatic.identity.range, duration: duration)
        let start = max(source.identity.range.lowerBound, window.lowerBound)
        let end = min(source.identity.range.upperBound, window.upperBound)
        guard end > start else { return nil }
        return PhraseAudioSource(identity: .init(itemID: source.identity.itemID, trackID: source.identity.trackID,
            url: source.identity.url, range: start...end), itemTitle: source.itemTitle)
    }

    private static func duration(of source: PhraseAudioSource, items: [ItemSnapshot]) -> Double? {
        guard let item = items.first(where: { $0.id == source.identity.itemID }) else { return nil }
        return source.identity.trackID.flatMap { id in item.tracks.first { $0.id == id }?.duration } ?? item.duration
    }

    /// The stored boundaries of a phrase may come from a dictionary file, so the automatic clip has a longest length too.
    private static func limited(_ source: PhraseAudioSource?) -> PhraseAudioSource? {
        guard let source else { return nil }
        let range = source.identity.range
        return PhraseAudioSource(identity: .init(itemID: source.identity.itemID, trackID: source.identity.trackID, url: source.identity.url,
            range: range.lowerBound...min(range.upperBound, range.lowerBound + PhraseAudioTiming.longestClip)),
            itemTitle: source.itemTitle, usesWordTimings: source.usesWordTimings, mode: source.mode)
    }

    private static func padded(_ source: PhraseAudioSource?, items: [ItemSnapshot]) -> PhraseAudioSource? {
        guard let source, let duration = duration(of: source, items: items) else { return nil }
        let range = max(0, source.identity.range.lowerBound - 0.5)...min(duration, source.identity.range.upperBound + 0.5)
        return PhraseAudioSource(identity: .init(itemID: source.identity.itemID, trackID: source.identity.trackID,
            url: source.identity.url, range: range), itemTitle: source.itemTitle,
            usesWordTimings: source.usesWordTimings, mode: source.mode)
    }

    private static func range(start: Double?, end: Double?) -> ClosedRange<Double>? {
        guard let start, let end, start.isFinite, end.isFinite,
              start >= 0, end > start else { return nil }
        return start...end
    }
}

/// Prefers aligned word boundaries, falling back to subtitle cues without estimating speech speed.
enum PhraseAudioTiming {
    /// How far, in seconds, a manual boundary may leave the automatic clip.
    static let manualReach = 10.0
    /// The longest automatic clip, in seconds, before padding: far longer than a sentence, far shorter than a chapter.
    static let longestClip = 120.0

    /// Where manual boundaries may be: the automatic clip and `manualReach` on each side, inside the track.
    /// The editor corrects an alignment; it does not cut another part of the track.
    static func manualWindow(around automatic: ClosedRange<Double>, duration: Double) -> ClosedRange<Double> {
        let start = max(0, automatic.lowerBound - manualReach)
        return start...max(start, min(duration, automatic.upperBound + manualReach))
    }

    static func sentenceRange(for selection: NSRange, in document: TranscriptDocument,
                              duration: Double) -> ClosedRange<Double>? {
        guard selection.length > 0, Range(selection, in: document.text) != nil else { return nil }
        guard let sentence = BookSentenceRanges.union(of: BookSentenceRanges.ranges(in: document), touching: selection) else { return nil }
        return range(for: sentence, in: document, duration: duration)
    }

    static func range(for selection: NSRange, in document: TranscriptDocument,
                      duration: Double) -> ClosedRange<Double>? {
        guard selection.location != NSNotFound, selection.length > 0,
              Range(selection, in: document.text) != nil,
              duration.isFinite, duration > 0 else { return nil }
        if let words = wordRange(for: selection, in: document, duration: duration) { return words }
        let indices = document.ranges.indices.filter {
            NSIntersectionRange(document.ranges[$0], selection).length > 0
        }
        guard !indices.isEmpty else { return nil }
        var starts: [Double] = []
        var ends: [Double] = []
        for index in indices {
            let segment = document.segments[index]
            guard let start = segment.start, let end = segment.end.flatMap({ DecodedDuration.clamped($0, to: duration) }),
                  start.isFinite, end.isFinite, start >= 0, end > start else { return nil }
            starts.append(start)
            ends.append(end)
        }
        guard let start = starts.min(), let end = ends.max() else { return nil }
        return start...end
    }

    static func wordRange(for selection: NSRange, in document: TranscriptDocument,
                          duration: Double) -> ClosedRange<Double>? {
        guard selection.location != NSNotFound, selection.length > 0,
              Range(selection, in: document.text) != nil, duration.isFinite, duration > 0 else { return nil }
        let timings = document.wordTimings
        var low = 0
        var high = timings.count
        while low < high {
            let middle = (low + high) / 2
            if NSMaxRange(timings[middle].range) <= selection.location { low = middle + 1 }
            else { high = middle }
        }
        var selected: [TranscriptWordTiming] = []
        while low < timings.count, timings[low].range.location < NSMaxRange(selection) {
            if timings[low].isSpoken { selected.append(timings[low]) }
            low += 1
        }
        guard let first = selected.first, let last = selected.last,
              selected.allSatisfy({ $0.start.isFinite && $0.end.isFinite && $0.start >= 0 && $0.end > $0.start && $0.end <= duration }),
              last.end > first.start else { return nil }
        return first.start...last.end
    }

    /// Old dictionary ranges describe cues. Resolve only an unambiguous occurrence in the saved cue.
    static func savedSelection(selectedText: String, firstSegment: Int, document: TranscriptDocument,
                               storedRange: ClosedRange<Double>) -> NSRange? {
        guard document.ranges.indices.contains(firstSegment) else { return nil }
        let words = selectedText.split(whereSeparator: \.isWhitespace)
        guard !words.isEmpty else { return nil }
        let pattern = words.map { NSRegularExpression.escapedPattern(for: String($0)) }.joined(separator: "\\s+")
        guard let expression = try? NSRegularExpression(pattern: "(?<![\\p{L}\\p{N}])" + pattern + "(?![\\p{L}\\p{N}])") else { return nil }
        let firstRange = document.ranges[firstSegment]
        let search = selectionSearchRange(firstSegment: firstSegment, wordCount: words.count, document: document)
        let matches = expression.matches(in: document.text, range: search).filter { NSIntersectionRange($0.range, firstRange).length > 0 }
        if matches.count == 1 { return matches[0].range }
        let matchingStored = matches.filter {
            guard let range = wordRange(for: $0.range, in: document, duration: storedRange.upperBound) else { return false }
            return abs(range.lowerBound - storedRange.lowerBound) < 0.001 && abs(range.upperBound - storedRange.upperBound) < 0.001
        }
        return matchingStored.count == 1 ? matchingStored[0].range : nil
    }

    /// A match must begin in the saved cue. At most wordCount - 1 further words can belong to it.
    /// Bound the regex before searching rather than scanning every remaining cue and filtering later.
    static func selectionSearchRange(firstSegment: Int, wordCount: Int, document: TranscriptDocument) -> NSRange {
        let first = document.ranges[firstSegment]
        var end = NSMaxRange(first)
        var remaining = max(0, wordCount - 1)
        var index = firstSegment + 1
        while remaining > 0, index < document.segments.count {
            end = NSMaxRange(document.ranges[index])
            remaining -= document.segments[index].text.split(maxSplits: remaining, whereSeparator: \.isWhitespace).count
            index += 1
        }
        return NSRange(location: first.location, length: end - first.location)
    }

    static func removingLegacyPadding(from stored: ClosedRange<Double>, selectedText: String,
                                      firstSegment: Int, document: TranscriptDocument) -> ClosedRange<Double> {
        guard document.ranges.indices.contains(firstSegment) else { return stored }
        let words = selectedText.split(whereSeparator: \.isWhitespace)
        guard !words.isEmpty else { return stored }
        let pattern = words.map { NSRegularExpression.escapedPattern(for: String($0)) }.joined(separator: "\\s+")
        guard let expression = try? NSRegularExpression(pattern: pattern) else { return stored }
        let firstRange = document.ranges[firstSegment]
        let searchRange = selectionSearchRange(firstSegment: firstSegment, wordCount: words.count, document: document)
        let matches = expression.matches(in: document.text, range: searchRange).filter {
            NSIntersectionRange($0.range, firstRange).length > 0
        }
        // Repeated text within the same cue is ambiguous; preserve the saved range.
        guard matches.count == 1,
              let exact = range(for: matches[0].range, in: TranscriptDocument(segments: document.segments), duration: stored.upperBound),
              abs(exact.lowerBound - stored.lowerBound) < 0.001,
              stored.upperBound >= exact.upperBound,
              stored.upperBound - exact.upperBound <= 0.751 else { return stored }
        return exact
    }
}
