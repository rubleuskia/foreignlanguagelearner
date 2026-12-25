import XCTest
@testable import ForeignLanguageLearner

/// LIVE-02: the marks of the model are neither on the screen nor in the saved note. The same cases must hold on Android.
final class MarkdownTextTests: XCTestCase {
    func testMarksAreTakenOff() {
        let cases = [
            "Здесь **на świecie**, а *w świecie nauki* — нет.": "Здесь на świecie, а w świecie nauki — нет.",
            "***Важно***: __форма__ и _падеж_, `na` + ``Ms.``": "Важно: форма и падеж, na + Ms.",
            "## Почему\n\n- *na* + место\n* **w** + страна\n  + ещё\n1. Первое": "Почему\n\n• na + место\n• w + страна\n  • ещё\n1. Первое",
            "> Цитата\n---\n```text\nna świecie\n```\n~~нет~~": "Цитата\nna świecie\nнет",
            "**Форма *biernik* здесь**": "Форма biernik здесь",
            "Смотрите [словарь](https://example.com/a_b).": "Смотрите словарь.",
            "Один\n\n\n\nДва  ": "Один\n\nДва",
            "---": "",
        ]
        for (marked, plain) in cases { XCTAssertEqual(MarkdownText.plain(marked), plain) }
    }

    func testOrdinaryTextStays() {
        for text in ["Неверно: *w świecie, *na świat.", "2 * 3 * 4 = 24", "snake_case_name и __init", "Конец (na + Ms.) — «да»?", "a - b\n\nc [1] (2)"] {
            XCTAssertEqual(MarkdownText.plain(text), text.trimmingCharacters(in: .whitespaces))
        }
    }

    func testTheAnswerOfTheServerIsPlain() throws {
        XCTAssertEqual(try SentenceQuestionAnswer(answer: " **Да** ", quota: nil).validated().answer, "Да")
        XCTAssertThrowsError(try SentenceQuestionAnswer(answer: "---", quota: nil).validated())
    }
}
