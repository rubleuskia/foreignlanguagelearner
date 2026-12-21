import XCTest
@testable import ForeignLanguageLearner

final class ListeningPracticeTests: XCTestCase {

    func testDictionaryAnswerPreservesExactTextAndRejectsMatchingDistractor() throws {
        let answer = "  Он согласился.  "
        let choices = ListeningChoices(correct: answer, distractors: ["Он отказался.", "Он предложил.", "Он признался.", "Он попросил."])
        XCTAssertEqual(try choices.validated().correct, answer)
        XCTAssertThrowsError(try ListeningChoices(correct: answer, distractors: ["Он согласился.", "Он предложил.", "Он признался.", "Он попросил."]).validated())
    }

    func testRejectsMissingDuplicateAndEmptyChoices() {
        XCTAssertThrowsError(try ListeningChoices(correct: "да", distractors: ["нет"]).validated())
        XCTAssertThrowsError(try ListeningChoices(correct: "да", distractors: [" Да ", "нет", "возможно", "позже"]).validated())
        XCTAssertThrowsError(try ListeningChoices(correct: "да", distractors: ["", "нет", "возможно", "позже"]).validated())
    }
}
