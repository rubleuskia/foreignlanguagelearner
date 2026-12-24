import SwiftUI

/// Text that never breaks inside a word at accessibility sizes. SwiftUI splits a word wider than its line by letters
/// ("Все кни/ги") instead of shrinking it, so the text steps down to the largest size at which its longest word fits.
/// At the ordinary sizes it is a plain `Text`.
struct WholeWords: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    private let text: String

    init(_ text: String) { self.text = text }

    var body: some View {
        if typeSize.isAccessibilitySize {
            ViewThatFits(in: .horizontal) {
                ForEach(DynamicTypeSize.allCases.reversed().filter { $0 <= typeSize && $0 >= .large }, id: \.self) { size in
                    // The words alone set the ideal width that ViewThatFits compares; the text itself wraps freely.
                    ZStack(alignment: .topLeading) {
                        ForEach(Array(longestWords.enumerated()), id: \.offset) { _, word in
                            Text(word).lineLimit(1).fixedSize().frame(height: 0).hidden()
                        }
                        // A list row measures its text at the full height but may place it a fraction of a point lower,
                        // and the last line then gives way to "…"; the fixed height keeps every line.
                        Text(text).fixedSize(horizontal: false, vertical: true).frame(idealWidth: 0)
                    }
                    .dynamicTypeSize(size)
                }
            }
        } else {
            Text(text)
        }
    }

    /// The letter count only estimates the width, so the few longest words are measured.
    private var longestWords: [String] {
        Array(text.split(whereSeparator: { $0.isWhitespace && $0 != "\u{00A0}" }).map(String.init)
            .sorted { $0.count > $1.count }.prefix(3))
    }
}
