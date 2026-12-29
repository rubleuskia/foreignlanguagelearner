import Foundation

/// The sentences of one page of a book sent together to `POST /v1/page-translations`: one request costs a unit for every few
/// sentences (`PlanLimits.pageSentencesPerRequest`), where a sentence sent alone costs a whole unit.
struct PageTranslationRequest: Sendable, Equatable {
    /// The limits of the route.
    static let maximumSentences = 24
    static let maximumUTF16 = 2_000

    /// Consecutive sentences of the page in reading order, each on one line.
    let sentences: [String]
    let sourceLanguage: String
    var targetLanguage = "ru"

    /// Whether a sentence may be sent in a page request at all. A longer one is refused as it was before pages.
    static func fits(_ sentence: String) -> Bool {
        !sentence.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && sentence.utf16.count <= ContextAnalysisLimits.maximumSentenceUTF16
    }

    static func fits(_ sentences: [String]) -> Bool {
        (1...maximumSentences).contains(sentences.count) && sentences.allSatisfy(fits)
            && sentences.reduce(0) { $0 + $1.utf16.count } <= maximumUTF16
    }

    /// How many of the first `lengths` (UTF-16 units of sentences that fit one by one) go into the next request. A page longer
    /// than a request is cut at a whole number of units, so the cut costs nothing: with three sentences a unit, seven that
    /// fit and more to follow are sent as six.
    static func count(lengths: [Int], sentencesPerUnit: Int?, most: Int = maximumSentences) -> Int {
        var count = 0, total = 0
        for length in lengths.prefix(max(1, min(most, maximumSentences))) {
            guard total + length <= maximumUTF16 else { break }
            count += 1; total += length
        }
        // The first sentence always goes: every sentence that fits is shorter than a request.
        count = max(count, lengths.isEmpty ? 0 : 1)
        guard count < lengths.count, let unit = sentencesPerUnit, unit > 1, count > unit else { return count }
        return count - count % unit
    }
}
