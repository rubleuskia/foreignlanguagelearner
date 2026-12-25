import Foundation

/// What the reader asks about a sentence. The chips map to fixed kinds; `custom` carries the typed question.
enum SentenceQuestionKind: String, Codable, CaseIterable, Hashable, Sendable {
    case whyThisForm = "why_this_form"
    case grammar
    case otherMeanings = "other_meanings"
    case simpler
    case custom

    var title: String {
        switch self {
        case .whyThisForm: "Why this form?"
        case .grammar: "Grammar"
        case .otherMeanings: "Other meanings"
        case .simpler: "Say it simpler"
        case .custom: "Your question about this sentence"
        }
    }

    /// Chips that only make sense for a selected phrase inside the sentence.
    var needsSelection: Bool { self == .whyThisForm || self == .otherMeanings }

    static let chips: [SentenceQuestionKind] = [.whyThisForm, .grammar, .otherMeanings, .simpler]
}

/// Body of `v1/sentence-questions`. The field set is the contract: the server rejects any other field.
struct SentenceQuestionInput: Codable, Hashable, Sendable {
    var schemaVersion = 1
    let sentence: String
    let selectedText: String?
    let questionKind: SentenceQuestionKind
    let question: String?
    let sourceLanguage: String
    let targetLanguage: String

    static let maximumSentenceUTF16 = ContextAnalysisLimits.maximumSentenceUTF16
    static let maximumSelectionUTF16 = ContextAnalysisLimits.maximumSelectionUTF16
    static let maximumQuestionUTF16 = 300
    static let maximumAnswerUTF16 = 1_500

    enum CodingKeys: String, CodingKey {
        case schemaVersion = "schema_version", sentence, selectedText = "selected_text", questionKind = "question_kind"
        case question, sourceLanguage = "source_language", targetLanguage = "target_language"
    }

    init(sentence: String, selectedText: String?, questionKind: SentenceQuestionKind, question: String?,
         sourceLanguage: String, targetLanguage: String = "ru") {
        self.sentence = sentence
        self.selectedText = selectedText
        self.questionKind = questionKind
        self.question = question
        self.sourceLanguage = SourceLanguage.canonical(sourceLanguage)
        self.targetLanguage = targetLanguage
    }

    /// The nullable fields are always present: the server requires the exact field set.
    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(schemaVersion, forKey: .schemaVersion)
        try container.encode(sentence, forKey: .sentence)
        try container.encode(selectedText, forKey: .selectedText)
        try container.encode(questionKind, forKey: .questionKind)
        try container.encode(question, forKey: .question)
        try container.encode(sourceLanguage, forKey: .sourceLanguage)
        try container.encode(targetLanguage, forKey: .targetLanguage)
    }

    /// The same rules the server applies, so an invalid request never leaves the device.
    func validate() throws {
        guard SourceLanguage.supportedCodes.contains(sourceLanguage), targetLanguage == "ru" else { throw ContextAnalysisError.invalidLanguage }
        guard !sentence.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw ContextAnalysisError.invalidContext }
        guard sentence.utf16.count <= Self.maximumSentenceUTF16 else { throw ContextAnalysisError.inputTooLarge }
        if let selectedText {
            guard !selectedText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  selectedText.utf16.count <= Self.maximumSelectionUTF16,
                  sentence.contains(selectedText) else { throw ContextAnalysisError.invalidContext }
        } else if questionKind.needsSelection {
            throw ContextAnalysisError.invalidContext
        }
        switch questionKind {
        case .custom:
            guard let question, !question.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw ContextAnalysisError.invalidContext }
            guard question.utf16.count <= Self.maximumQuestionUTF16 else { throw ContextAnalysisError.inputTooLarge }
        default:
            guard question == nil else { throw ContextAnalysisError.invalidContext }
        }
    }
}

/// The person's questions left today, as the server counts them (per UTC day, across devices).
struct SentenceQuestionQuota: Codable, Hashable, Sendable {
    let limit: Int
    let used: Int
    let remaining: Int
}

struct SentenceQuestionAnswer: Hashable, Sendable {
    /// Plain text: what is on the screen is what the note of the dictionary keeps.
    let answer: String
    let quota: SentenceQuestionQuota?

    init(answer: String, quota: SentenceQuestionQuota?) {
        self.answer = MarkdownText.plain(answer)
        self.quota = quota
    }

    func validated() throws -> SentenceQuestionAnswer {
        let text = answer.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text.utf16.count <= SentenceQuestionInput.maximumAnswerUTF16 else { throw ContextAnalysisError.invalidOutput }
        return SentenceQuestionAnswer(answer: text, quota: quota)
    }
}
