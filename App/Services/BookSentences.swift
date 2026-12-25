import Foundation

/// The sentences of a book text as UTF-16 ranges: the one rule for the breakdown, the questions, the dictionary, the
/// phrase audio and the parallel text.
///
/// Punctuation is authoritative: linguistic sentence tokenizers can merge dialogue across ellipses. In a timed text the
/// blank line between two cues and the line break inside one say nothing about the sentence; in a plain text a blank line
/// is the end of a paragraph, and a paragraph (a heading, for one) ends its sentence without a full stop too.
enum BookSentenceRanges {
    static func ranges(in document: TranscriptDocument) -> [NSRange] {
        ranges(in: document.text, cues: document.isTimed ? document.ranges : nil)
    }

    /// `cues` are the ranges of the subtitles in a timed `text`, and `nil` for a plain one.
    static func ranges(in text: String, cues: [NSRange]? = nil) -> [NSRange] {
        let source = Array(text.utf16)
        var result: [NSRange] = []
        func append(from start: Int, to end: Int) {
            guard let range = BookText.trimmed(start..<end, in: source) else { return }
            // Subtitles without punctuation are one endless "sentence", which no request takes: there each cue is one.
            if let cues, range.count > ContextAnalysisLimits.maximumSentenceUTF16 {
                for cue in cues {
                    guard let part = Range(NSIntersectionRange(cue, NSRange(range))), !part.isEmpty,
                          let line = BookText.trimmed(part, in: source) else { continue }
                    result.append(NSRange(line))
                }
            } else {
                result.append(NSRange(range))
            }
        }
        var start = 0, cursor = 0
        while cursor < source.count {
            if isEnding(source[cursor]) {
                var end = cursor + 1
                // Keep ?!, !..., ellipses and closing quotes with the preceding sentence.
                while end < source.count, isEnding(source[end]) || isClosing(source[end]) { end += 1 }
                append(from: start, to: end)
                start = end; cursor = end
            } else if cues == nil, BookText.isLineBreak(source[cursor]) {
                let end = BookText.endOfWhitespace(from: cursor, in: source)
                if BookText.endsParagraph(cursor..<end, in: source) {
                    append(from: start, to: cursor)
                    start = end
                }
                cursor = end
            } else {
                cursor += 1
            }
        }
        append(from: start, to: source.count)
        return result
    }

    /// The sentence `selection` is in; from the first to the last one when it touches several.
    static func union(of sentences: [NSRange], touching selection: NSRange) -> NSRange? {
        indices(of: sentences, touching: selection).map { NSUnionRange(sentences[$0.lowerBound], sentences[$0.upperBound]) }
    }

    fileprivate static func indices(of sentences: [NSRange], touching selection: NSRange) -> ClosedRange<Int>? {
        guard let first = sentences.firstIndex(where: { NSIntersectionRange($0, selection).length > 0 }),
              let last = sentences.lastIndex(where: { NSIntersectionRange($0, selection).length > 0 }) else { return nil }
        return first...last
    }

    /// `text` ends as a sentence does, so what follows it after a space is another sentence.
    fileprivate static func isEnded(_ text: String) -> Bool {
        text.utf16.last { !isClosing($0) }.map(isEnding) ?? false
    }

    private static func isEnding(_ value: unichar) -> Bool {
        [0x002E, 0x0021, 0x003F, 0x2026, 0x3002, 0xFF01, 0xFF1F, 0x061F, 0x0964, 0x0965].contains(value)
    }

    private static func isClosing(_ value: unichar) -> Bool {
        [0x0022, 0x0027, 0x0029, 0x005D, 0x007D, 0x00BB, 0x2019, 0x201D, 0x300D, 0x300F].contains(value)
    }
}

