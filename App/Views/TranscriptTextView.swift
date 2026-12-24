import SwiftUI
import UIKit

enum TranscriptFollowLayout {
    static func targetOffsetY(lineRect: CGRect, boundsHeight: CGFloat,
                              contentHeight: CGFloat, adjustedTop: CGFloat,
                              adjustedBottom: CGFloat, anchor: CGFloat = 0.5) -> CGFloat? {
        let visibleHeight = boundsHeight - adjustedTop - adjustedBottom
        guard visibleHeight > 0, lineRect.midY.isFinite, contentHeight.isFinite else { return nil }
        let minimum = -adjustedTop
        let maximum = max(minimum, contentHeight - boundsHeight + adjustedBottom)
        let target = lineRect.midY - adjustedTop - visibleHeight * anchor
        return min(max(target, minimum), maximum)
    }

    static func followOffsetY(lineRect: CGRect, currentOffset: CGFloat,
                              boundsHeight: CGFloat, contentHeight: CGFloat,
                              adjustedTop: CGFloat, adjustedBottom: CGFloat,
                              force: Bool) -> CGFloat? {
        let visibleHeight = boundsHeight - adjustedTop - adjustedBottom
        guard visibleHeight > 0 else { return nil }
        let relativeY = lineRect.midY - currentOffset - adjustedTop
        if !force, relativeY >= visibleHeight * 0.35, relativeY <= visibleHeight * 0.60 {
            return nil
        }
        return targetOffsetY(lineRect: lineRect, boundsHeight: boundsHeight,
                             contentHeight: contentHeight, adjustedTop: adjustedTop,
                             adjustedBottom: adjustedBottom, anchor: 0.40)
    }

}

struct TranscriptTextView: UIViewRepresentable {
    let document: TranscriptDocument
    let activeSegment: Int?
    /// Where the audio is in the text also between phrases (`TranscriptDocument.audioSegment`); following goes here.
    var audioSegment: Int? = nil
    @Binding var following: Bool
    let followGeneration: Int
    let onSelectionBegan: () -> Void
    var fontScale = 1.0
    var isBookPage = false
    var allowsPageOverflow = false
    var unknownWordRanges: [NSRange] = []
    var wordStyleRevision: Int = 0
    var differentiateWithoutColor = false
    var vocabularyIndex: VocabularyTextIndex? = nil
    var knownForms: Set<String> = []
    var wordStyleLanguage: String = ""
    /// The place the person left (read when a document opens), and the report that they moved to another one.
    var readingPlace: Int? = nil
    var onReadingPlaceChanged: ((Int) -> Void)? = nil
    /// Scrolling text: whether any line of the audio's phrase is on the screen.
    var onAudioOnScreenChanged: ((Bool) -> Void)? = nil
    /// Where a newly opened document starts: the place left, else the audio.
    var openingOffset: Int {
        readingPlace ?? audioSegment.flatMap { document.ranges.indices.contains($0) ? document.ranges[$0].location : nil } ?? 0
    }
    var translatedSentences: [TranslatedBookSentence] = []
    var autoTranslation: BookAutoTranslationCoordinator? = nil
    /// Translations drawn on this book page (`under` / `columns` parallel text).
    var parallel: ParallelTextPage? = nil
    /// The visible page, whether it is a new visit, and the pages after it (for translating ahead).
    var onPageVisible: ((NSRange, Bool, [NSRange]) -> Void)? = nil
    /// Selection is reported, not acted on: the reader's dock owns the actions.
    var onSelectionChange: ((ReaderTextSelection?) -> Void)? = nil
    /// Incremented by the reader to clear the current selection.
    var selectionClearGeneration = 0

    static func makeTextView(frame: CGRect = .zero) -> LayoutAwareTextView {
        let storage = NSTextStorage()
        let manager = TranscriptLayoutManager()
        let container = NSTextContainer(size: .zero)
        storage.addLayoutManager(manager)
        manager.addTextContainer(container)
        return LayoutAwareTextView(frame: frame, textContainer: container)
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: LayoutAwareTextView,
                      context: Context) -> CGSize? {
        guard isBookPage, let width = proposal.width, let height = proposal.height else { return nil }
        return CGSize(width: width, height: height)
    }

    func makeUIView(context: Context) -> LayoutAwareTextView {
        makeConfiguredTextView(coordinator: context.coordinator)
    }

