import Foundation

protocol ContextAnalysisHTTPClient: Sendable {
    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse)
}

actor URLSessionContextAnalysisHTTPClient: ContextAnalysisHTTPClient {
    private let session: URLSession

    init(session: URLSession = .shared) { self.session = session }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse else {
            throw ContextAnalysisError.serverError
        }
        return (data, response)
    }
}

/// Body of `v1/listening-choices`. The field set is the contract: the server rejects any other field.
struct ListeningPayload: Encodable, Sendable {
    let schemaVersion = 1
    let phrase: String
    let dictionaryTranslation: String
    let sourceLanguage: String
    let targetLanguage: String
    enum CodingKeys: String, CodingKey {
        case schemaVersion = "schema_version", phrase, dictionaryTranslation = "dictionary_translation"
        case sourceLanguage = "source_language", targetLanguage = "target_language"
    }
    static let maximumPhraseUTF16 = ContextAnalysisLimits.maximumSentenceUTF16
    static let maximumTranslationUTF16 = 4_000

    init(_ input: ListeningInput) {
        phrase = input.phrase; dictionaryTranslation = input.dictionaryTranslation
        sourceLanguage = SourceLanguage.canonical(input.sourceLanguage); targetLanguage = input.targetLanguage
    }
    /// Only these language pairs are served; others keep the offline choices.
    var isSupported: Bool { SourceLanguage.supportedCodes.contains(sourceLanguage) && targetLanguage == "ru" }
    func validate() throws {
        guard isSupported else { throw ContextAnalysisError.invalidLanguage }
        guard !phrase.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !dictionaryTranslation.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw ContextAnalysisError.invalidContext
        }
        guard phrase.utf16.count <= Self.maximumPhraseUTF16,
              dictionaryTranslation.utf16.count <= Self.maximumTranslationUTF16 else { throw ContextAnalysisError.inputTooLarge }
    }
}

