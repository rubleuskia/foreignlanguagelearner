import UIKit

/// Paint-only decorations. Never mutate NSTextStorage while scrolling: UIKit treats those edits
/// as text changes and may reveal the insertion point or restart layout/following.
final class TranscriptLayoutManager: NSLayoutManager {
    private(set) var unknownRanges: [NSRange] = []
    private(set) var activeRange: NSRange?
    private var underlineWords = false
    private(set) var translatedRanges: [NSRange] = []
    private(set) var translatedWordRanges: [NSRange] = []
    private(set) var parallel: ParallelTextPlan?
    private(set) var parallelBase = 0
    /// Document offset before which translations are shown ("Audio first"); `nil` shows them all.
    private(set) var parallelRevealedEnd: Int?

    /// The plan is fixed for the life of the page; only the reveal boundary moves with the audio.
    func setParallel(_ plan: ParallelTextPlan?, base: Int, revealedEnd: Int?) {
        guard plan !== parallel || base != parallelBase || revealedEnd != parallelRevealedEnd else { return }
        parallel = plan; parallelBase = base; parallelRevealedEnd = revealedEnd
        invalidateDisplay(forCharacterRange: NSRange(location: 0, length: textStorage?.length ?? 0))
    }

    func setWords(_ ranges: [NSRange], underline: Bool) {
        guard ranges != unknownRanges || underline != underlineWords else { return }
        for range in unknownRanges { invalidateDisplay(forCharacterRange: range) }
        unknownRanges = ranges; underlineWords = underline
        updateTranslatedWords()
        for range in ranges { invalidateDisplay(forCharacterRange: range) }
    }

    func setActiveRange(_ range: NSRange?) {
        guard range != activeRange else { return }
        if let activeRange { invalidateDisplay(forCharacterRange: activeRange) }
        activeRange = range
        if let range { invalidateDisplay(forCharacterRange: range) }
    }

    func clearDecorations() {
        setWords([], underline: false)
        setActiveRange(nil)
        setTranslatedSentences([])
    }

    func setTranslatedSentences(_ ranges: [NSRange]) {
        let ranges = ranges.sorted { $0.location < $1.location }
        guard ranges != translatedRanges else { return }
        translatedRanges = ranges
        updateTranslatedWords()
    }

    private func updateTranslatedWords() {
        var marked: [NSRange] = [], sentence = 0
        for word in unknownRanges.sorted(by: { $0.location < $1.location }) {
            while sentence < translatedRanges.count, NSMaxRange(translatedRanges[sentence]) <= word.location { sentence += 1 }
            if sentence < translatedRanges.count, word.location >= translatedRanges[sentence].location,
               NSMaxRange(word) <= NSMaxRange(translatedRanges[sentence]) { marked.append(word) }
        }
        guard marked != translatedWordRanges else { return }
        for range in translatedWordRanges + marked { invalidateDisplay(forCharacterRange: range) }
        translatedWordRanges = marked
    }

    override func drawBackground(forGlyphRange glyphsToShow: NSRange, at origin: CGPoint) {
        if let activeRange, let container = textContainers.first, let context = UIGraphicsGetCurrentContext() {
            let glyphs = NSIntersectionRange(glyphRange(forCharacterRange: activeRange, actualCharacterRange: nil), glyphsToShow)
            if glyphs.length > 0 {
                context.saveGState()
                Theme.UI.activeCue.setFill()
                enumerateEnclosingRects(forGlyphRange: glyphs, withinSelectedGlyphRange: NSRange(location: NSNotFound, length: 0), in: container) { rect, _ in
                    context.fill(rect.offsetBy(dx: origin.x, dy: origin.y))
                }
                context.restoreGState()
            }
        }
        super.drawBackground(forGlyphRange: glyphsToShow, at: origin)
    }

    /// New words get a quiet dotted underline in the secondary colour instead of a
    /// coloured glyph fill, so a page full of new words still reads as text. New words
    /// inside an automatically translated sentence get accent dots. With Differentiate
    /// Without Color, new words use a solid line, so the two marks differ in shape too.
    override func drawGlyphs(forGlyphRange glyphsToShow: NSRange, at origin: CGPoint) {
        super.drawGlyphs(forGlyphRange: glyphsToShow, at: origin)
        let visibleCharacters = characterRange(forGlyphRange: glyphsToShow, actualGlyphRange: nil)
        drawTranslations(in: visibleCharacters, at: origin)
        guard let context = UIGraphicsGetCurrentContext(), !unknownRanges.isEmpty else { return }
        context.saveGState()
        for range in unknownRanges where NSIntersectionRange(range, visibleCharacters).length > 0 {
            let glyphs = NSIntersectionRange(glyphRange(forCharacterRange: range, actualCharacterRange: nil), glyphsToShow)
            guard glyphs.length > 0 else { continue }
            if translatedWordRanges.contains(range) {
                underline(glyphs, color: Theme.UI.accent, dotted: true, at: origin, in: context)
            } else {
                underline(glyphs, color: Theme.UI.textSecondary, dotted: !underlineWords, at: origin, in: context)
            }
        }
        context.restoreGState()
    }