/// White space of a book text. The lines of a subtitle and the blank line between two cues are the layout of a file, so
/// everywhere outside the reader's page they are one space.
enum BookText {
    /// `text` with every run of white space that has a line break in it replaced by one space.
    static func inOneLine(_ text: String) -> String {
        let source = Array(text.utf16)
        return inOneLine(0..<source.count, of: source, selection: NSRange(location: 0, length: 0)).text
    }

    /// The same for a part of `source`, with the place of `selection` (in `source`) in the result.
    fileprivate static func inOneLine(_ range: Range<Int>, of source: [unichar], selection: NSRange) -> ContextSentence {
        var result: [unichar] = []
        var start: Int?, end: Int?
        var cursor = range.lowerBound
        while cursor < range.upperBound {
            if start == nil, cursor >= selection.location { start = result.count }
            if end == nil, cursor >= NSMaxRange(selection) { end = result.count }
            guard isWhitespace(source[cursor]) else { result.append(source[cursor]); cursor += 1; continue }
            let next = min(range.upperBound, endOfWhitespace(from: cursor, in: source))
            if source[cursor..<next].contains(where: isLineBreak) {
                result.append(0x20)
                cursor = next
            } else {
                result.append(source[cursor])
                cursor += 1
            }
        }
        let location = start ?? result.count
        return ContextSentence(text: String(decoding: result, as: UTF16.self),
                               selection: NSRange(location: location, length: max(0, (end ?? result.count) - location)))
    }

    static func isWhitespace(_ value: unichar) -> Bool {
        Unicode.Scalar(value).map(CharacterSet.whitespacesAndNewlines.contains) ?? false
    }

    static func isLineBreak(_ value: unichar) -> Bool { [0x0A, 0x0D, 0x85, 0x2028, 0x2029].contains(value) }

    static func endOfWhitespace(from start: Int, in source: [unichar]) -> Int {
        source[start...].firstIndex { !isWhitespace($0) } ?? source.count
    }

    /// The white space has a blank line in it.
    static func endsParagraph(_ range: Range<Int>, in source: [unichar]) -> Bool {
        var breaks = 0
        for index in range where isLineBreak(source[index]) {
            if source[index] == 0x2029 { return true }
            // "\r\n" is one break.
            if source[index] == 0x0A, index > range.lowerBound, source[index - 1] == 0x0D { continue }
            breaks += 1
        }
        return breaks > 1
    }

    static func trimmed(_ range: Range<Int>, in source: [unichar]) -> Range<Int>? {
        guard let first = source[range].firstIndex(where: { !isWhitespace($0) }),
              let last = source[range].lastIndex(where: { !isWhitespace($0) }) else { return nil }
        return first..<(last + 1)
    }
}

struct ContextSentence: Equatable, Sendable {
    let text: String
    let selection: NSRange

    /// At most `limit` UTF-16 units of whole words around the selection, as much before it as after it.
    /// `ellipsis` marks a cut end. The selection itself is never cut.
    func around(limit: Int, ellipsis: Bool) -> ContextSentence {
        let source = Array(text.utf16)
        guard source.count > limit else { return self }
        let selectionEnd = NSMaxRange(selection)
        let budget = max(0, limit - selection.length)
        var before = min(selection.location, budget / 2)
        let after = min(source.count - selectionEnd, budget - before)
        before = min(selection.location, budget - after)
        var start = selection.location - before, end = selectionEnd + after
        while start > 0, start < selection.location, !BookText.isWhitespace(source[start - 1]) { start += 1 }
        while end < source.count, end > selectionEnd, !BookText.isWhitespace(source[end]) { end -= 1 }
        while start < selection.location, BookText.isWhitespace(source[start]) { start += 1 }
        while end > selectionEnd, BookText.isWhitespace(source[end - 1]) { end -= 1 }
        let prefix = ellipsis && start > 0 ? "…" : "", suffix = ellipsis && end < source.count ? "…" : ""
        return ContextSentence(text: prefix + String(decoding: source[start..<end], as: UTF16.self) + suffix,
                               selection: NSRange(location: selection.location - start + prefix.utf16.count, length: selection.length))
    }
}

