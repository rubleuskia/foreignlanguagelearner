import Foundation

enum ContextAnalysisSubject: Equatable, Sendable {
    case dictionaryEntry(UUID)
    case preview(UUID)
}

struct ContextAnalysisRequest: Equatable, Sendable {
    let requestID: UUID
    let subject: ContextAnalysisSubject
    let revision: Int
    let selectedText: String
    let contextFragment: String
    let selectionLocationUTF16: Int
    let selectionLengthUTF16: Int
    let contextWasReduced: Bool
    let sourceLanguage: String
    let targetLanguage: String
    var translationOnly = false

    var wordsToExplain: [String] {
        translationOnly ? [] : ContextAnalysisWords.wordsToExplain(in: selectedText, language: sourceLanguage)
    }

    var maximumTranslationUTF16: Int {
        translationOnly ? ContextAnalysisLimits.maximumSentenceTranslationUTF16 : ContextAnalysisLimits.maximumDirectTranslationUTF16
    }
}

struct ContextualPhraseResult: Equatable, Sendable {
    let directTranslation: String
    let contextExplanation: String
    let diagnostics: ContextAnalysisDiagnostics?

    init(directTranslation: String, contextExplanation: String,
         diagnostics: ContextAnalysisDiagnostics? = nil) {
        self.directTranslation = directTranslation
        self.contextExplanation = contextExplanation
        self.diagnostics = diagnostics
    }
}

protocol ContextAnalysisProvider: Sendable {
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult
}

struct ContextAnalysisDiagnostics: Equatable, Sendable {
    /// The backend's request ID, for matching a result with server logs.
    let providerRequestID: String?
}

enum ContextAnalysisStatus: String, Codable, Equatable, Sendable {
    case idle
    case queued
    case analyzing
    case ready
    case unavailable
    case failed
}

enum ContextAnalysisError: String, Codable, Error, Equatable, Sendable {
    case invalidContext
    case invalidLanguage
    case inputTooLarge
    case missingConfiguration
    case unauthorized
    case forbidden
    case rateLimited
    case networkUnavailable
    case timeout
    case serverError
    case cancelled
    case busy
    case decodingFailure
    case invalidOutput
    case persistence
    case unknown
    case cloudOutcomeUnknown
    case cloudResultExpired
    case trialExhausted
    case questionLimitReached
    case monthlyLimitReached
    case dailyAttemptsReached
    /// The backend no longer serves this version of the app (`AppAPIClient`).
    case updateRequired
}

extension ContextAnalysisError {
    /// Signing in or enabling cloud analysis fixes the failure, another attempt does not: the screens show how to get translations.
    var needsSetup: Bool { self == .missingConfiguration || self == .unauthorized }
    /// The learner has an account and has not agreed yet to send text to the model.
    var needsConsent: Bool { self == .missingConfiguration }
    /// The free requests are used up for good: only Premium gives more, so the screens show it.
    var needsPremium: Bool { self == .trialExhausted }
    /// Another attempt may succeed now, which it cannot for want of an account or before a used-up limit starts anew.
    var allowsRetry: Bool {
        !needsSetup && !needsPremium && self != .questionLimitReached && self != .monthlyLimitReached && self != .dailyAttemptsReached
            && self != .updateRequired
    }
    /// The requests of the account have run out, for life, for the month or for the day, or this version of the app is no longer
    /// served: the automatic translation of a book sends nothing more after this answer.
    var stopsAutomaticTranslation: Bool {
        self == .trialExhausted || self == .monthlyLimitReached || self == .dailyAttemptsReached || self == .updateRequired
    }
    /// Requests the account gets later lift it: the next month or Premium. The attempts of a day and a refused version of the app
    /// are not in the account's answer.
    var endsWithNewRequests: Bool { self == .trialExhausted || self == .monthlyLimitReached }

