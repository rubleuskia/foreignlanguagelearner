import XCTest
@testable import ForeignLanguageLearner

final class WordExplanationTests: XCTestCase {
    private let result = WordExplanation(definition: "Действия, убеждающие поддержать идею.",
        meaningInContext: "Здесь речь о выборах.", examples: [
            .init(phrase: "Studenci rozpoczęli agitację na rzecz budowy nowej biblioteki na kampusie.",
                  translation: "Студенты начали агитацию за строительство новой библиотеки в кампусе."),
            .init(phrase: "Mieszkańcy prowadzili agitację, aby zachęcić sąsiadów do udziału w sprzątaniu parku.",
                  translation: "Жители вели агитацию, чтобы привлечь соседей к уборке парка.")])

    func testRepeatedWordsKeepExactUTF16OccurrenceIncludingEmojiAndStopwords() throws {
        let text = "📖 zamek i zamek."
        let rows = try XCTUnwrap(ContextWordRows.build(
            explanation: "zamek — zamek — замок\n\nzamek. — zamek — молния",
            selectedText: "zamek i zamek.",
            context: .init(text: text, selection: NSRange(location: 3, length: 14)),
            sourceLanguage: "pl", targetLanguage: "ru"))
        XCTAssertEqual(rows.map(\.input.selectionLocationUTF16), [3, 11])
        XCTAssertEqual(rows.map(\.input.selectionLengthUTF16), [5, 6])
        XCTAssertNotEqual(rows[0].input, rows[1].input)
    }

    func testLegacyOrMismatchedBreakdownsDoNotGuessWordIdentity() {
        for explanation in ["zamek: замок", "other — other — другой", "zamek — zamek — "] {
            XCTAssertNil(ContextWordRows.build(explanation: explanation, selectedText: "zamek", context: nil,
                                              sourceLanguage: "pl", targetLanguage: "ru"))
        }
    }

    func testCachePersistsAndSeparatesContextOccurrenceAndRoute() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let input = input()
        let key = try WordExplanationCache.key(for: input, mode: .account)
        XCTAssertNotEqual(key, try WordExplanationCache.key(for: input, mode: .subscription))
        var routed = input; routed.execution = .subscription
        XCTAssertEqual(key, try WordExplanationCache.key(for: routed, mode: .account), "The route snapshot is not part of the input")
        let cache = WordExplanationCache(directory: directory)
        let empty = await cache.value(for: key)
        XCTAssertNil(empty)
        try await cache.store(result, for: key)
        let reopened = WordExplanationCache(directory: directory)
        let restored = await reopened.value(for: key)
        XCTAssertEqual(restored, result)
        let different = WordExplanationInput(sourceWord: "agitację", lemma: "agitacja",
            context: "Inny tekst: agitację", selectionLocationUTF16: 12, selectionLengthUTF16: 8,
            sourceLanguage: "pl", targetLanguage: "ru")
        XCTAssertNotEqual(key, try WordExplanationCache.key(for: different, mode: .account))
    }

    func testInvalidExamplesAreRejected() {
        XCTAssertThrowsError(try WordExplanation(definition: "Valid", meaningInContext: "Valid", examples: []).validated())
        XCTAssertNoThrow(try result.validated())
    }

    private func input() -> WordExplanationInput {
        .init(sourceWord: "agitację", lemma: "agitacja", context: "Prowadził agitację wyborczą.",
              selectionLocationUTF16: 10, selectionLengthUTF16: 8, sourceLanguage: "pl", targetLanguage: "ru")
    }
}
