import Foundation
import XCTest
import Security
@testable import ForeignLanguageLearner

@MainActor final class ExamServicesTests: XCTestCase {
    func testCatalogLoadsWithAccountSessionAndIsClearedAfterSignOut() async throws {
        let tokenPayload = Data(#"{"sub":"operator-subject"}"#.utf8).base64EncodedString()
        let credentials = AccountCredentials(clientID: "client", apiURL: BuiltinLibraryService.baseURL,
            subject: "operator", email: nil, name: nil, isOperator: true, accessToken: "header.\(tokenPayload).signature", refreshToken: "refresh",
            expiresAt: Date().addingTimeInterval(900))
        let keychain = ExamOperatorFaultStore(credentials)
        let http = ExamCatalogHTTPClient(body: #"""
            {"schema_version":"1.1","exams":[{"id":"b1-2024","revision":"r","title":"Egzamin B1","language":"pl",
             "level":"B1","audience":"adults","session":{"label":"June 2024","start_date":"2024-06-01","end_date":"2024-06-02"},
             "sections":[{"id":"listening","title":"L","max_score_units":100},{"id":"writing","title":"W","max_score_units":100}]}]}
            """#)
        let api = ExamAPIClient(operatorSession: AccountSession(clientID: "client", store: keychain), client: http,
                                modeProvider: { .personalKey })
        let store = ExamStore(api: api, canAccessCredentials: { true })

        await store.loadCatalog()
        XCTAssertNil(store.errorMessage)
        XCTAssertEqual(store.catalog.map(\.id), ["b1-2024"])
        XCTAssertEqual(store.catalog.first?.availableSectionIDs, ["listening"])
        let requests = await http.requests
        let request = try XCTUnwrap(requests.first)
        XCTAssertEqual(request.httpMethod, "GET")
        XCTAssertEqual(request.url?.path, "/v1/exams")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer header.\(tokenPayload).signature")

        keychain.failure = AccountKeychainError(operation: "read", status: errSecInteractionNotAllowed)
        await store.loadCatalog()
        XCTAssertNotNil(store.errorMessage)
        XCTAssertEqual(store.catalog.map(\.id), ["b1-2024"], "A temporary keychain failure keeps the visible catalog")

        keychain.failure = nil
        try keychain.save(nil)
        await store.loadCatalog()
        XCTAssertNotNil(store.errorMessage)
        XCTAssertTrue(store.catalog.isEmpty, "A signed-out account must not keep the previous catalog")
    }

    func testUnsupportedCatalogSchemaIsRejected() async throws {
        let tokenPayload = Data(#"{"sub":"operator-subject"}"#.utf8).base64EncodedString()
        let credentials = AccountCredentials(clientID: "client", apiURL: BuiltinLibraryService.baseURL,
            subject: "operator", email: nil, name: nil, isOperator: true, accessToken: "header.\(tokenPayload).signature", refreshToken: "refresh",
            expiresAt: Date().addingTimeInterval(900))
        let http = ExamCatalogHTTPClient(body: #"{"schema_version":"2.0","exams":[]}"#)
        let api = ExamAPIClient(operatorSession: AccountSession(clientID: "client", store: ExamOperatorFaultStore(credentials)),
                                client: http, modeProvider: { .personalKey })
        let identity = try await api.identity()
        do {
            _ = try await api.catalog(expectedScope: identity.scopeID)
            XCTFail("An unknown catalog schema must not be shown")
        } catch let error as ExamAPIError {
            XCTAssertEqual(error.code, "UNSUPPORTED_EXAM_SCHEMA")
        }
    }

    func testLockedDeviceDoesNotReadKeychain() async {
        let keychain = ExamOperatorFaultStore(nil)
        let api = ExamAPIClient(operatorSession: AccountSession(clientID: "client", store: keychain), modeProvider: { .personalKey })
        let locked = ExamStore(api: api, canAccessCredentials: { false })
        await locked.loadCatalog()
        XCTAssertEqual(keychain.readCount, 0)
        XCTAssertEqual(locked.errorMessage, ExamAPIError(code: "DEVICE_LOCKED").localizedDescription)
    }

    func testCatalogGroupsByLevelAndAudienceWithNewestSessionFirst() {
        func entry(_ id: String, level: String = "B1", audience: String = "adults", date: String) -> ExamCatalogEntry {
            ExamCatalogEntry(id: id, title: "Exam \(id)", level: level, audience: audience,
                session: ExamSession(label: date, startDate: date, endDate: date))
        }
        let entries = [entry("old", date: "2023-06-01"), entry("c2", level: "C2", date: "2024-06-01"),
            entry("child", audience: "children_youth", date: "2024-06-01"), entry("new", date: "2024-06-01"),
            entry("a2", level: "A2", date: "2024-06-01")]
        let groups = ExamCatalogGroup.groups(entries)
        XCTAssertEqual(groups.map(\.id), ["A2|adults", "B1|adults", "B1|children_youth", "C2|adults"])
        XCTAssertEqual(groups[1].exams.map(\.id), ["new", "old"])
        XCTAssertEqual(ExamCatalogGroup.groups(entries, search: "  old  ").flatMap(\.exams).map(\.id), ["old"])
        XCTAssertEqual(ExamCatalogGroup.groups(entries, search: "C2").flatMap(\.exams).map(\.id), ["c2"])
        XCTAssertTrue(ExamCatalogGroup.groups(entries, search: "absent").isEmpty)
    }

    func testExamWebURLUsesConfiguredOriginAndEncodesTheExamID() throws {
        let site = try XCTUnwrap(ExamWebConfiguration(baseURL: "https://exams.example.test/"))
        XCTAssertEqual(site.examURL(id: "pl-b1-2024.06")?.absoluteString, "https://exams.example.test/admin/exams/pl-b1-2024.06")
        XCTAssertEqual(site.examURL(id: "a b/c?d#e")?.absoluteString, "https://exams.example.test/admin/exams/a%20b%2Fc%3Fd%23e")
        XCTAssertNil(site.examURL(id: ".."))
        XCTAssertNil(site.examURL(id: ""))
        let prefixed = try XCTUnwrap(ExamWebConfiguration(baseURL: "https://example.test/site"))
        XCTAssertEqual(prefixed.examURL(id: "x")?.absoluteString, "https://example.test/site/admin/exams/x")
        XCTAssertEqual(ExamWebConfiguration(baseURL: "http://127.0.0.1:8774")?.examURL(id: "x")?.absoluteString,
                       "http://127.0.0.1:8774/admin/exams/x")
        XCTAssertNotNil(ExamWebConfiguration(baseURL: "http://localhost:8774"))
    }

    func testExamWebConfigurationRejectsUnsafeOrMissingOrigins() {
        for value in [nil, "", "  ", "$(EXAM_WEB_BASE_URL)", "http://exams.example.test", "http://192.168.1.2:8774",
                      "ftp://exams.example.test", "https://", "https://user:pass@exams.example.test",
                      "https://exams.example.test/?next=1", "https://exams.example.test/#top", "javascript:alert(1)"] {
            XCTAssertNil(ExamWebConfiguration(baseURL: value), "\(value ?? "nil") must not be accepted")
        }
    }

    func testExamWebConfigurationPrefersTheDebugEnvironmentOverride() {
        let info: [String: Any] = [ExamWebConfiguration.infoKey: "https://exams.example.test"]
        XCTAssertEqual(ExamWebConfiguration.resolve(info: info, environment: [:])?.baseURL.absoluteString, "https://exams.example.test")
        XCTAssertEqual(ExamWebConfiguration.resolve(info: info, environment: [ExamWebConfiguration.environmentKey: "http://127.0.0.1:8774"])?
            .baseURL.absoluteString, "http://127.0.0.1:8774")
        XCTAssertNil(ExamWebConfiguration.resolve(info: [ExamWebConfiguration.infoKey: ""], environment: [:]))
        XCTAssertNil(ExamWebConfiguration.resolve(info: [:], environment: [ExamWebConfiguration.environmentKey: "http://exams.example.test"]))
    }
}

private final class ExamOperatorFaultStore: AccountCredentialStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var credentials: AccountCredentials?
    private var storedFailure: Error?
    private var reads = 0
    init(_ credentials: AccountCredentials?) { self.credentials = credentials }
    var failure: Error? {
        get { lock.withLock { storedFailure } }
        set { lock.withLock { storedFailure = newValue } }
    }
    var readCount: Int { lock.withLock { reads } }
    func load() throws -> AccountCredentials? {
        try lock.withLock {
            reads += 1
            if let storedFailure { throw storedFailure }
            return credentials
        }
    }
    func save(_ value: AccountCredentials?) throws { lock.withLock { credentials = value } }
}

private actor ExamCatalogHTTPClient: ContextAnalysisHTTPClient {
    private let body: Data
    private(set) var requests: [URLRequest] = []
    init(body: String) { self.body = Data(body.utf8) }
    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        requests.append(request)
        guard request.url?.path == "/v1/exams" else { throw URLError(.badURL) }
        return (body, HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
    }
}
