import XCTest
@testable import ForeignLanguageLearner

final class ReaderSelectionTapTests: XCTestCase {
    private let text = "Nie zdawał sobie sprawy, że pada.\nNowy akapit tutaj."

    private func word(_ value: String, occurrence: Int = 0) -> NSRange {
        let source = text as NSString
        var range = source.range(of: value)
        for _ in 0..<occurrence {
            range = source.range(of: value, range: NSRange(location: NSMaxRange(range),
                                                           length: source.length - NSMaxRange(range)))
        }
        return range
    }

    private func phrase(_ value: String) -> NSRange { (text as NSString).range(of: value) }

    func testNeighboursAreTheWordsOfTheSameSentence() {
        let sentence = phrase("Nie zdawał sobie sprawy, że pada.")
        func neighbour(_ range: NSRange, forward: Bool) -> ReaderNeighbour? {
            CrossPageSelection.neighbour(of: range, forward: forward, within: sentence, text: text, language: "pl")
        }
        XCTAssertEqual(neighbour(word("sprawy"), forward: true), .init(text: "że", extended: phrase("sprawy, że")))
        XCTAssertEqual(neighbour(word("zdawał"), forward: false), .init(text: "Nie", extended: phrase("Nie zdawał")))
        XCTAssertNil(neighbour(word("Nie"), forward: false), "the text begins")
        XCTAssertNil(neighbour(word("pada"), forward: true), "the sentence ends")
    }

    func testThePhraseIsMarkedInItsSentence() {
        let marked = ReaderSelectionExplanation.marking("sobie", in: "Nie zdawał sobie sprawy.")
        let runs = marked.runs.filter { $0.backgroundColor != nil }.map { String(marked[$0.range].characters) }
        XCTAssertEqual(runs, ["sobie"])
    }

    func testFirstTapSelectsTheWord() {
        XCTAssertEqual(CrossPageSelection.tapped(current: nil, word: word("zdawał"), text: text), word("zdawał"))
    }

    func testNeighbouringWordsExtendIncludingAcrossPunctuation() {
        let start = word("zdawał")
        let two = CrossPageSelection.tapped(current: start, word: word("sobie"), text: text)
        XCTAssertEqual(two, phrase("zdawał sobie"))
        let three = CrossPageSelection.tapped(current: two, word: word("sprawy"), text: text)
        XCTAssertEqual(three, phrase("zdawał sobie sprawy"))
        let four = CrossPageSelection.tapped(current: three, word: word("że"), text: text)
        XCTAssertEqual(four, phrase("zdawał sobie sprawy, że"), "A comma between words keeps them adjacent")
        let back = CrossPageSelection.tapped(current: start, word: word("Nie"), text: text)
        XCTAssertEqual(back, phrase("Nie zdawał"))
    }

    func testTappingAnEndWordShrinksAndTheOnlyWordClears() {
        let selection = phrase("zdawał sobie sprawy")
        XCTAssertEqual(CrossPageSelection.tapped(current: selection, word: word("zdawał"), text: text),
                       phrase("sobie sprawy"))
        XCTAssertEqual(CrossPageSelection.tapped(current: selection, word: word("sprawy"), text: text),
                       phrase("zdawał sobie"))
        XCTAssertNil(CrossPageSelection.tapped(current: word("sobie"), word: word("sobie"), text: text))
    }

    func testMiddleOrDistantWordStartsOver() {
        let selection = phrase("zdawał sobie sprawy")
        XCTAssertEqual(CrossPageSelection.tapped(current: selection, word: word("sobie"), text: text), word("sobie"))
        XCTAssertEqual(CrossPageSelection.tapped(current: word("Nie"), word: word("pada"), text: text), word("pada"))
    }

    func testParagraphBreakIsNotAdjacent() {
        XCTAssertEqual(CrossPageSelection.tapped(current: word("pada"), word: word("Nowy"), text: text), word("Nowy"))
    }

    func testWhitespaceAndPunctuationAreNotWords() {
        let newline = (text as NSString).range(of: "\n")
        XCTAssertFalse(CrossPageSelection.isWord(newline, text: text))
        XCTAssertFalse(CrossPageSelection.isWord((text as NSString).range(of: ","), text: text))
        XCTAssertFalse(CrossPageSelection.isWord(NSRange(location: NSNotFound, length: 0), text: text))
        XCTAssertTrue(CrossPageSelection.isWord(word("że"), text: text))
        let blank = CrossPageSelection.word(at: newline.location, text: text, language: "pl")
        XCTAssertFalse(CrossPageSelection.isWord(blank, text: text), "A press between paragraphs selects nothing")
    }
}
