import Foundation

/// A message sent from Settings and, once it is answered, the answer.
struct FeedbackMessage: Decodable, Sendable, Equatable, Identifiable {
    enum Status: String, Decodable, Sendable { case pending, answered }
    let id: String
    let text: String
    let status: Status
    let createdAt: Int
    let answer: String?
    let answeredAt: Int?
}

/// `GET /v1/feedback`: the account's messages, newest first, and how many may wait for an answer at once.
struct FeedbackList: Decodable, Sendable, Equatable {
    let pendingLimit: Int
    var items: [FeedbackMessage]
    var limitReached: Bool { items.count { $0.status == .pending } >= pendingLimit }
}

/// Body of `POST /v1/feedback`. The identifier makes a repeated request idempotent.
struct FeedbackDraft: Encodable, Sendable, Equatable {
    /// UTF-16 units, as the server counts them.
    static let maximumLength = 2000
    let schemaVersion = 1
    let feedbackId: String
    let text: String
    let client: SyncReport.Client

    /// The text as it is sent: trimmed, without control characters the server rejects.
    static func clean(_ text: String) -> String {
        String(String.UnicodeScalarView(text.unicodeScalars.filter {
            $0.properties.generalCategory != .control || $0 == "\n" || $0 == "\t"
        })).trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

enum FeedbackError: Error, LocalizedError, Equatable {
    case limitReached, notSent(Int), notLoaded(Int)
    var errorDescription: String? {
        switch self {
        case .limitReached: AppLanguage.text("Too many messages are waiting for an answer. You can write again after we answer one of them.")
        case .notSent(let status): AppLanguage.format("The message was not sent (%d). Please try again.", status)
        case .notLoaded(let status): AppLanguage.format("Your messages could not be loaded (%d). Please try again.", status)
        }
    }
}

/// Sends feedback of the signed-in account and reads the answers.
actor FeedbackService {
    private struct Failure: Decodable { struct Detail: Decodable { let code: String }; let error: Detail }
    private let authentication: AccountSession
    private let baseURL: URL
    private let client: any ContextAnalysisHTTPClient

    init(authentication: AccountSession = .shared, baseURL: URL = BuiltinLibraryService.baseURL,
         client: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(session: URLSession(configuration: .ephemeral))) {
        self.authentication = authentication; self.baseURL = baseURL; self.client = client
    }

    func list() async throws -> FeedbackList {
        let (data, status) = try await request("GET")
        guard status == 200 else { throw FeedbackError.notLoaded(status) }
        return try Self.decoder.decode(FeedbackList.self, from: data)
    }

    func send(_ draft: FeedbackDraft) async throws -> FeedbackMessage {
        let encoder = JSONEncoder()
        encoder.keyEncodingStrategy = .convertToSnakeCase
        let (data, status) = try await request("POST", body: encoder.encode(draft))
        guard status == 200 || status == 201 else {
            let code = try? Self.decoder.decode(Failure.self, from: data).error.code
            throw code == "FEEDBACK_LIMIT" ? FeedbackError.limitReached : .notSent(status)
        }
        return try Self.decoder.decode(FeedbackMessage.self, from: data)
    }

    private static var decoder: JSONDecoder {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return decoder
    }

    private func request(_ method: String, body: Data? = nil) async throws -> (Data, Int) {
        func perform(_ token: String) async throws -> (Data, HTTPURLResponse) {
            var request = URLRequest(url: baseURL.appending(path: "v1/feedback"))
            request.httpMethod = method
            request.httpBody = body
            if body != nil { request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            return try await client.data(for: request)
        }
        var lease = try await authentication.lease()
        var (data, response) = try await perform(lease.token)
        try await authentication.validate(lease)
        if response.statusCode == 401 {
            lease = try await authentication.lease(rejected: lease)
            (data, response) = try await perform(lease.token)
            try await authentication.validate(lease)
        }
        switch response.statusCode {
        case 401: throw AccountSessionError.signInRequired
        case 403: throw AccountSessionError.denied
        default: return (data, response.statusCode)
        }
    }
}
