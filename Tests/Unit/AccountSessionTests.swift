import XCTest
@testable import ForeignLanguageLearner

final class AccountSessionTests: XCTestCase {
    private let api = BuiltinLibraryService.baseURL
    private func credentials(expired: Bool = true, isOperator: Bool = true) -> AccountCredentials {
        .init(clientID: "client", apiURL: api, subject: "107", email: "operator@example.com", name: nil, isOperator: isOperator,
              accessToken: "old-access", refreshToken: "refresh", expiresAt: Date().addingTimeInterval(expired ? -10 : 900))
    }
    private func response(_ json: [String: Any], status: Int = 200) throws -> (Data, HTTPURLResponse) {
        (try JSONSerialization.data(withJSONObject: json), HTTPURLResponse(url: api, statusCode: status,
            httpVersion: nil, headerFields: nil)!)
    }
    private func tokens(groups: [String] = ["operator"]) throws -> (Data, HTTPURLResponse) {
        try response(["access_token": "new-access", "id_token": idToken(groups: groups), "expires_in": 900])
    }
    private func idToken(email: String = "operator@example.com", groups: [String] = ["operator"]) -> String {
        let payload = try! JSONSerialization.data(withJSONObject: ["email": email, "name": "Op", "cognito:username": "Google_107",
            "cognito:groups": groups, "identities": [["userId": "107", "providerName": "Google", "providerType": "Google"]]])
        return "e30.\(payload.base64URLEncoded).sig"
    }
    private func form(_ request: URLRequest) -> [String: String] {
        let query = String(data: request.httpBody ?? Data(), encoding: .utf8)!
        return Dictionary(uniqueKeysWithValues: URLComponents(string: "?" + query)!.queryItems!.map { ($0.name, $0.value ?? "") })
    }
    func testExpiredSessionRefreshesAndSurvivesRelaunchWithoutPassword() async throws {
        let store = LibraryMemoryStore(credentials())
        let client = LibraryHTTPClient([.success(try tokens())])
        let session = AccountSession(clientID: "client", store: store, client: client)
        let lease = try await session.lease()
        XCTAssertEqual(lease.token, "new-access")
        let requests = await client.requests
        XCTAssertEqual(requests[0].url?.path, "/oauth2/token")
        XCTAssertEqual(form(requests[0]), ["grant_type": "refresh_token", "client_id": "client", "refresh_token": "refresh"])
        XCTAssertNil(requests[0].value(forHTTPHeaderField: "Authorization"))
        XCTAssertEqual(store.value?.refreshToken, "refresh")
        let relaunched = AccountSession(clientID: "client", store: store, client: client)
        let next = try await relaunched.lease()
        XCTAssertEqual(next.token, lease.token)
        let count = await client.requests.count
        XCTAssertEqual(count, 1)
    }
    func testLiveTestSessionIsReadOnceAndAuthorizesRequests() async throws {
        let file = FileManager.default.temporaryDirectory.appending(path: "live-test-\(UUID().uuidString).json")
        let expires = Int(Date().timeIntervalSince1970) + 900
        try Data(#"{"access_token":"access","refresh_token":"refresh","expires_at":\#(expires)}"#.utf8).write(to: file)
        let test = try XCTUnwrap(LiveTestSession.take(from: file))
        XCTAssertNil(try LiveTestSession.take(from: file))
        let store = LibraryMemoryStore(nil)
        let session = AccountSession(clientID: "client", store: store, client: LibraryHTTPClient([]))
        try await session.adopt(accessToken: test.accessToken, refreshToken: test.refreshToken, expiresAt: test.expiresAt,
                                identity: LiveTestSession.identity)
        let lease = try await session.lease()
        XCTAssertEqual(lease.token, "access")
        XCTAssertEqual(store.value?.subject, "live-test")
        XCTAssertEqual(store.value?.isOperator, false)
    }
    func testDeletingTheAccountRefreshesARejectedTokenAndEndsTheSession() async throws {
        let store = LibraryMemoryStore(credentials(expired: false))
        let client = LibraryHTTPClient([.success(try response([:], status: 401)), .success(try tokens()), .success(try response(["deleted": true]))])
        try await AccountSession(clientID: "client", store: store, client: client).deleteAccount()
        XCTAssertNil(store.value)
        let requests = await client.requests
        XCTAssertEqual(requests.map { $0.url?.path }, ["/v1/me", "/oauth2/token", "/v1/me"])
        XCTAssertEqual(requests[2].httpMethod, "DELETE")
        XCTAssertEqual(requests[2].value(forHTTPHeaderField: "Authorization"), "Bearer new-access")
    }
    func testAFailedDeletionKeepsTheSession() async throws {
        let store = LibraryMemoryStore(credentials(expired: false))
        let client = LibraryHTTPClient([.success(try response([:], status: 500)), .failure(URLError(.timedOut))])
        let session = AccountSession(clientID: "client", store: store, client: client)
        for _ in 0..<2 {
            do { try await session.deleteAccount(); XCTFail("The deletion must fail") } catch { }
        }
        XCTAssertNotNil(store.value)
    }
    func testLoginGoesStraightToTheProviderWithPKCE() throws {
        let session = AccountSession(clientID: "client", store: LibraryMemoryStore(nil))
        let pkce = try CognitoPKCE()
        let login = session.login(.google)
        let url = pkce.loginURL(login)
        XCTAssertTrue(pkce.loginURL(session.login(.apple)).query()!.contains("identity_provider=SignInWithApple"))
        let query = Dictionary(uniqueKeysWithValues: URLComponents(url: url, resolvingAgainstBaseURL: false)!.queryItems!.map { ($0.name, $0.value!) })
        XCTAssertEqual(url.path, "/oauth2/authorize")
        XCTAssertEqual(query["identity_provider"], "Google")
        XCTAssertEqual(query["redirect_uri"], "fll://operator/callback")
        XCTAssertEqual(query["code_challenge_method"], "S256")
        XCTAssertTrue(query["scope"]!.split(separator: " ").contains("aws.cognito.signin.user.admin"))
        XCTAssertEqual(try pkce.code(from: URL(string: "fll://operator/callback?code=C&state=\(pkce.state)")!, login: login), "C")
        XCTAssertThrowsError(try pkce.code(from: URL(string: "fll://cloud/callback?code=C&state=\(pkce.state)")!, login: login))
        // Cognito ends its redirect with an empty fragment; only a fragment with content is refused.
        XCTAssertEqual(try pkce.code(from: URL(string: "fll://operator/callback?code=C&state=\(pkce.state)#")!, login: login), "C")
        XCTAssertThrowsError(try pkce.code(from: URL(string: "fll://operator/callback?code=C&state=\(pkce.state)#x")!, login: login))
        XCTAssertThrowsError(try pkce.code(from: URL(string: "fll://operator/callback?error=access_denied&error_description=Denied&state=\(pkce.state)")!,
            login: login)) { XCTAssertEqual($0 as? CognitoLoginError, .provider("access_denied: Denied")) }
    }
    func testPKCECallbackRequiresExactOriginStateAndSingleCode() throws {
        let login = AccountSession(clientID: "client", store: LibraryMemoryStore(nil)).login(.google)
        let pkce = try CognitoPKCE()
        XCTAssertEqual(43, pkce.verifier.count); XCTAssertEqual(43, pkce.challenge.count)
        XCTAssertNotEqual(pkce.verifier, pkce.challenge)
        let query = URLComponents(url: pkce.loginURL(login), resolvingAgainstBaseURL: false)!.queryItems!
        XCTAssertEqual(pkce.challenge, query.first(where: { $0.name == "code_challenge" })?.value)
        let valid = URL(string: "fll://operator/callback?state=\(pkce.state)&code=test%2Bcode")!
        XCTAssertEqual("test+code", try pkce.code(from: valid, login: login))
        for url in ["fll://other/callback?state=\(pkce.state)&code=x", "fll://operator/other?state=\(pkce.state)&code=x",
                    "fll://operator/callback?state=wrong&code=x", "fll://operator/callback?code=x",
                    "fll://operator/callback?state=\(pkce.state)&code=x&code=y", "fll://operator/callback?state=\(pkce.state)&code=",
                    "fll://operator/callback?state=\(pkce.state)&state=\(pkce.state)&code=x"] {
            XCTAssertThrowsError(try pkce.code(from: URL(string: url)!, login: login), url) {
                XCTAssertEqual($0 as? CognitoLoginError, .invalidCallback, url)
            }
        }
    }
    func testFormBodyIsSortedAndPercentEncoded() {
        let body = String(data: CognitoLogin.form(["redirect_uri": "fll://operator/callback", "code": "a+b c"]), encoding: .utf8)
        XCTAssertEqual(body, "code=a%2Bb%20c&redirect%5Furi=fll%3A%2F%2Foperator%2Fcallback")
    }
    func testAnyGoogleAccountSignsInWithItsGoogleSubjectAndGroups() async throws {
        for groups in [["operator"], []] {
            let store = LibraryMemoryStore(nil)
            let client = LibraryHTTPClient([.success(try response(["access_token": "access", "refresh_token": "new-refresh",
                "id_token": idToken(groups: groups), "expires_in": 900]))])
            let session = AccountSession(clientID: "client", store: store, client: client)
            let identity = try await session.signIn(code: "C", verifier: "V")
            XCTAssertEqual(identity, AccountIdentity(provider: .google, subject: "107", email: "operator@example.com", name: "Op"))
            XCTAssertEqual(store.value?.refreshToken, "new-refresh")
            let isOperator = try await session.isOperator()
            XCTAssertEqual(isOperator, !groups.isEmpty)
            let requests = await client.requests
            XCTAssertEqual(requests.count, 1) // No role probe: authority stays with the backend.
            XCTAssertEqual(form(requests[0]), ["grant_type": "authorization_code", "client_id": "client",
                "redirect_uri": "fll://operator/callback", "code": "C", "code_verifier": "V"])
        }
    }
    func testAppleAccountSignsInWithItsAppleSubject() async throws {
        let payload = try JSONSerialization.data(withJSONObject: ["email": "x@privaterelay.appleid.com",
            "identities": [["userId": "001.abc.12", "providerName": "SignInWithApple", "providerType": "SignInWithApple"]]])
        let store = LibraryMemoryStore(nil)
        let session = AccountSession(clientID: "client", store: store, client: LibraryHTTPClient([.success(try response(["access_token": "access",
            "refresh_token": "refresh", "id_token": "e30.\(payload.base64URLEncoded).sig", "expires_in": 900]))]))
        let identity = try await session.signIn(code: "C", verifier: "V")
        XCTAssertEqual(identity, AccountIdentity(provider: .apple, subject: "001.abc.12", email: "x@privaterelay.appleid.com", name: nil))
        XCTAssertEqual(store.value?.isOperator, false)
    }
    func testSignInWithoutAKnownIdentityIsNotSaved() async throws {
        let store = LibraryMemoryStore(nil)
        let payload = try JSONSerialization.data(withJSONObject: ["email": "a@example.com"])
        let client = LibraryHTTPClient([.success(try response(["access_token": "access", "refresh_token": "refresh",
            "id_token": "e30.\(payload.base64URLEncoded).sig", "expires_in": 900]))])
        let session = AccountSession(clientID: "client", store: store, client: client)
        do { _ = try await session.signIn(code: "C", verifier: "V"); XCTFail() }
        catch { XCTAssertEqual(error as? AccountSessionError, .unavailable); XCTAssertNil(store.value) }
    }
    func testRefreshReadsGroupMembershipAgain() async throws {
        let store = LibraryMemoryStore(credentials(isOperator: true))
        let session = AccountSession(clientID: "client", store: store, client: LibraryHTTPClient([.success(try tokens(groups: []))]))
        _ = try await session.lease()
        XCTAssertEqual(store.value?.isOperator, false)
        XCTAssertEqual(store.value?.subject, "107")
    }
    func testTemporaryRefreshFailurePreservesSessionButRevocationClearsIt() async throws {
        let store = LibraryMemoryStore(credentials())
        let client = LibraryHTTPClient([.failure(URLError(.notConnectedToInternet)),
            .success(try response(["error": "invalid_grant"], status: 400))])
        let session = AccountSession(clientID: "client", store: store, client: client)
        do { _ = try await session.lease(); XCTFail() } catch { XCTAssertNotNil(store.value) }
        do { _ = try await session.lease(); XCTFail() } catch { XCTAssertNil(store.value) }
    }
    func testLibraryRefreshesAfter401AndRetriesOnlyOneGet() async throws {
        let store = LibraryMemoryStore(credentials(expired: false))
        let auth = LibraryHTTPClient([.success(try tokens())])
        let session = AccountSession(clientID: "client", store: store, client: auth)
        let apiClient = LibraryHTTPClient([.success(try response([:], status: 401)),
            .success(try response(["books": []]))])
        let listing = try await BuiltinLibraryService(authentication: session, client: apiClient).books()
        XCTAssertTrue(listing.books.isEmpty); XCTAssertTrue(listing.full)
        let requests = await apiClient.requests
        XCTAssertEqual(requests.map { $0.value(forHTTPHeaderField: "Authorization") }, ["Bearer old-access", "Bearer new-access"])
        let refreshCount = await auth.requests.count
        XCTAssertEqual(refreshCount, 1)
    }
    func testSignedOutLibraryListsFreeBooksWithoutAuthorization() async throws {
        for stored in [nil, credentials(expired: false, isOperator: false)] {
        let session = AccountSession(clientID: "client", store: LibraryMemoryStore(stored), client: LibraryHTTPClient([]))
        let apiClient = LibraryHTTPClient([.success(try response(["books": [[
            "id": "saint-exupery-maly-ksiaze", "title": "Mały Książę", "language": "pl", "bytes": 1, "sha256": "x"]]]))])
        let listing = try await BuiltinLibraryService(authentication: session, client: apiClient).books()
        XCTAssertEqual(listing.books.map(\.id), ["saint-exupery-maly-ksiaze"]); XCTAssertFalse(listing.full)
        let requests = await apiClient.requests
        XCTAssertEqual(requests.map { $0.url?.path() }, ["/v1/library/free-books"])
        XCTAssertNil(requests.first?.value(forHTTPHeaderField: "Authorization"))
        }
    }
    func testSecond401DoesNotLoopAnd403DoesNotRefresh() async throws {
        for status in [401, 403] {
            let store = LibraryMemoryStore(credentials(expired: false))
            let auth = LibraryHTTPClient([.success(try tokens())])
            let session = AccountSession(clientID: "client", store: store, client: auth)
            let apiClient = LibraryHTTPClient([.success(try response([:], status: status)),
                .success(try response([:], status: status))])
            do { _ = try await BuiltinLibraryService(authentication: session, client: apiClient).books(); XCTFail() }
            catch { }
            let requests = await apiClient.requests
            let refreshCount = await auth.requests.count
            XCTAssertEqual(requests.count, status == 401 ? 2 : 1)
            XCTAssertEqual(refreshCount, status == 401 ? 1 : 0)
        }
    }
    func testConcurrentExpiredRequestsShareOneSuccessfulRefresh() async throws {
        let store = LibraryMemoryStore(credentials())
        let client = LibraryHTTPClient([.success(try tokens())], delayFirst: true)
        let session = AccountSession(clientID: "client", store: store, client: client)
        async let first = session.lease()
        async let second = session.lease()
        let leases = try await [first, second]
        XCTAssertEqual(leases.map(\.token), ["new-access", "new-access"])
        let count = await client.requests.count
        XCTAssertEqual(count, 1)
    }
    func testConcurrentExpiredRequestsShareRefreshAndLogoutCannotBeUndone() async throws {
        let store = LibraryMemoryStore(credentials())
        let client = LibraryHTTPClient([.success(try tokens()), .success(try response([:]))], delayFirst: true)
        let session = AccountSession(clientID: "client", store: store, client: client)
        let first = Task { try await session.lease() }
        let second = Task { try await session.lease() }
        while await client.requests.isEmpty { await Task.yield() }
        try await session.signOut()
        do { _ = try await first.value; XCTFail() } catch { }
        do { _ = try await second.value; XCTFail() } catch { }
        XCTAssertNil(store.value)
        let requests = await client.requests
        XCTAssertEqual(requests.count, 2) // One shared refresh and one revocation.
    }
}

private final class LibraryMemoryStore: AccountCredentialStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: AccountCredentials?
    init(_ value: AccountCredentials?) { stored = value }
    var value: AccountCredentials? { lock.withLock { stored } }
    func load() throws -> AccountCredentials? { value }
    func save(_ value: AccountCredentials?) throws { lock.withLock { stored = value } }
}
private actor LibraryHTTPClient: ContextAnalysisHTTPClient {
    var requests: [URLRequest] = []
    var script: [Result<(Data, HTTPURLResponse), Error>]
    let delayFirst: Bool
    init(_ script: [Result<(Data, HTTPURLResponse), Error>], delayFirst: Bool = false) {
        self.script = script; self.delayFirst = delayFirst
    }
    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        requests.append(request)
        let first = requests.count == 1
        guard !script.isEmpty else { throw URLError(.badServerResponse) }
        let result = script.removeFirst()
        if delayFirst && first { try? await Task.sleep(for: .milliseconds(150)) }
        return try result.get()
    }
}
