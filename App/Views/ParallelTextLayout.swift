import UIKit

/// The translations a page draws next to its sentences in the `under` and `columns` modes, with the
/// space each one needs. Built once per layout pass, off the main thread, and shared by the pagination
/// and the page views: the same plan reserves the space (`ParallelTextSpacing`) and draws into it
/// (`TranscriptLayoutManager`), so page breaks and drawing always agree.
final class ParallelTextPlan: @unchecked Sendable {
    struct Entry: Equatable {
        /// Document range of the sentence (the display text keeps the document's UTF-16 offsets).
        let range: NSRange
        let translation: String
        /// Height of the translation at the plan's width, without the padding around it.
        let height: CGFloat
    }

    /// Where the text and the translations go for a page of `width` points.
    struct Geometry: Equatable {
        /// Width of the text container, including TextKit's line fragment padding on both sides.
        let textWidth: CGFloat
        /// Inset added to the right text inset beyond the page margin (the translation column).
        let extraRightInset: CGFloat
        /// X of the translation column, from the text container's origin (`columns`).
        let columnX: CGFloat
        let translationWidth: CGFloat

        static func make(mode: ParallelTextMode, width: CGFloat) -> Geometry {
            let margin = max(24, (width - 680) / 2)
            let content = width - margin * 2
            let padding = ParallelTextPlan.lineFragmentPadding * 2
            if mode == .columns {
                let gutter: CGFloat = 24
                let text = ((content - gutter) * 0.55).rounded(.down)
                return Geometry(textWidth: text, extraRightInset: content - text, columnX: text + gutter,
                                translationWidth: max(10, content - text - gutter))
            }
            return Geometry(textWidth: content, extraRightInset: 0, columnX: 0, translationWidth: max(10, content - padding))
        }
    }

    static let lineFragmentPadding: CGFloat = 5
    /// Space above and below a translation drawn under its sentence.
    static let gap: CGFloat = 6
    static let placeholder = "…"

    let mode: ParallelTextMode
    let geometry: Geometry
    let font: UIFont
    private let byEnd: [Int: Entry]
    private let sorted: [Entry]

    /// `mode` must draw on the page; `width` is the page width the plan is laid out for.
    init(mode: ParallelTextMode, translations: [TranslatedBookSentence], width: CGFloat,
         traits: UITraitCollection, scale: Double) {
        self.mode = mode
        geometry = Geometry.make(mode: mode, width: width)
        font = Self.font(compatibleWith: traits, scale: scale)
        let attributes: [NSAttributedString.Key: Any] = [.font: font, .paragraphStyle: Self.paragraph]
        var byEnd: [Int: Entry] = [:]
        for sentence in Self.joined(translations) {
            let bounds = (sentence.translation as NSString).boundingRect(
                with: CGSize(width: geometry.translationWidth, height: .greatestFiniteMagnitude),
                options: [.usesLineFragmentOrigin, .usesFontLeading], attributes: attributes, context: nil)
            byEnd[NSMaxRange(sentence.range)] = Entry(range: sentence.range, translation: sentence.translation,
                                                      height: bounds.height.rounded(.up))
        }
        self.byEnd = byEnd
        sorted = byEnd.values.sorted { $0.range.location < $1.range.location }
    }

    /// "3.14" is two sentences with no white space between them, so no line break can part them: they share one translation.
    private static func joined(_ translations: [TranslatedBookSentence]) -> [TranslatedBookSentence] {
        translations.filter { $0.range.length > 0 }.sorted { $0.range.location < $1.range.location }.reduce(into: []) { result, next in
            if let last = result.last, NSMaxRange(last.range) == next.range.location {
                result[result.count - 1] = TranslatedBookSentence(range: NSUnionRange(last.range, next.range), text: last.text + next.text,
                                                                  translation: last.translation + " " + next.translation)
            } else { result.append(next) }
        }
    }

    var isEmpty: Bool { sorted.isEmpty }

    /// The entry of the sentence whose last character is right before `offset` (document offsets).
    func entry(endingAt offset: Int) -> Entry? { byEnd[offset] }

    func entries(intersecting range: NSRange) -> [Entry] {
        sorted.filter { NSIntersectionRange($0.range, range).length > 0 }
    }