    var userMessage: String {
        switch self {
        case .invalidContext: "The saved source context is missing or no longer matches this phrase."
        case .invalidLanguage: "The source or target language code is invalid."
        case .inputTooLarge: "Select a shorter phrase or use less surrounding context."
        case .missingConfiguration: "Turn on cloud analysis to use contextual translation."
        case .unauthorized: "Sign in to your account to use contextual translation."
        case .forbidden: "This account does not have access to contextual translation."
        case .rateLimited: "Contextual translation is temporarily rate limited. Try again later."
        case .networkUnavailable: "A network connection is required for contextual translation."
        case .timeout: "Contextual translation timed out. Try again."
        case .serverError: "The contextual translation service is temporarily unavailable."
        case .cancelled: "Contextual translation was cancelled."
        case .busy: "Another context analysis is already queued. Try again when it finishes."
        case .decodingFailure, .invalidOutput: "The service returned an unusable response."
        case .persistence: "The analysis could not be saved. Your previous result is unchanged."
        case .cloudOutcomeUnknown: "The provider may have processed this request. It will not be sent again automatically. Your allowance was released."
        case .cloudResultExpired: "This cloud result has expired. Select the text again to make a new request."
        case .trialExhausted: "You have used all free contextual translation requests."
        case .questionLimitReached: "You have used today's questions. More tomorrow."
        case .monthlyLimitReached: "You have used all contextual translations for this month. New ones start on the 1st."
        case .dailyAttemptsReached: "Too many requests today. Try again tomorrow."
        case .updateRequired: "This version of the app is no longer supported. Update the app to continue."
        case .unknown: "Context analysis failed for an unknown reason."
        }
    }
}

enum ContextAnalysisLimits {
    static let maximumSelectionUTF16 = 256
    static let maximumSentenceUTF16 = 1_400
    static let maximumSentenceTranslationUTF16 = 2_800
    static let maximumContextUTF16 = 1_400
    static let retryContextUTF16 = 700
    static let maximumDirectTranslationUTF16 = 512
    static let maximumContextExplanationUTF16 = 2_000
}

enum ContextAnalysisText {
    static func normalized(_ text: String) -> String {
        text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }
}

/// Filter function words by language, never by token length: short content words still matter.
enum ContextAnalysisWords {
    static func wordsToExplain(in text: String, language: String) -> [String] {
        let code = language.lowercased().split(whereSeparator: { $0 == "-" || $0 == "_" }).first.map(String.init) ?? language
        let excluded = functionWords[code] ?? []
        return text.split(whereSeparator: \.isWhitespace).map(String.init).filter { word in
            let normalized = word.precomposedStringWithCanonicalMapping.trimmingCharacters(in: .punctuationCharacters).lowercased()
            return !normalized.isEmpty && !excluded.contains(normalized)
        }
    }

    private static let functionWords: [String: Set<String>] = [
        "pl": ["a", "aby", "acz", "aczkolwiek", "ale", "albo", "ani", "aż", "bez", "bo", "bowiem",
               "by", "chociaż", "choć", "czy", "czyli", "dla", "do", "gdy", "gdyby", "gdyż", "i",
               "iż", "jak", "jakby", "jeśli", "jeżeli", "ku", "lecz", "lub", "mimo", "między",
               "na", "nad", "o", "obok", "od", "oraz", "oto", "pod", "podczas", "po", "pomimo",
               "ponad", "ponieważ", "poprzez", "poza", "pred", "przed", "przez", "przy", "się",
               "u", "w", "we", "według", "więc", "wobec", "wśród", "z", "za", "zamiast", "ze", "że", "żeby"],
        "en": ["a", "an", "and", "as", "at", "but", "by", "for", "from", "if", "in", "into",
               "nor", "of", "on", "or", "the", "to", "with", "without"],
        "de": ["aber", "als", "am", "an", "auf", "aus", "bei", "das", "der", "die", "ein", "eine",
               "für", "im", "in", "mit", "nach", "oder", "ohne", "und", "von", "vor", "zu", "zum", "zur"],
        "fr": ["à", "au", "aux", "avec", "car", "dans", "de", "des", "du", "en", "et", "la", "le",
               "les", "mais", "ou", "par", "pour", "sans", "sur", "un", "une"],
        "it": ["a", "al", "alla", "con", "da", "dal", "dalla", "di", "del", "della", "e", "ed", "gli", "i", "il", "in", "la", "le", "lo", "ma", "o", "per", "su", "un", "una", "uno"],
        "es": ["a", "al", "con", "de", "del", "el", "en", "la", "las", "los", "o", "para", "pero",
               "por", "sin", "un", "una", "y"]
    ]
}
