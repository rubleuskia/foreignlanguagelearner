import XCTest
@testable import ForeignLanguageLearner

/// LIVE-01: a sentence of a book, in subtitles and in plain text. The same cases must hold on Android.
final class BookSentencesTests: XCTestCase {
    private func cues(_ texts: String...) -> TranscriptDocument {
        TranscriptDocument(segments: texts.enumerated().map { .init(start: Double($0.offset), end: Double($0.offset + 1), text: $0.element) })
    }
    private func plain(_ text: String) -> TranscriptDocument { TranscriptDocument(segments: [.init(start: nil, end: nil, text: text)]) }

    private func sentences(_ document: TranscriptDocument) -> [String] {
        BookSentenceRanges.ranges(in: document).map { (document.text as NSString).substring(with: $0) }
    }

    /// The passage for the model and the dictionary, and the sentence each screen finds in it again.
    private func passage(_ phrase: String, in document: TranscriptDocument, file: StaticString = #filePath, line: UInt = #line) throws
        -> (passage: String, sentence: String) {
        let selection = (document.text as NSString).range(of: phrase)
        XCTAssertNotEqual(selection.location, NSNotFound, file: file, line: line)
        let context = try XCTUnwrap(SelectionContext.around(selection, in: document), file: file, line: line)
        let sentence = try XCTUnwrap(ContextSentenceExtractor.sentence(text: context.text, selection: context.selection), file: file, line: line)
        let chosen = BookText.inOneLine(phrase)
        XCTAssertEqual((context.text as NSString).substring(with: context.selection), chosen, file: file, line: line)
        XCTAssertEqual((sentence.text as NSString).substring(with: sentence.selection), chosen, file: file, line: line)
        return (context.text, sentence.text)
    }

    private let split = "Mam ważny powód: ten\ndorosły to mój najlepszy przyjaciel na"

    func testASentenceGoesOnOverTheLinesOfACueAndOverTheNextCue() throws {
        let document = cues("Proszę o wybaczenie.", split, "świecie. Mam też inny.")
        let whole = "Mam ważny powód: ten dorosły to mój najlepszy przyjaciel na świecie."
        for phrase in ["ważny", "ten\ndorosły", "na\n\nświecie"] {
            let found = try passage(phrase, in: document)
            XCTAssertEqual(found.sentence, whole)
            XCTAssertEqual(found.passage, "Proszę o wybaczenie. \(whole) Mam też inny.")
        }
    }

    /// The sentence of the live check, wrapped by the subtitles of the book.
    func testTheSentenceOfTheLiveCheckIsWhole() throws {
        let document = cues("Proszę dzieci o wybaczenie za zadedykowanie książki dorosłemu.",
                            "Mam niebagatelne usprawiedliwienie: ten dorosły to\nmój najlepszy przyjaciel na świecie.")
        XCTAssertEqual(try passage("usprawiedliwienie", in: document).sentence,
                       "Mam niebagatelne usprawiedliwienie: ten dorosły to mój najlepszy przyjaciel na świecie.")
    }

    func testAParagraphOfAPlainTextEndsItsSentence() throws {
        let document = plain("Rozdział pierwszy\n\nKot śpi\nna oknie. Pies\r\nbiega\r\n\r\nKoniec")
        XCTAssertEqual(sentences(document), ["Rozdział pierwszy", "Kot śpi\nna oknie.", "Pies\r\nbiega", "Koniec"])
        let found = try passage("śpi", in: document)
        XCTAssertEqual(found.sentence, "Kot śpi na oknie.")
        XCTAssertEqual(found.passage, "Rozdział pierwszy\n\nKot śpi na oknie. Pies biega")
        XCTAssertEqual(try passage("biega", in: document).passage, "Kot śpi na oknie. Pies biega\n\nKoniec")
    }

    func testASelectionOverTwoSentencesKeepsBoth() throws {
        XCTAssertEqual(BookSentenceRanges.union(of: [NSRange(location: 0, length: 4), NSRange(location: 5, length: 4), NSRange(location: 10, length: 4)],
                                                touching: NSRange(location: 3, length: 4)), NSRange(location: 0, length: 9))
        XCTAssertNil(BookSentenceRanges.union(of: [NSRange(location: 0, length: 4)], touching: NSRange(location: 4, length: 2)))
        let found = try passage("śpi. Pies", in: plain("Raz. Kot śpi. Pies biega. Dwa."))
        XCTAssertEqual(found.sentence, "Kot śpi. Pies biega.")
        XCTAssertEqual(found.passage, "Raz. Kot śpi. Pies biega. Dwa.")
        for selection in [NSRange(location: 0, length: 0), NSRange(location: 5, length: 5), NSRange(location: NSNotFound, length: 1)] {
            XCTAssertNil(ContextSentenceExtractor.sentence(text: "Raz. Dwa.", selection: selection))
        }
    }

    func testEmojiAndAnEqualWordBeforeTheSelectionDoNotMoveIt() throws {
        let document = cues("😀 Kot i\nkot. Drugi", "kot 😀 śpi.")
        let last = (document.text as NSString).range(of: "kot 😀")
        let context = try XCTUnwrap(SelectionContext.around(last, in: document))
        XCTAssertEqual(context.text, "😀 Kot i kot. Drugi kot 😀 śpi.")
        XCTAssertEqual(context.selection, (context.text as NSString).range(of: "kot 😀"))
    }

    /// Automatic subtitles have no punctuation: the whole video must not become one sentence.
    func testCuesWithoutPunctuationAreSentencesOfTheirOwn() throws {
        let line = "a potem jeszcze raz idziemy do tego samego sklepu na rogu"
        let document = TranscriptDocument(segments: (0..<60).map { .init(start: Double($0), end: Double($0 + 1), text: "\(line) \($0)") })
        XCTAssertEqual(BookSentenceRanges.ranges(in: document), document.ranges)
        XCTAssertEqual(try passage("sklepu na rogu 7", in: document).sentence, "\(line) 7")
        XCTAssertEqual(PhraseAudioTiming.sentenceRange(for: (document.text as NSString).range(of: "rogu 7"), in: document, duration: 60), 7...8)
        // As long as a request takes it, it is one sentence.
        XCTAssertEqual(sentences(cues("Kot", "śpi")), ["Kot\n\nśpi"])
    }

    /// 1,400 units for the model, and the dictionary file refuses a passage of more than 2,000.
    func testAPassageHasTheLengthARequestTakes() throws {
        let long = (0..<400).map { "słowo\($0)" }.joined(separator: " ") + "."
        for phrase in ["słowo0", "słowo200", "słowo399"] {
            let found = try passage("\(phrase)", in: plain("Kot śpi. \(long) Pies biega."))
            XCTAssertLessThanOrEqual(found.passage.utf16.count, 1_400)
            XCTAssertGreaterThan(found.passage.utf16.count, 1_350)
            XCTAssertTrue(found.passage.hasPrefix("słowo"), "whole words")
        }
        // The neighbours go first.
        let sentence = String(repeating: "słowo ", count: 230) + "koniec."
        XCTAssertEqual(try passage("koniec", in: plain("Kot śpi. \(sentence) Pies biega.")).passage, sentence)
    }

    /// The folded passage of a practice card has its phrase in it.
    func testAFoldedPassageShowsTheSentenceOfThePhrase() throws {
        let before = "Stary listonosz szedł powoli przez cały park i długo patrzył na wysokie drzewa, a potem na niebo."
        func folded(_ sentence: String, _ phrase: String) throws -> ContextSentence {
            let text = "\(before) \(sentence)"
            let found = try XCTUnwrap(ContextSentenceExtractor.folded(text, selection: (text as NSString).range(of: phrase)))
            XCTAssertEqual((found.text as NSString).substring(with: found.selection), phrase)
            return found
        }
        let short = "Powiedział dzień dobry sąsiadce i poszedł dalej."
        XCTAssertEqual(try folded(short, "dzień dobry").text, short)
        let long = "Przy bramie spotkał sąsiadkę, zdjął czapkę, powiedział jej dzień dobry i zapytał, czy nie wie, gdzie mieszka nowy nauczyciel muzyki, bo ma dla niego list."
        let cut = try folded(long, "dzień dobry").text
        XCTAssertEqual(cut, "Przy bramie spotkał sąsiadkę, zdjął czapkę, powiedział jej dzień dobry i zapytał, czy nie wie, gdzie mieszka nowy nauczyciel muzyki, bo ma…")
        XCTAssertEqual(try folded(long, "nauczyciel").text.prefix(11), "…sąsiadkę, ")
        XCTAssertLessThanOrEqual(cut.count, 142)
        XCTAssertEqual(try folded(long, "Przy bramie").text.prefix(12), "Przy bramie ")
        XCTAssertNil(ContextSentenceExtractor.folded("Kot śpi.", selection: NSRange(location: 0, length: 3)))
    }

    /// The question goes with the sentence in one line, and the server requires the selected words to be in it.
    func testAQuestionAboutAPhraseOverALineBreakIsValid() throws {
        let document = cues(split, "świecie.")
        let range = try XCTUnwrap(BookSentenceRanges.ranges(in: document).first)
        let sentence = BookText.inOneLine((document.text as NSString).substring(with: range))
        let input = SentenceQuestionInput(sentence: sentence, selectedText: BookText.inOneLine("na\n\nświecie"), questionKind: .whyThisForm,
                                          question: nil, sourceLanguage: "pl")
        XCTAssertNoThrow(try input.validate())
        XCTAssertEqual(input.selectedText, "na świecie")
    }

    /// R5-IOS2-01: the page shows a line break as a space, and "Ask" refused such a phrase: it had two spaces, its sentence one.
    @MainActor func testAPhraseChosenOnThePageOverACueCanBeAskedAbout() throws {
        let document = cues("Proszę o wybaczenie.", split, "świecie. Mam też inny.")
        let page = BookTextPagination.readingText(document)
        let whole = "Mam ważny powód: ten dorosły to mój najlepszy przyjaciel na świecie."
        for (shown, phrase) in [("na  świecie", "na świecie"), ("ten dorosły", "ten dorosły"), ("ważny", "ważny")] {
            let range = (page as NSString).range(of: shown)
            let selection = try XCTUnwrap(BookPagedTranscriptView.selection(range, on: page, of: document, language: "pl"))
            XCTAssertEqual(selection.text, phrase)
            XCTAssertEqual(selection.range, range)
            XCTAssertTrue(try XCTUnwrap(selection.context).text.contains(whole))
            XCTAssertNoThrow(try SentenceQuestionInput(sentence: whole, selectedText: selection.text, questionKind: .whyThisForm,
                                                       question: nil, sourceLanguage: "pl").validate(), phrase)
        }
        XCTAssertNil(BookPagedTranscriptView.selection(NSRange(location: 0, length: 0), on: page, of: document, language: "pl"))
    }

    /// What the model gets for a breakdown.
    func testTheRequestOfABreakdownHasTheWholeSentence() throws {
        let document = cues("Proszę o wybaczenie.", split, "świecie. Mam też inny.")
        let context = SelectionContext.around((document.text as NSString).range(of: "ten\ndorosły"), in: document)
        let request = try ContextAnalysisRequestBuilder.build(.init(subject: .preview(UUID()), revision: 1, expectedSelectedText: "ten dorosły",
                                                                    context: context, sourceLanguage: "pl", targetLanguage: "ru"))
        XCTAssertEqual(request.selectedText, "ten dorosły")
        XCTAssertEqual(request.contextFragment,
                       "Proszę o wybaczenie. Mam ważny powód: ten dorosły to mój najlepszy przyjaciel na świecie. Mam też inny.")
        XCTAssertFalse(request.contextWasReduced)
    }

    func testTheAudioOfASentenceGoesOnOverItsCues() {
        let document = cues("Proszę o wybaczenie.", split, "świecie. Mam też inny.")
        let selection = (document.text as NSString).range(of: "ważny")
        XCTAssertEqual(PhraseAudioTiming.sentenceRange(for: selection, in: document, duration: 10), 1...3)
    }
}
