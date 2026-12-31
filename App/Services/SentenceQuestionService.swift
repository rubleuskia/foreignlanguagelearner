import SwiftUI

protocol SentenceQuestionServing: Sendable {
    func ask(_ input: SentenceQuestionInput) async throws -> SentenceQuestionAnswer
    /// A guest is offered to sign in instead of the questions.
    @MainActor var needsSignIn: Bool { get }
}

extension SentenceQuestionServing {
    @MainActor var needsSignIn: Bool { false }
}

/// Questions about a sentence go to the app server, which counts them per person and day. Repeating a
/// question in the same app run returns the kept answer without spending a question.
actor SentenceQuestionService: SentenceQuestionServing {
    private var answers: [SentenceQuestionInput: SentenceQuestionAnswer] = [:]
    private var generation = AnswerCache.generation
    /// The newest count from the server: a kept answer must not bring back the count it was given with.
    private var quota: SentenceQuestionQuota?
    private let client: AccountTranslationClient

    init(client: AccountTranslationClient = .shared) { self.client = client }

    @MainActor var needsSignIn: Bool { AccountModel.shared.profile.isGuest }

    func ask(_ input: SentenceQuestionInput) async throws -> SentenceQuestionAnswer {
        try input.validate()
        if generation != AnswerCache.generation { answers = [:]; generation = AnswerCache.generation }
        if let answer = answers[input] { return SentenceQuestionAnswer(answer: answer.answer, quota: quota) }
        try await ContextAnalysisSettings.requireCloudAnalysis()
        let answer = try await client.askSentence(input)
        try Task.checkCancellation()
        answers[input] = answer
        if let value = answer.quota { quota = value }
        if answers.count > 100 { answers.removeValue(forKey: answers.keys.first!) }
        return answer
    }
}

private struct SentenceQuestionServiceKey: EnvironmentKey {
    static let defaultValue: any SentenceQuestionServing = SentenceQuestionService()
}

extension EnvironmentValues {
    var sentenceQuestionService: any SentenceQuestionServing {
        get { self[SentenceQuestionServiceKey.self] }
        set { self[SentenceQuestionServiceKey.self] = newValue }
    }
}
