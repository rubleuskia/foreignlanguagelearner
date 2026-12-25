import Foundation
import Security
import OSLog

/// The Google or Apple account the learner signed in with. The subject is the provider's stable user ID, so a profile keeps
/// its local data across sign-ins.
struct AccountIdentity: Sendable, Equatable {
    let provider: SignInProvider
    let subject: String
    let email: String?
    let name: String?
}

struct AccountKeychainError: Error, LocalizedError, Equatable {
    let operation: String
    let status: OSStatus
    var errorDescription: String? { AppLanguage.text("Could not access the account session in Keychain.") }
}

/// The cloud session of the signed-in account. `isOperator` only picks which library routes the app calls; the
/// backend checks the `operator` group on every request.
struct AccountCredentials: Codable, Sendable, Equatable {
    let clientID: String
    let apiURL: URL
    let subject: String
    let email: String?
    let name: String?
    var isOperator: Bool
    var accessToken: String
    var refreshToken: String
    var expiresAt: Date
}

protocol AccountCredentialStoring: Sendable {
    func load() throws -> AccountCredentials?
    func save(_ value: AccountCredentials?) throws
}

struct KeychainAccountCredentialStore: AccountCredentialStoring {
    private static let logger = Logger(subsystem: "com.rubleuskia.foreignlanguagelearner", category: "AccountSession")
    private func failure(_ operation: String, _ status: OSStatus) -> AccountKeychainError {
        Self.logger.error("Keychain \(operation, privacy: .public) failed: \(status, privacy: .public)")
        return AccountKeychainError(operation: operation, status: status)
    }
    private var lookup: [String: Any] { [kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "com.rubleuskia.foreignlanguagelearner.account",
        kSecAttrAccount as String: "account-session-v1"] }
    func load() throws -> AccountCredentials? {
        var query = lookup; query[kSecReturnData as String] = true; query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw failure("read", status) }
        guard let bytes = result as? Data else { throw AccountSessionError.storage }
        return try JSONDecoder().decode(AccountCredentials.self, from: bytes)
    }
    func save(_ value: AccountCredentials?) throws {
        guard let value else {
            let status = SecItemDelete(lookup as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else { throw failure("delete", status) }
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
    }
}

enum AccountSessionError: Error, LocalizedError {
    case signInRequired, denied, unavailable, storage, changed, notDeleted
    var errorDescription: String? {
        let message = switch self {
        case .signInRequired: "Sign in to your account in Settings."
        case .denied: "This account has no access to this feature."
        case .unavailable: "Sign-in is temporarily unavailable. Please try again."
        case .storage: "Could not access the account session in Keychain."
        case .changed: "The account changed. Refresh and try again."
        case .notDeleted: "The account was not deleted. Please try again."
        }
        return AppLanguage.text(message)
    }
}

/// The app's sign-in: Google or Apple through the Cognito pool's hosted login.
/// Any account of either can sign in; membership in the pool's `operator` group additionally opens
/// the full library and the operator backend, which the backend confirms on each call.
actor AccountSession {
    static let shared = AccountSession()
    static let operatorGroup = "operator"
    struct Lease: Sendable { let token: String; let generation: Int }
    /// The session a longer piece of work began in (`keepingSession`).
    @TaskLocal private static var kept: Int?
    static let clientID = (Bundle.main.object(forInfoDictionaryKey: "BookLibraryClientID") as? String)
        ?? "6lsol40jf4jq189v89ar5o73cu"
    static let loginURL: URL = {
        if let value = Bundle.main.object(forInfoDictionaryKey: "BookLibraryLoginURL") as? String,
           let url = URL(string: value), url.scheme == "https", url.host != nil, url.query == nil, url.fragment == nil { return url }
        return URL(string: "https://fll-operator-558378327643.auth.eu-north-1.amazoncognito.com")!
    }()
    /// Registered on the pool's app client.
    static let callbackURL = URL(string: "fll://operator/callback")!
    private let clientID: String
    private let loginURL: URL
    private let apiURL: URL
    private let store: any AccountCredentialStoring
    private let client: any ContextAnalysisHTTPClient
    private var generation = 0
    private var refreshing: Task<AccountCredentials, Error>?
    private var refreshID: UUID?

    init(clientID: String = AccountSession.clientID, loginURL: URL = AccountSession.loginURL,
         apiURL: URL = BuiltinLibraryService.baseURL, store: any AccountCredentialStoring = KeychainAccountCredentialStore(),
         client: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(
            session: URLSession(configuration: .ephemeral))) {
        self.clientID = clientID; self.loginURL = loginURL; self.apiURL = apiURL; self.store = store; self.client = client
    }
    /// The hosted sign-in that goes straight to the provider's own page.
    nonisolated func login(_ provider: SignInProvider) -> CognitoLogin {
        CognitoLogin(loginURL: loginURL, clientID: clientID, callbackURL: Self.callbackURL, identityProvider: provider.cognitoName,
            scope: "openid email profile aws.cognito.signin.user.admin")
    }
    func credentialsSnapshot() throws -> AccountCredentials? { try saved() }
    /// True only while a session of an `operator` group member is kept on this device.
    func isOperator() throws -> Bool { try saved()?.isOperator == true }
    private func saved() throws -> AccountCredentials? {
        guard let value = try store.load(), value.clientID == clientID, value.apiURL == apiURL else { return nil }
        return value
    }
    private func clear() throws {
        generation += 1; refreshing?.cancel(); refreshing = nil; refreshID = nil
        try store.save(nil)
    }
    /// Completes a sign-in: exchanges the authorization code, keeps the session and returns the provider's identity.
    func signIn(code: String, verifier: String) async throws -> AccountIdentity {
        try clear()
        let expected = generation
        let (credentials, claims) = try await Self.tokens(client: client, loginURL: loginURL, clientID: clientID, apiURL: apiURL, fields: [
            "grant_type": "authorization_code", "client_id": clientID, "redirect_uri": Self.callbackURL.absoluteString,
            "code": code, "code_verifier": verifier], previous: nil)
        guard generation == expected else { throw AccountSessionError.changed }
        guard let provider = claims?.identity?.provider else { throw AccountSessionError.unavailable }
        try store.save(credentials)
        return AccountIdentity(provider: provider, subject: credentials.subject, email: credentials.email, name: credentials.name)
    }
    #if DEBUG
    /// Keeps a session issued outside the app (`LiveTestSession`).
    func adopt(accessToken: String, refreshToken: String, expiresAt: Date, identity: AccountIdentity) throws {
        try clear()
        try store.save(AccountCredentials(clientID: clientID, apiURL: apiURL, subject: identity.subject, email: identity.email,
            name: identity.name, isOperator: false, accessToken: accessToken, refreshToken: refreshToken, expiresAt: expiresAt))
    }
    #endif
    func signOut() async throws {
        let previous = try saved()
        try clear() // A late refresh cannot restore the signed-out session, even if revocation fails.
        if let previous { try await revoke(previous.refreshToken) }
    }
    /// Deletes the account on the server (`DELETE /v1/me`) and then the session on this device. After a failure both stay, and
    /// the deletion can be repeated.
    func deleteAccount() async throws {
        func perform(_ token: String) async throws -> Int {
            var request = URLRequest(url: apiURL.appending(path: "v1/me"))
            request.httpMethod = "DELETE"; request.timeoutInterval = 40
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            return try await client.data(for: request).1.statusCode
        }
        var lease = try await lease()
        var status = try await perform(lease.token)
        try validate(lease)
        if status == 401 {
            lease = try await self.lease(rejected: lease)
            status = try await perform(lease.token)
            try validate(lease)
        }
        if status == 401 { throw AccountSessionError.signInRequired }
        guard status == 200 else { throw AccountSessionError.notDeleted }
        try clear() // The refresh token ended with the account, so there is nothing to revoke.
    }
    private func revoke(_ token: String) async throws {
        let (_, response) = try await client.data(for: Self.form(loginURL.appending(path: "oauth2/revoke"),
            ["token": token, "client_id": clientID]))
        guard response.statusCode == 200 else { throw AccountSessionError.unavailable }
    }
    /// Every request of `work` goes out in the session that is open now. When another account signs in meanwhile, the next
    /// request fails with `changed` instead of going out in its name.
    nonisolated func keepingSession(_ work: @MainActor @Sendable () async throws -> Void) async throws {
        try await Self.$kept.withValue(await generation, operation: work)
    }
    func validate(_ lease: Lease) throws {
        guard generation == lease.generation else { throw AccountSessionError.changed }
    }
    func lease(rejected: Lease? = nil) async throws -> Lease {
        if let rejected { try validate(rejected) }
        if let kept = Self.kept, kept != generation { throw AccountSessionError.changed }
        guard let saved = try saved() else { throw AccountSessionError.signInRequired }
        if saved.expiresAt.timeIntervalSinceNow > 60, saved.accessToken != rejected?.token {
            return Lease(token: saved.accessToken, generation: generation)
        }
        let expected = generation
        let task: Task<AccountCredentials, Error>
        let taskID: UUID
        if let refreshing, let refreshID { task = refreshing; taskID = refreshID }
        else {
            let client = client, clientID = clientID, apiURL = apiURL, loginURL = loginURL
            task = Task {
                try await Self.tokens(client: client, loginURL: loginURL, clientID: clientID, apiURL: apiURL, fields: [
                    "grant_type": "refresh_token", "client_id": clientID, "refresh_token": saved.refreshToken], previous: saved).credentials
            }
            taskID = UUID(); refreshing = task; refreshID = taskID
        }
        do {
            let next = try await task.value
            guard generation == expected else { throw AccountSessionError.changed }
            if refreshID == taskID {
                try store.save(next); refreshing = nil; refreshID = nil
            }
            guard let current = try self.saved() else { throw AccountSessionError.signInRequired }
            return Lease(token: current.accessToken, generation: generation)
        } catch {
            if generation == expected, refreshID == taskID {
                refreshing = nil; refreshID = nil
                if case AccountSessionError.signInRequired = error { try clear() }
            }
            throw error
        }
    }
    private static func form(_ url: URL, _ fields: [String: String]) -> URLRequest {
        var request = URLRequest(url: url)
        request.httpMethod = "POST"; request.timeoutInterval = 20
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = CognitoLogin.form(fields)
        return request
    }
    /// Calls the Cognito token endpoint. A refresh keeps the previous refresh token and identity and re-reads the group
    /// membership; a rejected grant means the session ended (revoked, expired or the user was removed).
    private static func tokens(client: any ContextAnalysisHTTPClient, loginURL: URL, clientID: String, apiURL: URL,
        fields: [String: String], previous: AccountCredentials?) async throws -> (credentials: AccountCredentials, claims: Claims?) {
        struct Tokens: Decodable {
            let access_token: String; let refresh_token: String?; let id_token: String?; let expires_in: Double
        }
        let (data, response) = try await client.data(for: form(loginURL.appending(path: "oauth2/token"), fields))
        Logger(subsystem: "ForeignLanguageLearner", category: "Login").info(
            "Token \(fields["grant_type"] ?? "-", privacy: .public) status=\(response.statusCode, privacy: .public)")
        guard response.statusCode == 200 else {
            let body = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
            if response.statusCode == 400, ["invalid_grant", "unauthorized_client"].contains(body?["error"] as? String ?? "") {
                throw previous == nil ? AccountSessionError.denied : AccountSessionError.signInRequired
            }
            throw AccountSessionError.unavailable
        }
        guard let tokens = try? JSONDecoder().decode(Tokens.self, from: data), !tokens.access_token.isEmpty, tokens.expires_in > 0,
              let refresh = tokens.refresh_token ?? previous?.refreshToken, !refresh.isEmpty else { throw AccountSessionError.unavailable }
        let claims = tokens.id_token.flatMap(Claims.init)
        guard let subject = previous?.subject ?? claims?.identity?.subject else { throw AccountSessionError.unavailable }
        let credentials = AccountCredentials(clientID: clientID, apiURL: apiURL, subject: subject,
            email: previous?.email ?? claims?.email, name: previous?.name ?? claims?.name,
            isOperator: claims.map { $0.groups.contains(operatorGroup) } ?? previous?.isOperator ?? false,
            accessToken: tokens.access_token, refreshToken: refresh, expiresAt: Date().addingTimeInterval(tokens.expires_in))
        return (credentials, claims)
    }

    /// ID token claims, which came straight from the Cognito token endpoint over TLS. Authority never depends on them:
    /// the backend checks the access token.
    struct Claims: Decodable {
        struct Identity: Decodable { let userId: String; let providerName: String }
        let email: String?; let name: String?; let groups: [String]; let identities: [Identity]
        enum CodingKeys: String, CodingKey { case email, name, identities, groups = "cognito:groups" }
        init(from decoder: any Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            email = try values.decodeIfPresent(String.self, forKey: .email)
            name = try values.decodeIfPresent(String.self, forKey: .name)
            groups = try values.decodeIfPresent([String].self, forKey: .groups) ?? []
            identities = try values.decodeIfPresent([Identity].self, forKey: .identities) ?? []
        }
        init?(_ idToken: String) {
            let segments = idToken.split(separator: ".", omittingEmptySubsequences: false)
            guard segments.count == 3, let payload = Data(base64URLEncoded: String(segments[1])),
                  let claims = try? JSONDecoder().decode(Self.self, from: payload) else { return nil }
            self = claims
        }
        /// The provider's own user ID, stable across sign-ins, so the account's local profile is found again.
        var identity: (provider: SignInProvider, subject: String)? {
            for item in identities where !item.userId.isEmpty {
                if let provider = SignInProvider.allCases.first(where: { $0.cognitoName == item.providerName }) { return (provider, item.userId) }
            }
            return nil
        }
    }
}
