import SwiftUI
import UIKit
import NaturalLanguage

/// Page ranges use the original document's UTF-16 offsets. Replacing subtitle
/// newlines with spaces keeps selections, vocabulary and audio timing aligned.
enum BookTextPagination {
    nonisolated static func phrases(in document: TranscriptDocument) -> [NSRange] {
        if document.isTimed { return document.ranges }
        let tokenizer = NLTokenizer(unit: .sentence)
        tokenizer.string = document.text
        var ranges: [NSRange] = []
        tokenizer.enumerateTokens(in: document.text.startIndex..<document.text.endIndex) { range, _ in
            ranges.append(NSRange(range, in: document.text))
            return true
        }
        return ranges
    }
    nonisolated static func readingText(_ document: TranscriptDocument) -> String {
        guard document.isTimed else { return document.text }
        return document.text.replacingOccurrences(of: "\r", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
    }

    /// With a `plan`, the pages keep room for the translations the plan describes: the same delegate
    /// that reserves the space on the page reserves it here, so breaks and drawing agree.
    nonisolated static func ranges(text: String, size: CGSize, scale: Double,
                                   category: String, phrases: [NSRange] = [],
                                   plan: ParallelTextPlan? = nil) throws -> [NSRange] {
        let margin = max(24, (size.width - 680) / 2)
        let available = CGSize(width: plan?.geometry.textWidth ?? (size.width - margin * 2), height: size.height - 32)
        guard available.width > 10, available.height > 10 else { return [] }
        let traits = UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(rawValue: category))
        let attributes: [NSAttributedString.Key: Any] = [
            .font: ReadingTypography.font(compatibleWith: traits, scale: scale),
            .paragraphStyle: ReadingTypography.paragraph(compatibleWith: traits)
        ]
        // The last sentence needs a line break to get room for its translation; `pageText` shows the same one.
        let source = (plan == nil ? text : pageText(text)) as NSString
        var result: [NSRange] = []
        var offset = 0
        while offset < source.length {
            try Task.checkCancellation()
            // Bound temporary text storage even for an imported full-length book.
            var count = min(8192, source.length - offset)
            var consumed = 0
            repeat {
                let chunk = source.rangeOfComposedCharacterSequences(for:
                    NSRange(location: offset, length: count))
                let storage = NSTextStorage(string: source.substring(with: chunk), attributes: attributes)
                let manager = NSLayoutManager()
                let spacing = plan.map { ParallelTextSpacing(plan: $0, base: chunk.location) }
                manager.delegate = spacing
                let container = NSTextContainer(size: available)
                storage.addLayoutManager(manager)
                manager.addTextContainer(container)
                manager.ensureLayout(for: container)
                let glyphs = manager.glyphRange(for: container)
                consumed = manager.characterRange(forGlyphRange: glyphs, actualGlyphRange: nil).length
                withExtendedLifetime(spacing) {}
                if consumed < chunk.length || NSMaxRange(chunk) == source.length { break }
                count = min(count * 2, source.length - offset)
            } while true
            if consumed == 0 {
                // At very large accessibility sizes even one line may exceed
                // the viewport. Keep the next phrase accessible via overflow.
                consumed = phrases.first(where: { NSMaxRange($0) > offset })
                    .map { NSMaxRange($0) - offset } ?? (source.length - offset)
            }
            let proposedEnd = offset + consumed
            if let phrase = phrases.first(where: {
                $0.location < proposedEnd && NSMaxRange($0) > proposedEnd
            }) {
                // Move a whole cue to the next page. An oversized cue gets its
                // own scrollable page rather than losing its audio ownership; a
                // short lead-in (a title, a dedication) stays on that page instead
                // of being left alone on a nearly empty one.
                let prefixLength = max(0, phrase.location - offset)
                let prefix = source.substring(with: NSRange(location: offset, length: prefixLength))
                let oversized = phrase.length > consumed && prefixLength * 2 < consumed
                consumed = phrase.location > offset && !oversized && !prefix.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? phrase.location - offset : NSMaxRange(phrase) - offset
            }
            if plan != nil {
                // The line break after the last sentence holds the room for its translation, so it stays on this page; what
                // white space is left would only indent the next one.
                while offset + consumed < source.length, BookText.isWhitespace(source.character(at: offset + consumed)) { consumed += 1 }
            }
            result.append(NSRange(location: offset, length: min(consumed, (text as NSString).length - offset)))
            offset += consumed
        }
        return result
    }

    /// The text of a page with parallel text always ends a paragraph: TextKit reserves room only after a line break.
    nonisolated static func pageText(_ text: String) -> String {
        text.utf16.last.map(BookText.isLineBreak) == false ? text + "\n" : text
    }

