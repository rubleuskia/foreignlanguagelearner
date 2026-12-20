import Foundation
import Security
import OSLog

struct OperatorKeychainError: Error, LocalizedError, Equatable {
    let operation: String
    let status: OSStatus
    var errorDescription: String? { AppLanguage.text("Could not access the library session in Keychain.") }
}

struct OperatorCredentials: Codable, Sendable, Equatable {
    let clientID: String
    let apiURL: URL
    /// The Google account's email (or the Cognito user name when Google shares none), shown in Settings.
    let username: String
    var accessToken: String
    var refreshToken: String
    var expiresAt: Date
}

protocol OperatorCredentialStoring: Sendable {
    func load() throws -> OperatorCredentials?
    func save(_ value: OperatorCredentials?) throws
}

struct KeychainOperatorCredentialStore: OperatorCredentialStoring {
    private static let logger = Logger(subsystem: "com.rubleuskia.foreignlanguagelearner", category: "OperatorSession")
    private func failure(_ operation: String, _ status: OSStatus) -> OperatorKeychainError {
        Self.logger.error("Keychain \(operation, privacy: .public) failed: \(status, privacy: .public)")
        return OperatorKeychainError(operation: operation, status: status)
    }
    private var lookup: [String: Any] { [kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "com.rubleuskia.foreignlanguagelearner.operator",
        kSecAttrAccount as String: "operator-session-v2"] }
    func load() throws -> OperatorCredentials? {
        var query = lookup; query[kSecReturnData as String] = true; query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw failure("read", status) }
        guard let bytes = result as? Data else { throw OperatorSessionError.storage }
        return try JSONDecoder().decode(OperatorCredentials.self, from: bytes)
    }
    func save(_ value: OperatorCredentials?) throws {
        guard let value else {
            let status = SecItemDelete(lookup as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else { throw failure("delete", status) }
            try OperatorAccessTokenStore.delete()
            return
        }
        let fields: [String: Any] = [kSecValueData as String: try JSONEncoder().encode(value),
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        let status = SecItemUpdate(lookup as CFDictionary, fields as CFDictionary)
        if status != errSecSuccess {
            guard status == errSecItemNotFound else { throw failure("update", status) }
            let added = SecItemAdd(lookup.merging(fields) { _, new in new } as CFDictionary, nil)
            guard added == errSecSuccess else { throw failure("add", added) }
        }
        try OperatorAccessTokenStore.delete()
    }
}

enum OperatorSessionError: Error, LocalizedError {
    case signInRequired, denied, unavailable, storage, changed, notConfigured
    var errorDescription: String? {
        let message = switch self {
        case .signInRequired: "Sign in to the built-in library in Settings."
        case .denied: "This Google account does not have the library operator role."
        case .unavailable: "Library sign-in is temporarily unavailable. Please try again."
        case .storage: "Could not access the library session in Keychain."
        case .changed: "The library session changed. Refresh the catalog."
        case .notConfigured: "Library sign-in is not configured in this build."
        }
        return AppLanguage.text(message)
    }
}

/// Private operator session, separate from Apple/subscription credentials and personal OpenAI keys. The operator signs in with
/// Google through the operator Cognito pool; membership in its `operator` group grants the role, which the backend confirms.
actor OperatorSession {
    static let shared = OperatorSession()
    struct Lease: Sendable { let token: String; let generation: Int }
    static let clientID = (Bundle.main.object(forInfoDictionaryKey: "BookLibraryClientID") as? String)
        ?? "6lsol40jf4jq189v89ar5o73cu"
    static let loginURL: URL = {
        if let value = Bundle.main.object(forInfoDictionaryKey: "BookLibraryLoginURL") as? String,
           let url = URL(string: value), url.scheme == "https", url.host != nil, url.query == nil, url.fragment == nil { return url }
        return URL(string: "https://fll-operator-558378327643.auth.eu-north-1.amazoncognito.com")!
    }()
    static let callbackURL = URL(string: "fll://operator/callback")!
    private let clientID: String
    private let loginURL: URL
    private let apiURL: URL
    private let store: any OperatorCredentialStoring
    private let client: any ContextAnalysisHTTPClient
    private var generation = 0
    private var refreshing: Task<OperatorCredentials, Error>?
    private var refreshID: UUID?

    init(clientID: String = OperatorSession.clientID, loginURL: URL = OperatorSession.loginURL,
         apiURL: URL = BuiltinLibraryService.baseURL, store: any OperatorCredentialStoring = KeychainOperatorCredentialStore(),
         client: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(
            session: URLSession(configuration: .ephemeral))) {
        self.clientID = clientID; self.loginURL = loginURL; self.apiURL = apiURL; self.store = store; self.client = client
    }
    /// The hosted sign-in that goes straight to Google's account chooser.
    nonisolated var login: CognitoLogin {
        CognitoLogin(loginURL: loginURL, clientID: clientID, callbackURL: Self.callbackURL, identityProvider: "Google",
            scope: "openid email profile aws.cognito.signin.user.admin")
    }
    func username() throws -> String? { try saved()?.username }
    func credentialsSnapshot() throws -> OperatorCredentials? { try saved() }
    private func saved() throws -> OperatorCredentials? {
        guard let value = try store.load(), value.clientID == clientID, value.apiURL == apiURL else { return nil }
        return value
    }
    private func clear() throws {
        generation += 1; refreshing?.cancel(); refreshing = nil; refreshID = nil
        try store.save(nil)
    }
    /// Completes a Google sign-in: exchanges the authorization code and keeps the session only for an operator.
    func signIn(code: String, verifier: String) async throws {
        try clear()
        let expected = generation
        let credentials = try await Self.tokens(client: client, loginURL: loginURL, clientID: clientID, apiURL: apiURL, fields: [
            "grant_type": "authorization_code", "client_id": clientID, "redirect_uri": Self.callbackURL.absoluteString,
            "code": code, "code_verifier": verifier], previous: nil)
        guard generation == expected else { throw OperatorSessionError.changed }
        // Confirm operator authority through the backend, not just a successful Google sign-in.
        var request = URLRequest(url: apiURL.appending(path: "v1/me"))
        request.setValue("Bearer \(credentials.accessToken)", forHTTPHeaderField: "Authorization")
        let (data, response) = try await client.data(for: request)
        guard generation == expected else { throw OperatorSessionError.changed }
        let profile = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        guard response.statusCode == 200, profile?["role"] as? String == "operator" else {
            try? await revoke(credentials.refreshToken)
            throw response.statusCode == 401 || response.statusCode == 403 ? OperatorSessionError.denied : OperatorSessionError.unavailable
        }
        try store.save(credentials)
    }
    func signOut() async throws {
        let previous = try saved()
        try clear() // A late refresh cannot restore the signed-out session, even if revocation fails.
        if let previous { try await revoke(previous.refreshToken) }
    }
    private func revoke(_ token: String) async throws {
        let (_, response) = try await client.data(for: Self.form(loginURL.appending(path: "oauth2/revoke"),
            ["token": token, "client_id": clientID]))
        guard response.statusCode == 200 else { throw OperatorSessionError.unavailable }
    }
    func validate(_ lease: Lease) throws {
        guard generation == lease.generation else { throw OperatorSessionError.changed }
    }
    func lease(rejected: Lease? = nil) async throws -> Lease {
        if let rejected { try validate(rejected) }
        guard let saved = try saved() else { throw OperatorSessionError.signInRequired }
        if saved.expiresAt.timeIntervalSinceNow > 60, saved.accessToken != rejected?.token {
            return Lease(token: saved.accessToken, generation: generation)
        }
        let expected = generation
        let task: Task<OperatorCredentials, Error>
        let taskID: UUID
        if let refreshing, let refreshID { task = refreshing; taskID = refreshID }
        else {
            let client = client, clientID = clientID, apiURL = apiURL, loginURL = loginURL
            task = Task {
                try await Self.tokens(client: client, loginURL: loginURL, clientID: clientID, apiURL: apiURL, fields: [
                    "grant_type": "refresh_token", "client_id": clientID, "refresh_token": saved.refreshToken], previous: saved)
            }
            taskID = UUID(); refreshing = task; refreshID = taskID
        }
        do {
            let next = try await task.value
            guard generation == expected else { throw OperatorSessionError.changed }
            if refreshID == taskID {
                try store.save(next); refreshing = nil; refreshID = nil
            }
            guard let current = try self.saved() else { throw OperatorSessionError.signInRequired }
            return Lease(token: current.accessToken, generation: generation)
        } catch {
            if generation == expected, refreshID == taskID {
                refreshing = nil; refreshID = nil
                if case OperatorSessionError.signInRequired = error { try clear() }
            }
            throw error
        }
    }
    private static func form(_ url: URL, _ fields: [String: String]) -> URLRequest {
        var request = URLRequest(url: url)
        request.httpMethod = "POST"; request.timeoutInterval = 20
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = CloudSession.form(fields)
        return request
    }
    /// Calls the Cognito token endpoint. A refresh keeps the previous refresh token and account name; a rejected grant means
    /// the session ended (revoked, expired or the user was removed) and a new sign-in is required.
    private static func tokens(client: any ContextAnalysisHTTPClient, loginURL: URL, clientID: String, apiURL: URL,
        fields: [String: String], previous: OperatorCredentials?) async throws -> OperatorCredentials {
        struct Tokens: Decodable {
            let access_token: String; let refresh_token: String?; let id_token: String?; let expires_in: Double
        }
        let (data, response) = try await client.data(for: form(loginURL.appending(path: "oauth2/token"), fields))
        guard response.statusCode == 200 else {
            let body = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
            if response.statusCode == 400, ["invalid_grant", "unauthorized_client"].contains(body?["error"] as? String ?? "") {
                throw previous == nil ? OperatorSessionError.denied : OperatorSessionError.signInRequired
            }
            throw OperatorSessionError.unavailable
        }
        guard let tokens = try? JSONDecoder().decode(Tokens.self, from: data), !tokens.access_token.isEmpty, tokens.expires_in > 0,
              let refresh = tokens.refresh_token ?? previous?.refreshToken, !refresh.isEmpty,
              let name = previous?.username ?? tokens.id_token.flatMap(accountName) else { throw OperatorSessionError.unavailable }
        return OperatorCredentials(clientID: clientID, apiURL: apiURL, username: name, accessToken: tokens.access_token,
            refreshToken: refresh, expiresAt: Date().addingTimeInterval(tokens.expires_in))
    }
    /// The display name from the ID token, which came straight from the Cognito token endpoint over TLS. Authority never
    /// depends on it: the backend checks the access token.
    private static func accountName(_ idToken: String) -> String? {
        struct Claims: Decodable { let email: String?; let username: String?; let cognitoUsername: String?
            enum CodingKeys: String, CodingKey { case email, username, cognitoUsername = "cognito:username" } }
        let segments = idToken.split(separator: ".", omittingEmptySubsequences: false)
        guard segments.count == 3, let payload = Data(base64URLEncoded: String(segments[1])),
              let claims = try? JSONDecoder().decode(Claims.self, from: payload) else { return nil }
        return [claims.email, claims.cognitoUsername, claims.username].compactMap { $0 }.first { !$0.isEmpty }
    }
}