    /// Space a paragraph that ends a translated sentence needs after its last line.
    func spacing(after entry: Entry, sentenceHeight: CGFloat) -> CGFloat {
        switch mode {
        case .under: entry.height + Self.gap * 2
        case .columns: max(0, entry.height + Self.gap - sentenceHeight)
        case .off, .tap: 0
        }
    }

    static func font(compatibleWith traits: UITraitCollection, scale: Double) -> UIFont {
        let descriptor = UIFont.systemFont(ofSize: 16).fontDescriptor.withDesign(.serif)
            ?? UIFont.systemFont(ofSize: 16).fontDescriptor
        return UIFontMetrics(forTextStyle: .subheadline).scaledFont(
            for: UIFont(descriptor: descriptor, size: 16 * min(max(scale, 0.75), 1.75)), compatibleWith: traits)
    }

    nonisolated(unsafe) static let paragraph: NSParagraphStyle = {
        let style = NSMutableParagraphStyle()
        style.lineSpacing = 2
        style.lineBreakMode = .byWordWrapping
        return style.copy() as! NSParagraphStyle
    }()

    func attributedTranslation(_ text: String) -> NSAttributedString {
        NSAttributedString(string: text, attributes: [
            .font: font, .paragraphStyle: Self.paragraph, .foregroundColor: Theme.UI.textSecondary,
        ])
    }

    /// The page text of the `under` and `columns` modes: the whitespace right after each sentence end
    /// becomes a line break, so every sentence starts its own paragraph and the length is unchanged.
    nonisolated static func displayText(_ text: String, sentences: [NSRange]) -> String {
        let source = text as NSString
        let result = NSMutableString(string: text)
        for sentence in sentences {
            let next = NSMaxRange(sentence)
            guard next < source.length else { continue }
            let character = source.character(at: next)
            guard character == 0x20 || character == 0x09 || character == 0x00A0 else { continue }
            result.replaceCharacters(in: NSRange(location: next, length: 1), with: "\n")
        }
        return result as String
    }
}

/// Reserves the room under (or beside) each translated sentence while TextKit lays the text out. The
/// laid-out text starts at document offset `base` (a page or a pagination chunk).
final class ParallelTextSpacing: NSObject, NSLayoutManagerDelegate {
    let plan: ParallelTextPlan
    let base: Int

    init(plan: ParallelTextPlan, base: Int) {
        self.plan = plan
        self.base = base
    }

    /// TextKit uses the returned value instead of the paragraph style's spacing, so the style's own
    /// spacing is added back here (verified: a delegate value replaces `paragraphSpacing`).
    func layoutManager(_ layoutManager: NSLayoutManager, paragraphSpacingAfterGlyphAt glyphIndex: Int,
                       withProposedLineFragmentRect rect: CGRect) -> CGFloat {
        let character = layoutManager.characterIndexForGlyph(at: glyphIndex)
        let style = layoutManager.textStorage.flatMap {
            character < $0.length ? $0.attribute(.paragraphStyle, at: character, effectiveRange: nil) as? NSParagraphStyle : nil
        }
        let own = style?.paragraphSpacing ?? 0
        // The paragraph ends with the line break that replaced the whitespace after the sentence. A page ends with one too
        // (`BookTextPagination`): TextKit gives no spacing to a last paragraph without it.
        guard let entry = plan.entry(endingAt: base + character) ?? plan.entry(endingAt: base + character + 1) else { return own }
        var sentenceHeight = rect.height
        if plan.mode == .columns {
            let first = layoutManager.glyphIndexForCharacter(at: max(0, entry.range.location - base))
            if first <= glyphIndex {
                let top = layoutManager.lineFragmentRect(forGlyphAt: first, effectiveRange: nil, withoutAdditionalLayout: true)
                if top.height > 0 { sentenceHeight = rect.maxY - top.minY }
            }
        }
        return own + plan.spacing(after: entry, sentenceHeight: sentenceHeight)
    }
}

/// What one book page needs to draw its parallel text: the shared plan, the page's document offset and
/// the "Audio first" boundary.
struct ParallelTextPage {
    let plan: ParallelTextPlan
    let base: Int
    var revealedEnd: Int?
}