    nonisolated static func page(containing offset: Int, ranges: [NSRange]) -> Int {
        ranges.firstIndex(where: { NSLocationInRange(offset, $0) }) ?? max(0, ranges.count - 1)
    }
}

extension TranscriptDocument {
    init(pageOf document: TranscriptDocument, text: String, range: NSRange, parallel: Bool = false) {
        let page = (text as NSString).substring(with: range)
        self.text = parallel ? BookTextPagination.pageText(page) : page
        let indices = document.ranges.indices.filter {
            NSIntersectionRange(document.ranges[$0], range).length > 0
        }
        segments = indices.map { document.segments[$0] }
        sourceIndices = indices.map { document.sourceIndices[$0] }
        ranges = indices.map {
            let overlap = NSIntersectionRange(document.ranges[$0], range)
            return NSRange(location: overlap.location - range.location, length: overlap.length)
        }
        wordTimings = [] // Audio actions resolve against the full source document.
    }
}

struct BookPagedTranscriptView: View {
    let reader: TranscriptTextView
    var onFollowAudio: (() -> Void)? = nil
    var followCovered = false
    @Environment(\.sizeCategory) private var sizeCategory
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @State private var pages: [NSRange] = []
    @State private var displayedText = ""
    @State private var page = 0
    @State private var readingOffset = 0
    @State private var sourceText: String?
    @State private var layoutRevision = 0
    @State private var plan: ParallelTextPlan?
    /// "Audio first": the document offset the narrator has reached during this visit.
    @State private var revealedEnd: Int?

    private struct LayoutKey: Equatable {
        let text: String
        let timed: Bool
        let size: CGSize
        let scale: Double
        let category: ContentSizeCategory
        let mode: ParallelTextMode
        /// The coordinator's layout revision; only matters while translations take space on the page.
        let translations: Int
    }

    private var isTimed: Bool { reader.document.segments.contains { $0.start != nil } }