    func makeConfiguredTextView(coordinator: Coordinator) -> LayoutAwareTextView {
        let view = Self.makeTextView()
        view.isBookPage = isBookPage
        view.isEditable = false
        view.isSelectable = true
        view.alwaysBounceVertical = !isBookPage
        view.isScrollEnabled = !isBookPage || allowsPageOverflow
        if isBookPage { view.contentInsetAdjustmentBehavior = .never }
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.setContentCompressionResistancePriority(.defaultLow, for: .vertical)
        view.adjustsFontForContentSizeCategory = true
        view.font = ReadingTypography.font(compatibleWith: view.traitCollection)
        view.textColor = Theme.UI.readingText
        view.backgroundColor = Theme.UI.background
        view.textContainerInset = UIEdgeInsets(top: 24, left: 24, bottom: isBookPage ? 8 : 48, right: 24)
        view.textContainer.widthTracksTextView = true
        view.accessibilityIdentifier = "reader.transcript"
        view.delegate = coordinator
        if !isBookPage {
            // Book pages select through BookSelectionController; scrolling text
            // uses the native selection with the same tap rules.
            view.tintColor = ReaderTextHit.handleColor
            let tap = UITapGestureRecognizer(target: coordinator, action: #selector(Coordinator.selectWord(_:)))
            tap.cancelsTouchesInView = false
            tap.delegate = coordinator
            view.addGestureRecognizer(tap)
        }
        coordinator.apply(to: view)
        view.didLayout = { [weak view, weak coordinator] in
            guard let view, let coordinator else { return }
            coordinator.restoreReadingPosition(in: view)
            coordinator.applyFollow(to: view)
            coordinator.updateWordStyles(in: view)
            coordinator.reportAudioOnScreen(in: view)
        }
        return view
    }

    func updateUIView(_ view: LayoutAwareTextView, context: Context) {
        context.coordinator.parent = self
        view.isScrollEnabled = !isBookPage || allowsPageOverflow
        context.coordinator.apply(to: view)
        // The audio goes on to the next phrase without moving or laying out the text.
        context.coordinator.reportAudioOnScreen(in: view)
    }

    static func dismantleUIView(_ view: LayoutAwareTextView, coordinator: Coordinator) {
        view.didLayout = nil
        view.setContentOffset(view.contentOffset, animated: false)
        view.delegate = nil
    }

    final class LayoutAwareTextView: UITextView {
        var isBookPage = false
        var didLayout: (() -> Void)?
        /// Room kept free on the right for the translation column of parallel text.
        var extraRightInset: CGFloat = 0 { didSet { if oldValue != extraRightInset { setNeedsLayout() } } }
        override func layoutSubviews() {
            let margin = max(24, (bounds.width - 680) / 2)
            if textContainerInset.left != margin || textContainerInset.right != margin + extraRightInset {
                textContainerInset = UIEdgeInsets(top: 24, left: margin, bottom: isBookPage ? 8 : 48, right: margin + extraRightInset)
            }
            super.layoutSubviews()
            didLayout?()
        }
    }

    final class Coordinator: NSObject, UITextViewDelegate, UIGestureRecognizerDelegate {
        struct DocumentIdentity: Equatable {
            let text: String
            let ranges: [NSRange]
            let sourceIndices: [Int]
        }

        struct FollowKey: Equatable {
            let documentRevision: Int
            let audioSegment: Int
            let followGeneration: Int
            let boundsSize: CGSize
            let adjustedInsets: UIEdgeInsets
            let textInsets: UIEdgeInsets
            let contentSizeCategory: UIContentSizeCategory
        }

        var parent: TranscriptTextView
        private(set) var highlighted: Int?
        private(set) var hadNonemptySelection = false
        private(set) var isApplyingProgrammaticUpdate = false
        private var documentIdentity: DocumentIdentity?
        private var documentRevision = 0
        /// Reserves the translation space while the page lays out; installed before the text is set.
        private var parallelSpacing: ParallelTextSpacing?

        private func applyParallel(to view: UITextView) {
            let page = parent.parallel
            if parallelSpacing?.plan !== page?.plan || parallelSpacing?.base != page?.base {
                parallelSpacing = page.map { ParallelTextSpacing(plan: $0.plan, base: $0.base) }
                view.layoutManager.delegate = parallelSpacing
                view.layoutManager.invalidateLayout(forCharacterRange: NSRange(location: 0, length: view.textStorage.length),
                                                    actualCharacterRange: nil)
            }
            (view as? LayoutAwareTextView)?.extraRightInset = page?.plan.geometry.extraRightInset ?? 0
        }
        private var lastFollowGeneration: Int
        private var followKey: FollowKey?
        private var appliedWordRevision: Int?
        private var appliedWordRanges: [NSRange] = []
        private var appliedWordUnderline = false
        private var appliedWordLanguage = ""
        private var appliedFontScale: Double?
        private var appliedContentSizeCategory: UIContentSizeCategory?
        private var appliedWindow: NSRange?
        private var appliedIndexIdentity: ObjectIdentifier?
        private var applyingWordStyles = false
        private var applyingFollow = false
        private var wasFollowing: Bool
        private var pendingReadingOffset: Int?
        private var appliedClearGeneration: Int
        private var reportedRange: NSRange?
        private var reportedAudioOnScreen: Bool?
        private var selectionAtTouch: NSRange?

        func resetFollow(in view: UITextView) {
            if !view.isDragging && !view.isDecelerating {
                view.setContentOffset(view.contentOffset, animated: false)
            }
            followKey = nil
        }

        init(_ parent: TranscriptTextView) {
            self.parent = parent
            self.lastFollowGeneration = parent.followGeneration
            self.wasFollowing = parent.following
            self.appliedClearGeneration = parent.selectionClearGeneration
        }

        func apply(to view: UITextView) {
            if wasFollowing != parent.following {
                resetFollow(in: view)
                wasFollowing = parent.following
            }
            applyParallel(to: view)
            let identity = DocumentIdentity(text: parent.document.text,
                                            ranges: parent.document.ranges,
                                            sourceIndices: parent.document.sourceIndices)
            if identity != documentIdentity {
                resetFollow(in: view)
                isApplyingProgrammaticUpdate = true
                (view.layoutManager as? TranscriptLayoutManager)?.clearDecorations()
                view.text = parent.document.text
                view.selectedRange = NSRange(location: 0, length: 0)
                view.setContentOffset(CGPoint(x: 0, y: -view.adjustedContentInset.top), animated: false)
                isApplyingProgrammaticUpdate = false
                hadNonemptySelection = false
                highlighted = nil
                appliedWordRevision = nil
                appliedContentSizeCategory = nil
                appliedWordRanges = []
                followKey = nil
                documentRevision += 1
                documentIdentity = identity
                pendingReadingOffset = parent.following ? nil : parent.openingOffset
            }
            (view.layoutManager as? TranscriptLayoutManager)?.setTranslatedSentences(parent.translatedSentences.map(\.range))
            (view.layoutManager as? TranscriptLayoutManager)?.setParallel(parent.parallel?.plan, base: parent.parallel?.base ?? 0,
                                                                          revealedEnd: parent.parallel?.revealedEnd)

            if parent.followGeneration != lastFollowGeneration {
                isApplyingProgrammaticUpdate = true
                view.setContentOffset(view.contentOffset, animated: false)
                view.selectedRange = NSRange(location: 0, length: 0)
                isApplyingProgrammaticUpdate = false
                hadNonemptySelection = false
                followKey = nil
                lastFollowGeneration = parent.followGeneration
            }

            if parent.selectionClearGeneration != appliedClearGeneration {
                appliedClearGeneration = parent.selectionClearGeneration
                if view.selectedRange.length > 0 {
                    isApplyingProgrammaticUpdate = true
                    view.selectedRange = NSRange(location: view.selectedRange.location, length: 0)
                    isApplyingProgrammaticUpdate = false
                    hadNonemptySelection = false
                }
                reportedRange = nil
            }

            guard view.selectedRange.length == 0 else { return }
            updateWordStyles(in: view)
            updateHighlight(in: view)
            view.setNeedsLayout()
        }

        @objc func selectWord(_ gesture: UITapGestureRecognizer) {
            guard gesture.state == .ended, parent.onSelectionChange != nil,
                  let view = gesture.view as? UITextView else { return }
            let previous = selectionAtTouch
            selectionAtTouch = nil
            let text = view.text ?? ""
            var next: NSRange?
            if let offset = ReaderTextHit.offset(at: gesture.location(in: view), in: view) {
                let word = CrossPageSelection.word(at: offset, text: text, language: parent.wordStyleLanguage)
                if CrossPageSelection.isWord(word, text: text) {
                    next = CrossPageSelection.tapped(current: previous, word: word, text: text)
                }
            }
            // Apply after UIKit's own tap handling, which clears the selection first.
            DispatchQueue.main.async { [weak self, weak view] in
                guard let self, let view else { return }
                if let next {
                    if !view.isFirstResponder { view.becomeFirstResponder() }
                    view.selectedRange = next
                } else if view.selectedRange.length > 0 {
                    view.selectedRange = NSRange(location: view.selectedRange.location, length: 0)
                }
                self.reportSelection(in: view)
            }
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool { true }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            guard let view = gestureRecognizer.view as? UITextView, parent.onSelectionChange != nil else { return false }
            selectionAtTouch = view.selectedRange.length > 0 ? view.selectedRange : nil
            return true
        }

        /// Report the word-aligned selection to the reader. Deferred, because
        /// selection changes can happen while SwiftUI is updating the view.
        func reportSelection(in view: UITextView) {
            guard let callback = parent.onSelectionChange else { return }
            let text = view.text ?? ""
            var value: ReaderTextSelection?
            if let selected = Self.validatedExpandedSelection(in: text, selection: view.selectedRange,
                                                              language: parent.wordStyleLanguage),
               CrossPageSelection.isWord(selected.range, text: text) {
                value = ReaderTextSelection(text: selected.text, range: selected.range,
                    segment: parent.document.ranges.firstIndex { NSIntersectionRange($0, selected.range).length > 0 },
                    context: Self.context(in: text, selection: selected.range))
            }
            guard value?.range != reportedRange else { return }
            reportedRange = value?.range
            DispatchQueue.main.async { callback(value) }
        }

        /// Deferred like the selection: it is asked while SwiftUI is updating the view.
        func reportAudioOnScreen(in view: UITextView) {
            guard let callback = parent.onAudioOnScreenChanged, view.bounds.height > 0 else { return }
            let onScreen = audioIsOnScreen(in: view)
            guard onScreen != reportedAudioOnScreen else { return }
            reportedAudioOnScreen = onScreen
            DispatchQueue.main.async { callback(onScreen) }
        }

        /// Without a phrase there is nowhere to go back to, as on book pages. Half a line at either edge does not
        /// count: nobody can read it.
        private func audioIsOnScreen(in view: UITextView) -> Bool {
            guard let segment = parent.audioSegment, parent.document.ranges.indices.contains(segment) else { return true }
            let edge = (view.font?.lineHeight ?? 0) / 2
            let visible = view.bounds.inset(by: view.adjustedContentInset).insetBy(dx: 0, dy: edge)
                .offsetBy(dx: -view.textContainerInset.left, dy: -view.textContainerInset.top)
            guard visible.height > 0 else { return false }
            let glyphs = view.layoutManager.glyphRange(forBoundingRect: visible, in: view.textContainer)
            let characters = view.layoutManager.characterRange(forGlyphRange: glyphs, actualGlyphRange: nil)
            return NSIntersectionRange(characters, parent.document.ranges[segment]).length > 0
        }

        func applyFollow(to view: UITextView) {
            guard !parent.isBookPage, parent.following, view.selectedRange.length == 0,
                  !view.isDragging, !view.isDecelerating,
                  let active = parent.audioSegment,
                  parent.document.ranges.indices.contains(active) else { return }
            guard !applyingFollow,
                  view.bounds.height > view.adjustedContentInset.top + view.adjustedContentInset.bottom
            else { return }
            applyingFollow = true
            defer { applyingFollow = false }
            let key = FollowKey(documentRevision: documentRevision,
                                audioSegment: active,
                                followGeneration: parent.followGeneration,
                                boundsSize: view.bounds.size,
                                adjustedInsets: view.adjustedContentInset,
                                textInsets: view.textContainerInset,
                                contentSizeCategory: view.traitCollection.preferredContentSizeCategory)
            guard key != followKey else { return }
            guard let lineRect = Self.firstVisualLineRect(
                for: parent.document.ranges[active], in: view
            ) else { return }
            // Measuring a distant cue can extend TextKit's layout before UITextView
            // publishes its new contentSize. Resolve the destination viewport and use
            // that measured extent before clamping or UIKit will stop at the old end.
            let targetViewport = CGRect(x: 0, y: max(0, lineRect.minY - view.textContainerInset.top),
                                        width: view.textContainer.size.width, height: view.bounds.height)
            view.layoutManager.ensureLayout(forBoundingRect: targetViewport, in: view.textContainer)
            let measuredHeight = view.layoutManager.usedRect(for: view.textContainer).maxY
                + view.textContainerInset.top + view.textContainerInset.bottom
            if measuredHeight > view.contentSize.height {
                view.contentSize.height = measuredHeight
            }
            let previous = followKey
            let geometryChanged = previous.map {
                $0.boundsSize != key.boundsSize || $0.adjustedInsets != key.adjustedInsets
                    || $0.textInsets != key.textInsets || $0.contentSizeCategory != key.contentSizeCategory
            } ?? false
            guard let y = TranscriptFollowLayout.followOffsetY(
                lineRect: lineRect, currentOffset: view.contentOffset.y,
                boundsHeight: view.bounds.height, contentHeight: view.contentSize.height,
                adjustedTop: view.adjustedContentInset.top,
                adjustedBottom: view.adjustedContentInset.bottom,
                force: previous == nil || geometryChanged
            ) else {
                followKey = key
                // A newer cue already in the reading zone must not be carried away
                // by an animation still travelling toward the previous cue.
                view.setContentOffset(view.contentOffset, animated: false)
                return
            }
            // Store before scrolling: changing the offset can trigger another layout pass.
            followKey = key
            guard abs(view.contentOffset.x) > 1 || abs(view.contentOffset.y - y) > 1 else { return }
            // UIKit replaces the current scrolling destination rather than queueing moves.
            view.setContentOffset(CGPoint(x: 0, y: y),
                                  animated: !UIAccessibility.isReduceMotionEnabled && !geometryChanged)
        }

        func scrollViewDidScroll(_ scrollView: UIScrollView) {
            if let view = scrollView as? UITextView {
                updateWordStyles(in: view)
                reportAudioOnScreen(in: view)
                guard !isApplyingProgrammaticUpdate, pendingReadingOffset == nil,
                      view.isDragging || view.isDecelerating else { return }
                let point = CGPoint(x: view.textContainerInset.left + 1,
                                    y: view.contentOffset.y + view.adjustedContentInset.top + view.textContainerInset.top + 1)
                if let position = view.closestPosition(to: point) {
                    parent.onReadingPlaceChanged?(view.offset(from: view.beginningOfDocument, to: position))
                }
            }
        }

        func restoreReadingPosition(in view: UITextView) {
            guard let offset = pendingReadingOffset, view.bounds.width > 0, view.bounds.height > 0 else { return }
            pendingReadingOffset = nil
            guard offset > 0, offset < view.textStorage.length,
                  let rect = Self.firstVisualLineRect(for: NSRange(location: offset, length: 1), in: view) else { return }
            isApplyingProgrammaticUpdate = true
            view.layoutManager.ensureLayout(forBoundingRect: CGRect(x: 0, y: rect.minY, width: view.bounds.width, height: view.bounds.height), in: view.textContainer)
            let height = view.layoutManager.usedRect(for: view.textContainer).maxY + view.textContainerInset.top + view.textContainerInset.bottom
            view.contentSize.height = max(view.contentSize.height, height)
            view.setContentOffset(CGPoint(x: 0, y: min(max(0, rect.minY - view.textContainerInset.top), max(0, view.contentSize.height - view.bounds.height))), animated: false)
            isApplyingProgrammaticUpdate = false
        }

        func scrollViewWillBeginDragging(_ scrollView: UIScrollView) {
            // A drag interrupts UIKit's scroll animation; preserve the user's inertia.
            followKey = nil
            parent.following = false
        }

        func textViewDidChangeSelection(_ textView: UITextView) {
            guard !isApplyingProgrammaticUpdate else { return }
            var range = textView.selectedRange
            if parent.onSelectionChange != nil, range.length > 0, range.location != NSNotFound,
               !CrossPageSelection.isWord(range, text: textView.text) {
                // A long press between paragraphs must not leave an empty highlight.
                range = NSRange(location: range.location, length: 0)
                isApplyingProgrammaticUpdate = true
                textView.selectedRange = range
                isApplyingProgrammaticUpdate = false
            }
            let isNonempty = range.location != NSNotFound && range.length > 0
                && NSMaxRange(range) <= (textView.text as NSString).length
            if isNonempty && !hadNonemptySelection {
                resetFollow(in: textView)
                hadNonemptySelection = true
                parent.following = false
                parent.onSelectionBegan()
            } else if !isNonempty {
                hadNonemptySelection = false
                apply(to: textView)
            }
            reportSelection(in: textView)
        }

        func textView(_ textView: UITextView, editMenuForTextIn range: NSRange,
                      suggestedActions: [UIMenuElement]) -> UIMenu? {
            // The reader's selection dock replaces the edit menu.
            parent.onSelectionChange == nil ? UIMenu(children: suggestedActions) : UIMenu(children: [])
        }

        nonisolated static func validatedExpandedSelection(in text: String, selection: NSRange, language: String? = nil)
            -> (range: NSRange, text: String)? {
            let source = text as NSString
            guard selection.location != NSNotFound, selection.length > 0,
                  NSMaxRange(selection) <= source.length,
                  Range(selection, in: text) != nil else { return nil }
            let expanded = WordSelectionExpander.expandedRange(in: text, selection: selection, language: language)
            guard expanded.location != NSNotFound, expanded.length > 0,
                  NSMaxRange(expanded) <= source.length,
                  Range(expanded, in: text) != nil else { return nil }
            return (expanded, source.substring(with: expanded))
        }

        static func firstVisualLineRect(for characterRange: NSRange,
                                        in textView: UITextView) -> CGRect? {
            let textLength = (textView.text as NSString).length
            guard characterRange.location != NSNotFound, characterRange.length > 0,
                  NSMaxRange(characterRange) <= textLength else { return nil }
            let firstCharacter = NSRange(location: characterRange.location, length: 1)
            // Establish real vertical positions through the destination even when
            // noncontiguous layout was enabled by UIKit for a long transcript.
            textView.layoutManager.ensureLayout(forCharacterRange:
                NSRange(location: 0, length: NSMaxRange(firstCharacter)))
            let glyphRange = textView.layoutManager.glyphRange(
                forCharacterRange: firstCharacter, actualCharacterRange: nil
            )
            guard glyphRange.length > 0 else { return nil }
            var rect = textView.layoutManager.lineFragmentUsedRect(
                forGlyphAt: glyphRange.location, effectiveRange: nil
            )
            rect.origin.x += textView.textContainerInset.left
            rect.origin.y += textView.textContainerInset.top
            return rect
        }

        nonisolated static func context(in text: String, selection: NSRange) -> SelectionContext? {
            let source = text as NSString
            guard selection.location != NSNotFound, selection.length > 0,
                  NSMaxRange(selection) <= source.length else { return nil }
            let pattern = #"\.(?:\s+)(?=[\p{Lu}])"#
            guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
            let separators = regex.matches(in: text, range: NSRange(location: 0, length: source.length))
            let previousBoundary = separators.last { $0.range.location < selection.location }
            let nextBoundary = separators.first { $0.range.location >= NSMaxRange(selection) }
            let currentStart = previousBoundary.map { NSMaxRange($0.range) } ?? 0
            let currentEnd = nextBoundary.map { $0.range.location + 1 } ?? source.length
            let earlierBoundary = previousBoundary.flatMap { boundary in
                separators.last { $0.range.location < boundary.range.location }
            }
            let laterBoundary = nextBoundary.flatMap { boundary in
                separators.first { $0.range.location > boundary.range.location }
            }
            let beforeStart = earlierBoundary.map { NSMaxRange($0.range) } ?? 0
            let before = limitedSentence(source.substring(with: NSRange(
                location: beforeStart, length: max(0, currentStart - beforeStart)
            )), fromEnd: true)
            let currentRaw = source.substring(with: NSRange(
                location: currentStart, length: currentEnd - currentStart
            ))
            let leadingWhitespace = (currentRaw as NSString).rangeOfCharacter(
                from: .whitespacesAndNewlines.inverted
            ).location
            let current = currentRaw.trimmingCharacters(in: .whitespacesAndNewlines)
            let afterStart = nextBoundary.map { NSMaxRange($0.range) } ?? source.length
            let afterEnd = laterBoundary?.range.location ?? source.length
            let after = limitedSentence(source.substring(with: NSRange(
                location: afterStart, length: max(0, afterEnd - afterStart)
            )), fromEnd: false)
            let excerpt = [before, current, after].filter { !$0.isEmpty }.joined(separator: " ")
            let prefixLength = before.isEmpty ? 0 : (before as NSString).length + 1
            let leading = leadingWhitespace == NSNotFound ? 0 : leadingWhitespace
            let relative = NSRange(location: prefixLength + selection.location - currentStart - leading,
                                   length: selection.length)
            guard relative.location >= 0,
                  NSMaxRange(relative) <= (excerpt as NSString).length else { return nil }
            return SelectionContext(text: excerpt, selection: relative)
        }

        func updateWordStyles(in view: UITextView) {
            guard !applyingWordStyles, !isApplyingProgrammaticUpdate, view.selectedRange.length == 0 else { return }
            applyingWordStyles = true
            defer { applyingWordStyles = false }
            let length = view.textStorage.length
            let window: NSRange
            if parent.vocabularyIndex != nil, view.bounds.height > 0 {
                var visible = view.bounds.insetBy(dx: 0, dy: -view.bounds.height * 0.5)
                visible.origin.x -= view.textContainerInset.left
                visible.origin.y -= view.textContainerInset.top
                let glyphs = view.layoutManager.glyphRange(forBoundingRect: visible, in: view.textContainer)
                window = view.layoutManager.characterRange(forGlyphRange: glyphs, actualGlyphRange: nil)
            } else { window = NSRange(location: 0, length: min(length, 8192)) }
            let identity = parent.vocabularyIndex.map(ObjectIdentifier.init)
            let category = view.traitCollection.preferredContentSizeCategory
            guard appliedWordRevision != parent.wordStyleRevision
                    || appliedWordUnderline != parent.differentiateWithoutColor
                    || appliedContentSizeCategory != category || appliedFontScale != parent.fontScale || appliedWindow != window
                    || appliedIndexIdentity != identity || appliedWordLanguage != parent.wordStyleLanguage
                    || (parent.vocabularyIndex == nil && appliedWordRanges != parent.unknownWordRanges) else { return }
            let ranges = parent.vocabularyIndex?.unknownRanges(in: window, known: parent.knownForms)
                ?? parent.unknownWordRanges
            appliedWindow = window
            appliedIndexIdentity = identity
            isApplyingProgrammaticUpdate = true
            if appliedContentSizeCategory != category || appliedFontScale != parent.fontScale {
                if appliedFontScale != nil, !parent.following, pendingReadingOffset == nil {
                    let point = CGPoint(x: view.textContainerInset.left + 1,
                                        y: view.contentOffset.y + view.adjustedContentInset.top + 1)
                    if let position = view.closestPosition(to: point) {
                        pendingReadingOffset = view.offset(from: view.beginningOfDocument, to: position)
                    }
                }
                followKey = nil
                view.textStorage.addAttributes([
                    .font: ReadingTypography.font(compatibleWith: view.traitCollection, scale: parent.fontScale),
                    .paragraphStyle: ReadingTypography.paragraph(compatibleWith: view.traitCollection)
                ], range: NSRange(location: 0, length: length))
            }
            (view.layoutManager as? TranscriptLayoutManager)?.setWords(ranges, underline: parent.differentiateWithoutColor)
            isApplyingProgrammaticUpdate = false
            appliedWordRanges = ranges
            appliedWordRevision = parent.wordStyleRevision
            appliedWordUnderline = parent.differentiateWithoutColor
            appliedWordLanguage = parent.wordStyleLanguage
            appliedContentSizeCategory = category
            appliedFontScale = parent.fontScale
        }

        private func updateHighlight(in view: UITextView) {
            guard highlighted != parent.activeSegment else { return }
            let range = parent.activeSegment.flatMap { parent.document.ranges.indices.contains($0) ? parent.document.ranges[$0] : nil }
            (view.layoutManager as? TranscriptLayoutManager)?.setActiveRange(range)
            highlighted = parent.activeSegment
        }

        nonisolated private static func limitedSentence(_ sentence: String, fromEnd: Bool) -> String {
            let words = sentence.split(whereSeparator: { $0.isWhitespace })
            guard words.count > 15 else {
                return sentence.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            let limited = fromEnd ? words.suffix(15) : words.prefix(15)
            return limited.joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
        }
    }
}