/// LLM requests through the shared backend, authorized by the Google sign-in (`AccountSession`). The server chooses the
/// model and prompts. Every request carries an idempotency key: a retry with the same key never pays for the model twice.
actor AccountTranslationClient {
    static let shared = AccountTranslationClient()

    struct Reply<Result: Sendable>: Sendable {
        let requestID: String
        let result: Result
    }

    private struct Envelope<Result: Decodable>: Decodable {
        let schema_version: Int
        let request_id: String
        let state: String
        let result: Result?
    }
    private struct ErrorBody: Decodable {
        struct Detail: Decodable { let code: String }
        let error: Detail
    }

    private let session: AccountSession
    private let baseURL: URL
    private let client: any ContextAnalysisHTTPClient
    private let sleep: @Sendable (Duration) async throws -> Void
    /// The longest time spent waiting for a running request; the server reports a request running longer as `outcome_unknown`.
    private let pollingBudget: Duration

    init(session: AccountSession = .shared, baseURL: URL = BuiltinLibraryService.baseURL,
         client: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(session: URLSession(configuration: .ephemeral)),
         pollingBudget: Duration = .seconds(30),
         sleep: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) {
        self.session = session; self.baseURL = baseURL; self.client = client
        self.pollingBudget = pollingBudget; self.sleep = sleep
    }

    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        let payload = CloudTranslationPayload(request)
        try payload.validate(kind: "context")
        struct Value: Decodable, Sendable {
            let phrase_translation: String
            let word_explanations: [CloudRequestEnvelope.ResultValue.Word]
        }
        let reply = try await run("v1/context-analyses", body: Self.encode(payload), as: Value.self)
        return try ContextAnalysisReply.result(translation: reply.result.phrase_translation,
            rows: reply.result.word_explanations, request: request, requestID: reply.requestID)
    }

    func explain(_ input: WordExplanationInput) async throws -> WordExplanation {
        let payload = CloudTranslationPayload(input)
        try payload.validate(kind: "word")
        return try await run("v1/word-explanations", body: Self.encode(payload), as: WordExplanation.self).result.validated()
    }

    func listeningChoices(_ input: ListeningInput) async throws -> ListeningChoices {
        let payload = ListeningPayload(input)
        try payload.validate()
        struct Value: Decodable, Sendable { let distractors: [String] }
        let reply = try await run("v1/listening-choices", body: Self.encode(payload), as: Value.self)
        // The dictionary translation stays the correct answer whatever the model returned.
        return try ListeningChoices(correct: input.dictionaryTranslation, distractors: reply.result.distractors).validated()
    }

    private static func encode(_ value: some Encodable) throws -> Data {
        let encoder = JSONEncoder(); encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return try encoder.encode(value)
    }

    /// Submits a request and waits for its result. `key` is fixed for every retry of this request: a lost response, an expired
    /// access token or a too-close Lambda deadline resend the same key, so the server returns the original request.
    func run<Result: Decodable & Sendable>(_ path: String, body: Data, as: Result.Type,
                                            key: UUID = UUID()) async throws -> Reply<Result> {
        let keyText = key.uuidString.lowercased()
        do {
            var envelope: Envelope<Result> = try await send(path, method: "POST", body: body, key: keyText, requestID: key)
            let started = ContinuousClock.now
            var delay = Duration.milliseconds(500)
            while true {
                switch envelope.state {
                case "succeeded":
                    guard envelope.schema_version == 1, let result = envelope.result else { throw ContextAnalysisError.invalidOutput }
                    return Reply(requestID: envelope.request_id, result: result)
                case "failed": throw ContextAnalysisError.serverError
                case "outcome_unknown": throw ContextAnalysisError.cloudOutcomeUnknown
                case "running": break
                default: throw ContextAnalysisError.invalidOutput
                }
                guard ContinuousClock.now - started + delay <= pollingBudget else { throw ContextAnalysisError.timeout }
                try await sleep(delay)
                try Task.checkCancellation()
                delay = min(delay * 2, .seconds(4))
                envelope = try await send("v1/requests/by-key/\(keyText)", method: "GET", body: nil, key: nil, requestID: key)
            }
        } catch is CancellationError {
            throw ContextAnalysisError.cancelled
        } catch let error as AccountSessionError {
            throw Self.map(error)
        }
    }

    /// One logical call: refreshes a rejected access token once, retries a transient network failure once and a too-close
    /// server deadline twice, always with the same idempotency key.
    private func send<Result: Decodable>(_ path: String, method: String, body: Data?, key: String?,
                                         requestID: UUID) async throws -> Envelope<Result> {
        var lease = try await session.lease()
        var refreshed = false, networkRetried = false, deadlineRetries = 0
        while true {
            try Task.checkCancellation()
            var request = URLRequest(url: baseURL.appending(path: path))
            request.httpMethod = method
            request.timeoutInterval = 45
            request.setValue("Bearer \(lease.token)", forHTTPHeaderField: "Authorization")
            request.setValue("application/json", forHTTPHeaderField: "Accept")
            if let body {
                request.httpBody = body
                request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            }
            if let key { request.setValue(key, forHTTPHeaderField: "Idempotency-Key") }
            let data: Data, response: HTTPURLResponse
            do { (data, response) = try await client.data(for: request) }
            catch let error as URLError {
                let mapped = Self.map(error)
                guard !networkRetried, mapped == .networkUnavailable || mapped == .timeout else { throw mapped }
                networkRetried = true
                continue
            }
            try await session.validate(lease)
            let code = (try? JSONDecoder().decode(ErrorBody.self, from: data))?.error.code
            switch response.statusCode {
            case 200, 202:
                guard let envelope = try? JSONDecoder().decode(Envelope<Result>.self, from: data) else {
                    throw ContextAnalysisError.decodingFailure
                }
                return envelope
            case 401 where !refreshed:
                refreshed = true
                lease = try await session.lease(rejected: lease)
                continue
            case 503 where code == "DEADLINE_TOO_CLOSE" && deadlineRetries < 2:
                deadlineRetries += 1
                continue
            default:
                await DiagnosticLog.shared.record(.init(event: "account_request_failed", error: Self.map(status: response.statusCode, code: code),
                    requestID: requestID, httpStatus: response.statusCode, serverCode: code))
                throw Self.map(status: response.statusCode, code: code)
            }
        }
    }

    static func map(status: Int, code: String?) -> ContextAnalysisError {
        switch (status, code) {
        case (401, _): .unauthorized
        case (403, "TRIAL_EXHAUSTED"): .trialExhausted // The lifetime free trial of a user without the operator role.
        case (403, _): .forbidden
        case (429, _): .rateLimited // The daily model limit (ADMISSION_UNAVAILABLE) or API Gateway throttling.
        case (409, _): .invalidOutput // IDEMPOTENCY_CONFLICT: the key was reused for another body, an app defect.
        case (410, _): .cloudResultExpired
        case (413, _): .inputTooLarge
        case (400, "INVALID_LANGUAGE"): .invalidLanguage
        case (400, _): .invalidContext
        case (408, _), (504, _): .timeout
        default: .serverError
        }
    }

    static func map(_ error: URLError) -> ContextAnalysisError {
        switch error.code {
        case .cancelled: .cancelled
        case .timedOut: .timeout
        default: .networkUnavailable
        }
    }

    static func map(_ error: AccountSessionError) -> ContextAnalysisError {
        switch error {
        case .signInRequired: .unauthorized
        case .denied: .forbidden
        case .unavailable: .serverError
        case .storage: .persistence
        case .changed: .cancelled
        }
    }
}

/// Turns a validated context-analysis result into the phrase translation and the word breakdown saved with a dictionary entry.
enum ContextAnalysisReply {
    static func result(translation: String, rows: [CloudRequestEnvelope.ResultValue.Word], request: ContextAnalysisRequest,
                       requestID: String?) throws -> ContextualPhraseResult {
        let direct = translation.trimmingCharacters(in: .whitespacesAndNewlines)
        let words = rows.map { row in
            (row.source_word.trimmingCharacters(in: .whitespacesAndNewlines), row.lemma.trimmingCharacters(in: .whitespacesAndNewlines),
             row.meaning.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        guard !direct.isEmpty, direct.utf16.count <= request.maximumTranslationUTF16,
              words.map(\.0) == request.wordsToExplain, words.allSatisfy({ !$0.1.isEmpty && !$0.2.isEmpty }) else {
            throw ContextAnalysisError.invalidOutput
        }
        let explanation = words.map { "\($0.0) — \($0.1) — \($0.2)" }.joined(separator: "\n\n")
        guard explanation.utf16.count <= ContextAnalysisLimits.maximumContextExplanationUTF16 else { throw ContextAnalysisError.invalidOutput }
        return ContextualPhraseResult(directTranslation: direct, contextExplanation: explanation,
                                      diagnostics: .init(providerRequestID: requestID))
    }
}

struct AccountContextAnalysisProvider: ContextAnalysisProvider {
    var client: AccountTranslationClient = .shared
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult { try await client.analyze(request) }
}
