import Foundation
import CryptoKit

struct ExamIdentity: Sendable {
    let scopeID: String
    let mode: CloudProviderMode
}

struct ExamAPIError: LocalizedError, Sendable {
    let code: String
    var status: Int? = nil
    var errorDescription: String? {
        switch code {
        case "UNSUPPORTED_EXAM_SCHEMA": return AppLanguage.text("The exam catalog uses an unsupported format.")
        case "ACCOUNT_CHANGED": return AppLanguage.text("The account changed. Refresh the exam catalog.")
        case "SIGN_IN_REQUIRED": return AppLanguage.text("Sign in using the selected translation provider in Settings.")
        case "DEVICE_LOCKED": return AppLanguage.text("Unlock your device to load the exam catalog.")
        default: return AppLanguage.format("Exam service unavailable (%@).", code)
        }
    }
}

/// Loads the exam catalog in the same identity domain as the translation provider.
actor ExamAPIClient {
    private let operatorSession: OperatorSession
    private let cloudSession: CloudSession
    private let client: any ContextAnalysisHTTPClient
    private let modeProvider: @Sendable () -> CloudProviderMode

    init(operatorSession: OperatorSession = .shared, cloudSession: CloudSession = .shared,
         client: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(session: URLSession(configuration: .ephemeral)),
         modeProvider: @escaping @Sendable () -> CloudProviderMode = { TranslationRequestSettings.current.mode }) {
        self.operatorSession = operatorSession; self.cloudSession = cloudSession
        self.client = client; self.modeProvider = modeProvider
    }

    private static func digest(_ text: String) -> String {
        SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    #if DEBUG
    private static var localConfiguration: (URL, String)? {
        let env = ProcessInfo.processInfo.environment
        guard let raw = env["EXAM_API_URL"], let url = URL(string: raw), url.scheme == "http",
              ["localhost", "127.0.0.1", "::1"].contains(url.host?.lowercased() ?? ""),
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
              let token = env["EXAM_LOCAL_API_TOKEN"], !token.isEmpty else { return nil }
        return (url, token)
    }
    #endif

    func identity() async throws -> ExamIdentity {
        let mode = modeProvider()
        #if DEBUG
        if let (url, _) = Self.localConfiguration {
            return ExamIdentity(scopeID: Self.digest("local|\(mode.rawValue)|\(url.absoluteString)"), mode: mode)
        }
        #endif
        if mode == .subscription {
            let lease = try await cloudSession.lease()
            return ExamIdentity(scopeID: Self.digest("cloud|\(lease.scopeID)|\(lease.userID)"), mode: mode)
        }
        guard let credentials = try await operatorSession.credentialsSnapshot(), !credentials.username.isEmpty,
              let subject = Self.localSubject(credentials.accessToken) else { throw ExamAPIError(code: "SIGN_IN_REQUIRED") }
        return ExamIdentity(scopeID: Self.digest("operator|\(BuiltinLibraryService.baseURL.absoluteString)|\(OperatorSession.clientID)|\(subject)"), mode: mode)
    }

    /// Used only to tell accounts apart; the server remains the authority for authentication.
    private static func localSubject(_ token: String) -> String? {
        let parts = token.split(separator: ".")
        guard parts.count == 3 else { return nil }
        var value = String(parts[1]).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        value += String(repeating: "=", count: (4 - value.count % 4) % 4)
        guard let bytes = Data(base64Encoded: value), let json = try? JSONSerialization.jsonObject(with: bytes) as? [String: Any],
              let sub = json["sub"] as? String, !sub.isEmpty else { return nil }
        return sub
    }

    private func get(_ route: String, expectedScope: String) async throws -> Data {
        let identity = try await identity()
        guard expectedScope == identity.scopeID else { throw ExamAPIError(code: "ACCOUNT_CHANGED") }
        #if DEBUG
        if let (base, token) = Self.localConfiguration {
            let data = try await direct(base: base, route: route, token: token)
            guard try await self.identity().scopeID == identity.scopeID else { throw ExamAPIError(code: "ACCOUNT_CHANGED") }
            return data
        }
        #endif
        if identity.mode == .subscription {
            let lease = try await cloudSession.lease()
            let bytes: Data
            do { bytes = try await cloudSession.send(route, expected: lease) }
            catch let error as CloudAPIError { throw ExamAPIError(code: error.code) }
            guard try await self.identity().scopeID == identity.scopeID else { throw ExamAPIError(code: "ACCOUNT_CHANGED") }
            return bytes
        }
        var lease = try await operatorSession.lease()
        do {
            let bytes = try await direct(base: BuiltinLibraryService.baseURL, route: route, token: lease.token)
            try await operatorSession.validate(lease)
            guard try await self.identity().scopeID == identity.scopeID else { throw ExamAPIError(code: "ACCOUNT_CHANGED") }
            return bytes
        } catch let error as ExamAPIError where error.status == 401 {
            lease = try await operatorSession.lease(rejected: lease)
            let bytes = try await direct(base: BuiltinLibraryService.baseURL, route: route, token: lease.token)
            try await operatorSession.validate(lease)
            guard try await self.identity().scopeID == identity.scopeID else { throw ExamAPIError(code: "ACCOUNT_CHANGED") }
            return bytes
        }
    }

    private func direct(base: URL, route: String, token: String) async throws -> Data {
        var request = URLRequest(url: base.appending(path: route))
        request.timeoutInterval = 25
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        let (data, response) = try await client.data(for: request)
        try Task.checkCancellation()
        guard (200..<300).contains(response.statusCode) else {
            let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
            let code = (root?["error"] as? [String: Any])?["code"] as? String ?? "HTTP_\(response.statusCode)"
            throw ExamAPIError(code: code, status: response.statusCode)
        }
        return data
    }

    func catalog(expectedScope: String) async throws -> [ExamCatalogEntry] {
        let bytes = try await get("v1/exams", expectedScope: expectedScope)
        let catalog = try JSONDecoder().decode(ExamCatalogEnvelope.self, from: bytes)
        guard catalog.schemaVersion == "1.1" else { throw ExamAPIError(code: "UNSUPPORTED_EXAM_SCHEMA") }
        return catalog.exams
    }
}
