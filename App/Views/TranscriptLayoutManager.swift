import UIKit

/// Paint-only decorations. Never mutate NSTextStorage while scrolling: UIKit treats those edits
/// as text changes and may reveal the insertion point or restart layout/following.
final class TranscriptLayoutManager: NSLayoutManager {
    private(set) var unknownRanges: [NSRange] = []
    private(set) var activeRange: NSRange?
    private var underlineWords = false
    private(set) var translatedRanges: [NSRange] = []
    private(set) var translatedWordRanges: [NSRange] = []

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
        guard let context = UIGraphicsGetCurrentContext(), !unknownRanges.isEmpty else { return }
        let visibleCharacters = characterRange(forGlyphRange: glyphsToShow, actualGlyphRange: nil)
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
