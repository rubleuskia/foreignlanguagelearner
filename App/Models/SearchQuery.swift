import Foundation

/// What was typed into a search field: the one rule for the library, the catalog and the dictionary.
///
/// Case, diacritics and spaces around the query do not matter, so a learner finds "Łąka o świcie" without a Polish keyboard.
struct SearchQuery {
    private let folded: String

    init(_ text: String) { folded = Self.fold(text.trimmingCharacters(in: .whitespacesAndNewlines)) }

    /// Nothing to search for: every text matches.
    var isEmpty: Bool { folded.isEmpty }

    func matches(_ text: String) -> Bool { isEmpty || Self.fold(text).contains(folded) }

    /// "ł" is a letter of its own in Unicode, not an "l" with a mark, so diacritic folding leaves it. The locale is fixed:
    /// a Turkish phone would fold "I" to a dotless "ı".
    private static func fold(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            .replacingOccurrences(of: "ł", with: "l")
    }
}