enum ContextSentenceExtractor {
    /// The whole sentence of the selection in one line; several sentences when the selection touches them.
    /// `text` is a plain one, as a saved passage is: `SelectionContext.around` keeps its sentences apart.
    static func sentence(text: String, selection: NSRange) -> ContextSentence? {
        sentence(text: text, selection: selection, ranges: BookSentenceRanges.ranges(in: text))
    }

    static func sentence(for entry: DictionaryEntry) -> ContextSentence? {
        guard let text = entry.contextText,
              let location = entry.contextSelectionLocation,
              let length = entry.contextSelectionLength else { return nil }
        return sentence(text: text, selection: NSRange(location: location, length: length))
    }

    /// What a card shows of a long passage until it is unfolded: the sentence of the phrase, and of a long sentence the
    /// words around the phrase. `nil` when the passage is short enough to be shown whole.
    static func folded(_ text: String, selection: NSRange) -> ContextSentence? {
        guard text.utf16.count > foldedLength else { return nil }
        return sentence(text: text, selection: selection)?.around(limit: foldedLength, ellipsis: true)
    }

    static let foldedLength = 140

    fileprivate static func sentence(text: String, selection: NSRange, ranges: [NSRange]) -> ContextSentence? {
        guard selection.location != NSNotFound, selection.length > 0, Range(selection, in: text) != nil,
              let sentences = BookSentenceRanges.union(of: ranges, touching: selection) else { return nil }
        let source = Array(text.utf16)
        let whole = NSUnionRange(sentences, selection)
        guard let range = Range(whole).flatMap({ BookText.trimmed($0, in: source) }), selection.location >= range.lowerBound,
              NSMaxRange(selection) <= range.upperBound else { return nil }
        return BookText.inOneLine(range, of: source, selection: selection)
    }
}

extension SelectionContext {
    /// What the model gets with a phrase and the dictionary keeps: the whole sentence of the phrase with at most fifteen
    /// words of the sentence before it and of the one after it, in one line. `ContextSentenceExtractor` finds the same
    /// sentence in it, so a neighbour without a full stop (a heading) is a paragraph of its own.
    static func around(_ selection: NSRange, in document: TranscriptDocument) -> SelectionContext? {
        around(selection, in: document.text, sentences: BookSentenceRanges.ranges(in: document))
    }

    static func around(_ selection: NSRange, in text: String, sentences: [NSRange]) -> SelectionContext? {
        let limit = ContextAnalysisLimits.maximumContextUTF16
        guard selection.length <= limit,
              let current = ContextSentenceExtractor.sentence(text: text, selection: selection, ranges: sentences),
              let touched = BookSentenceRanges.indices(of: sentences, touching: selection) else { return nil }
        func words(_ index: Int) -> [Substring] {
            guard sentences.indices.contains(index), let range = Range(sentences[index], in: text) else { return [] }
            return text[range].split(whereSeparator: \.isWhitespace)
        }
        let before = words(touched.lowerBound - 1).suffix(neighbourWords).joined(separator: " ")
        let after = words(touched.upperBound + 1).prefix(neighbourWords).joined(separator: " ")
        let prefix = before.isEmpty ? "" : before + (BookSentenceRanges.isEnded(before) ? " " : "\n\n")
        let suffix = after.isEmpty ? "" : (BookSentenceRanges.isEnded(current.text) ? " " : "\n\n") + after
        let whole = prefix + current.text + suffix
        guard whole.utf16.count > limit else {
            return SelectionContext(text: whole, selection: NSRange(location: prefix.utf16.count + current.selection.location,
                                                                    length: current.selection.length))
        }
        // The sentence itself is worth more than its neighbours, and of an endless one the words around the phrase.
        let part = current.around(limit: limit, ellipsis: false)
        return SelectionContext(text: part.text, selection: part.selection)
    }

    private static let neighbourWords = 15
}
