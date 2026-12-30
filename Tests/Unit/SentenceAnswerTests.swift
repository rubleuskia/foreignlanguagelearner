import SwiftData
import XCTest
@testable import ForeignLanguageLearner

@MainActor final class SentenceAnswerTests: XCTestCase {
    private func input(_ kind: SentenceQuestionKind = .grammar, question: String? = nil, sentence: String = "Kot śpi.") -> SentenceQuestionInput {
        .init(sentence: sentence, selectedText: "śpi", questionKind: kind, question: question, sourceLanguage: "pl")
    }

    /// Closing the sheet or the app does not make the same question cost another request; any other question does.
    func testAnAnswerIsFoundOnlyForTheSameQuestion() throws {
        let container = try ModelContainer(for: Schema(ProfileSession.schema), configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let context = container.mainContext
        SentenceAnswer.keep("Настоящее время.", for: input(), in: context)
        SentenceAnswer.keep("Другой ответ.", for: input(), in: context)
        SentenceAnswer.keep("Потому что.", for: input(.custom, question: "Dlaczego?"), in: context)
        let reopened = ModelContext(container)
        XCTAssertEqual(SentenceAnswer.find(input(), in: reopened), "Настоящее время.")
        XCTAssertEqual(SentenceAnswer.find(input(.custom, question: "Dlaczego?"), in: reopened), "Потому что.")
        XCTAssertNil(SentenceAnswer.find(input(.custom, question: "Kto?"), in: reopened))
        XCTAssertNil(SentenceAnswer.find(input(.simpler), in: reopened))
        XCTAssertNil(SentenceAnswer.find(input(sentence: "Pies śpi."), in: reopened))
    }
}

@MainActor final class TranslationHelpStepTests: XCTestCase {
    private func allowance(premium: Bool = false, remaining: Int) -> LibraryAllowance {
        .init(premium: premium, premiumExpiresAt: nil, modelRequests: .init(limit: 100, used: 100 - remaining, remaining: remaining), limits: nil)
    }

    func testTheHelpNamesWhatIsReallyMissing() {
        func step(signedIn: Bool = true, analysis: Bool = true, _ allowance: LibraryAllowance?) -> TranslationHelpView.Step {
            TranslationHelpView.step(signedIn: signedIn, cloudAnalysis: analysis, allowance: allowance)
        }
        XCTAssertEqual(step(signedIn: false, nil), .signIn)
        XCTAssertEqual(step(analysis: false, allowance(remaining: 0)), .turnOn)
        XCTAssertEqual(step(allowance(remaining: 1)), .ready)
        XCTAssertEqual(step(nil), .ready, "An operator has no limits, and offline nothing is known")
        XCTAssertEqual(step(allowance(remaining: 0)), .usedUp(.trialExhausted))
        XCTAssertEqual(step(allowance(premium: true, remaining: 0)), .usedUp(.monthlyLimitReached))
    }
}