    /// Parallel text: each translation goes into the space `ParallelTextSpacing` reserved after its
    /// sentence's last line (`under`) or beside its first line (`columns`). A sentence the narrator has
    /// not reached yet keeps its space and shows a placeholder.
    private func drawTranslations(in characters: NSRange, at origin: CGPoint) {
        guard let plan = parallel, plan.mode.drawsOnPage else { return }
        let document = NSRange(location: parallelBase + characters.location, length: characters.length)
        for entry in plan.entries(intersecting: document) {
            guard let rect = translationRect(of: entry) else { continue }
            let revealed = parallelRevealedEnd.map { entry.range.location < $0 } ?? true
            let text = plan.attributedTranslation(revealed ? entry.translation : ParallelTextPlan.placeholder)
            text.draw(with: rect.offsetBy(dx: origin.x, dy: origin.y), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
        }
    }

    /// Where the translation goes, from the origin of the text container; `nil` when the page has no room for it.
    func translationRect(of entry: ParallelTextPlan.Entry) -> CGRect? {
        guard let plan = parallel, let storage = textStorage else { return nil }
        let local = NSIntersectionRange(NSRange(location: entry.range.location - parallelBase, length: entry.range.length),
                                        NSRange(location: 0, length: storage.length))
        guard local.length > 0, NSMaxRange(local) == NSMaxRange(entry.range) - parallelBase else { return nil }
        let width = plan.geometry.translationWidth
        switch plan.mode {
        case .under:
            // Without a line break after the sentence nothing was reserved, and the translation would lie over the text.
            guard NSMaxRange(local) < storage.length,
                  BookText.isLineBreak((storage.string as NSString).character(at: NSMaxRange(local))) else { return nil }
            // The last line fragment includes the paragraph spacing after it: the style's own spacing
            // plus the room reserved for the translation. The translation sits right under its sentence;
            // the style's spacing stays between it and the next sentence.
            let lastCharacter = NSMaxRange(local) - 1
            let line = lineFragmentRect(forGlyphAt: glyphIndexForCharacter(at: lastCharacter), effectiveRange: nil)
            let own = (storage.attribute(.paragraphStyle, at: lastCharacter, effectiveRange: nil) as? NSParagraphStyle)?.paragraphSpacing ?? 0
            let reserved = own + plan.spacing(after: entry, sentenceHeight: line.height)
            return CGRect(x: line.minX + ParallelTextPlan.lineFragmentPadding,
                          y: line.maxY - reserved + ParallelTextPlan.gap, width: width, height: entry.height)
        case .columns:
            let line = lineFragmentRect(forGlyphAt: glyphIndexForCharacter(at: local.location), effectiveRange: nil)
            return CGRect(x: plan.geometry.columnX, y: line.minY, width: width, height: entry.height)
        case .off, .tap:
            return nil
        }
    }

    /// Drawn from the exact glyph bounds, so marks never run through the spaces
    /// between words or to the edge of a line.
    private func underline(_ glyphs: NSRange, color: UIColor, dotted: Bool, at origin: CGPoint, in context: CGContext) {
        guard let container = textContainers.first else { return }
        let width: CGFloat = dotted ? 2 : 1.25
        context.setStrokeColor(color.cgColor)
        context.setLineWidth(width)
        context.setLineCap(dotted ? .round : .butt)
        context.setLineDash(phase: 0, lengths: dotted ? [0.01, 4] : [])
        enumerateLineFragments(forGlyphRange: glyphs) { rect, _, _, lineRange, _ in
            let part = NSIntersectionRange(glyphs, lineRange)
            guard part.length > 0 else { return }
            let bounds = self.boundingRect(forGlyphRange: part, in: container)
            let y = origin.y + rect.minY + self.location(forGlyphAt: part.location).y + 4
            let inset = dotted ? width : 0
            guard bounds.width > inset * 2 else { return }
            context.move(to: CGPoint(x: origin.x + bounds.minX + inset, y: y))
            context.addLine(to: CGPoint(x: origin.x + bounds.maxX - inset, y: y))
            context.strokePath()
        }
    }
}