    var body: some View {
        GeometryReader { geometry in
            let showsFollow = onFollowAudio != nil && isTimed
            let footerHeight = rowHeight + (showsFollow && !followSharesRow ? 44 : 0)
            let pageSize = CGSize(width: geometry.size.width, height: max(0, geometry.size.height - footerHeight))
            let mode = (reader.autoTranslation?.mode ?? .off).effective(forWidth: pageSize.width, phoneOnItsSide: verticalSizeClass == .compact)
            let key = LayoutKey(text: reader.document.text, timed: isTimed,
                                size: pageSize, scale: reader.fontScale, category: sizeCategory,
                                mode: mode.drawsOnPage ? mode : .off,
                                translations: mode.drawsOnPage ? reader.autoTranslation?.layoutRevision ?? 0 : 0)
            VStack(spacing: 0) {
                if pages.isEmpty || sourceText != reader.document.text {
                    ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    StableBookPager(count: pages.count, selection: page,
                        revision: .init(active: reader.activeSegment, words: reader.wordStyleRevision,
                            index: reader.vocabularyIndex.map(ObjectIdentifier.init),
                            follow: reader.followGeneration, following: reader.following,
                            underline: reader.differentiateWithoutColor,
                            translations: reader.autoTranslation?.revision ?? 0,
                            reveal: revealedEnd),
                        makePage: { pageView($0) },
                        onManualStart: { reader.following = false },
                        onSelection: { move(to: $0) },
                        allowManualTurn: { reader.autoTranslation?.requestManualTurn() ?? true },
                        selectionDocument: reader.document, pageRanges: pages,
                        selectionDisplayText: displayedText,
                        onSelectionChange: { range in
                            guard let report = reader.onSelectionChange else { return }
                            report(range.flatMap {
                                Self.selection($0, on: displayedText, of: reader.document, language: reader.wordStyleLanguage)
                            })
                        },
                        selectionClearGeneration: reader.selectionClearGeneration, selectionRequest: reader.selectionRequest)
                    .id(layoutRevision)
                    .frame(height: pageSize.height)
                    .accessibilityIdentifier("reader.pages")
                    HStack {
                        Button { move(to: page - 1) } label: { Image(systemName: "chevron.left") }
                            .disabled(page == 0)
                            .accessibilityLabel("Previous page")
                        Spacer()
                        Text("\(page + 1) / \(pages.count)")
                            .monospacedDigit().lineLimit(1).minimumScaleFactor(0.5)
                            .accessibilityIdentifier("reader.page-number")
                        if showsFollow, followSharesRow {
                            Spacer()
                            followSlot
                        }
                        Spacer()
                        Button { move(to: page + 1) } label: { Image(systemName: "chevron.right") }
                            .disabled(page >= pages.count - 1)
                            .accessibilityLabel("Next page")
                    }
                    .font(.caption).foregroundStyle(Theme.textSecondary)
                    .padding(.horizontal, 24).frame(height: rowHeight)
                    if showsFollow, !followSharesRow {
                        followSlot.frame(height: 44)
                    }
                }
            }
            .task(id: key) {
                let reading = BookTextPagination.readingText(reader.document)
                let category = uiCategory.rawValue
                let document = reader.document
                let translations = reader.autoTranslation?.translations ?? []
                let work = Task.detached(priority: .userInitiated) { () throws -> (ranges: [NSRange], text: String, plan: ParallelTextPlan?) in
                    guard key.mode.drawsOnPage else {
                        let ranges = try BookTextPagination.ranges(text: reading, size: key.size, scale: key.scale, category: category,
                                                                  phrases: BookTextPagination.phrases(in: document))
                        return (ranges, reading, nil)
                    }
                    // Every sentence is its own paragraph, with its translation under or beside it; a
                    // sentence never straddles a page, so its translation is never split from it.
                    let sentences = BookSentenceRanges.ranges(in: document)
                    let text = ParallelTextPlan.displayText(reading, sentences: sentences)
                    let traits = UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(rawValue: category))
                    let plan = ParallelTextPlan(mode: key.mode, translations: translations, width: key.size.width,
                                                traits: traits, scale: key.scale)
                    let ranges = try BookTextPagination.ranges(text: text, size: key.size, scale: key.scale, category: category,
                                                              phrases: sentences, plan: plan)
                    return (ranges, text, plan)
                }
                do {
                    let result = try await withTaskCancellationHandler(operation: { try await work.value },
                                                                       onCancel: { work.cancel() })
                    try Task.checkCancellation()
                    let opened = sourceText != key.text
                    if opened {
                        readingOffset = reader.openingOffset
                        revealedEnd = nil
                    }
                    displayedText = result.text
                    plan = result.plan
                    sourceText = key.text
                    pages = result.ranges
                    page = BookTextPagination.page(containing: readingOffset, ranges: result.ranges)
                    updateReveal()
                    followAudio()
                    layoutRevision += 1
                    announceVisiblePage()
                } catch { /* A newer document or geometry superseded this layout. */ }
            }
            .onChange(of: reader.activeSegment) { _, _ in updateReveal() }
            .onChange(of: reader.autoTranslation?.options.audioFirst) { _, _ in updateReveal() }
            .onChange(of: reader.audioSegment) { _, _ in followAudio() }
            .onChange(of: reader.followGeneration) { _, _ in followAudio(force: true) }
            .onChange(of: reader.following) { _, value in if value { followAudio(force: true) } }
        }
    }

    /// The phrase chosen on the page. Its words come from the document: the page shows every line break as a space, so a
    /// phrase over two lines or cues would have more spaces than its sentence has, and the question about it would be refused.
    static func selection(_ range: NSRange, on displayedText: String, of document: TranscriptDocument,
                          language: String?) -> ReaderTextSelection? {
        guard let selected = TranscriptTextView.Coordinator.validatedExpandedSelection(
            in: displayedText, selection: range, language: language),
            Range(selected.range, in: document.text) != nil else { return nil }
        return ReaderTextSelection(text: BookText.inOneLine((document.text as NSString).substring(with: selected.range)),
                                   range: selected.range,
                                   segment: document.ranges.firstIndex { NSIntersectionRange($0, selected.range).length > 0 },
                                   context: SelectionContext.around(selected.range, in: document))
    }

    /// Beside the page number where height is scarce: in landscape and at accessibility text sizes, whose capitals would
    /// make a row of its own as tall as several lines of the book.
    private var followSharesRow: Bool { verticalSizeClass == .compact || sizeCategory.isAccessibilityCategory }
    /// The page controls keep their own height at every text size, so nothing is drawn over them.
    private var rowHeight: CGFloat { sizeCategory.isAccessibilityCategory ? 64 : 24 }

    /// Offered while the text is not following the audio and is not on the audio's page anyway.
    private var followOffered: Bool { !followCovered && !reader.following && audioPage.map { $0 != page } == true }

    /// Keeps the button's room so the page controls do not jump when the offer appears.
    private var followSlot: some View {
        ZStack {
            if followOffered {
                FollowAudioButton { onFollowAudio?() }
            }
        }
    }

    /// The narrator reveals translations as the audio advances; without audio, or with the option off,
    /// every translation shows at once.
    private func updateReveal() {
        guard plan != nil, isTimed, reader.autoTranslation?.options.audioFirst == true else {
            revealedEnd = nil
            return
        }
        let reached = reader.activeSegment.flatMap { reader.document.ranges.indices.contains($0) ? NSMaxRange(reader.document.ranges[$0]) : nil } ?? 0
        revealedEnd = max(revealedEnd ?? 0, reached)
    }

    private func pageView(_ index: Int) -> TranscriptTextView {
        let range = pages[index]
        let document = TranscriptDocument(pageOf: reader.document, text: displayedText, range: range, parallel: plan != nil)
        let active = reader.activeSegment.flatMap { segment in
            reader.document.sourceIndices.indices.contains(segment)
                ? document.sourceIndices.firstIndex(of: reader.document.sourceIndices[segment]) : nil
        }
        let known = reader.knownForms.subtracting(reader.autoTranslation?.retainedForms(on: range) ?? [])
        let unknown = reader.vocabularyIndex?.unknownRanges(in: range, known: known)
            ?? reader.unknownWordRanges
        return TranscriptTextView(document: document, activeSegment: active,
            following: reader.$following, followGeneration: reader.followGeneration,
            onSelectionBegan: reader.onSelectionBegan, fontScale: reader.fontScale, isBookPage: true,
            allowsPageOverflow: true,
            unknownWordRanges: unknown.compactMap {
                let overlap = NSIntersectionRange($0, range)
                return overlap.length > 0 ? NSRange(location: overlap.location - range.location,
                                                    length: overlap.length) : nil
            }, wordStyleRevision: reader.wordStyleRevision,
            differentiateWithoutColor: reader.differentiateWithoutColor,
            wordStyleLanguage: reader.wordStyleLanguage,
            translatedSentences: reader.translatedSentences.compactMap { sentence in
                let overlap = NSIntersectionRange(sentence.range, range)
                guard overlap.length > 0 else { return nil }
                return TranslatedBookSentence(range: NSRange(location: overlap.location - range.location, length: overlap.length),
                                              text: sentence.text, translation: sentence.translation)
            },
            parallel: plan.map { ParallelTextPage(plan: $0, base: range.location, revealedEnd: revealedEnd) })
    }

    /// The page the audio is on, also between phrases; nil without timed text.
    private var audioPage: Int? {
        guard let segment = reader.audioSegment, reader.document.ranges.indices.contains(segment), !pages.isEmpty else { return nil }
        return BookTextPagination.page(containing: reader.document.ranges[segment].location, ranges: pages)
    }

    private func move(to destination: Int) {
        guard pages.indices.contains(destination), destination != page else { return }
        guard reader.autoTranslation?.requestManualTurn() ?? true else { return }
        reader.following = false
        page = destination
        readingOffset = pages[destination].location
        reader.onReadingPlaceChanged?(readingOffset)
        announceVisiblePage(newVisit: true)
    }

    private func announceVisiblePage(newVisit: Bool = false) {
        guard pages.indices.contains(page), sourceText == reader.document.text else { return }
        let ahead = Array(pages[(page + 1)..<min(pages.count, page + 1 + ParallelTextSettings.prefetchPages)])
        reader.onPageVisible?(pages[page], newVisit, ahead)
    }

    private func followAudio(force: Bool = false) {
        guard reader.following, sourceText == reader.document.text,
              let segment = reader.audioSegment, reader.document.ranges.indices.contains(segment),
              !pages.isEmpty else { return }
        let cue = reader.document.ranges[segment]
        let destination = BookTextPagination.page(containing: cue.location, ranges: pages)
        if !force, page == destination { return }
        let changedPage = page != destination
        page = destination
        readingOffset = cue.location
        if changedPage { announceVisiblePage(newVisit: true) }
    }

    private var uiCategory: UIContentSizeCategory {
        switch sizeCategory {
        case .extraSmall: .extraSmall
        case .small: .small
        case .medium: .medium
        case .large: .large
        case .extraLarge: .extraLarge
        case .extraExtraLarge: .extraExtraLarge
        case .extraExtraExtraLarge: .extraExtraExtraLarge
        case .accessibilityMedium: .accessibilityMedium
        case .accessibilityLarge: .accessibilityLarge
        case .accessibilityExtraLarge: .accessibilityExtraLarge
        case .accessibilityExtraExtraLarge: .accessibilityExtraExtraLarge
        case .accessibilityExtraExtraExtraLarge: .accessibilityExtraExtraExtraLarge
        @unknown default: .large
        }
    }
}
