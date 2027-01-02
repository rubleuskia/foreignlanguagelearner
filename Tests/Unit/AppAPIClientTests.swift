import XCTest
@testable import ForeignLanguageLearner

final class AppAPIClientTests: XCTestCase {
    private actor Transport: ContextAnalysisHTTPClient {
        private(set) var requests: [URLRequest] = []
        private let status: Int, body: String
        init(status: Int = 200, body: String = "{}") { self.status = status; self.body = body }
        func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
            requests.append(request)
            return (Data(body.utf8), HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!)
        }
    }
    private actor Refusals { private(set) var count = 0; func add() { count += 1 } }

    private let refusals = Refusals()
    private static let refusal = #"{"schema_version":1,"error":{"code":"UPDATE_REQUIRED"}}"#

    private func client(_ transport: Transport) -> AppAPIClient {
        let refusals = refusals
        return AppAPIClient(transport: transport, host: "api.example.invalid", client: "ios/1.2.0/7.1/release") { await refusals.add() }
    }

    func testOnlyTheBackendLearnsTheVersion() async throws {
        let transport = Transport(), client = client(transport)
        for address in ["https://api.example.invalid/v1/me", "https://login.example.invalid/oauth2/token", "https://files.example.invalid/book"] {
            _ = try await client.data(for: URLRequest(url: URL(string: address)!))
        }
        let sent = await transport.requests.map { $0.value(forHTTPHeaderField: "X-Client") }
        XCTAssertEqual(sent, ["ios/1.2.0/7.1/release", nil, nil])
    }

    /// The backend reads exactly this form (`ClientVersion` in ForeignLanguageLearner.PrivateCloud) and serves any other.
    func testTheVersionOfThisBuildIsOneTheBackendReads() {
        XCTAssertNotNil(ClientVersion.current.wholeMatch(of: /ios\/\d{1,4}\.\d{1,4}\.\d{1,4}\/\d{1,10}(\.\d{1,10}){0,2}\/debug/), ClientVersion.current)
    }

    func testARefusedVersionAsksForAnUpdate() async throws {
        do {
            _ = try await client(Transport(status: 426, body: Self.refusal)).data(for: URLRequest(url: URL(string: "https://api.example.invalid/v1/me")!))
            XCTFail("The refusal passed as an answer")
        } catch { XCTAssertEqual(error as? ContextAnalysisError, .updateRequired) }
        let count = await refusals.count
        XCTAssertEqual(count, 1)
    }

    func testOtherAnswersPassUnchanged() async throws {
        for (host, status, body) in [("api", 426, "{}"), ("api", 403, Self.refusal), ("login", 426, Self.refusal)] {
            let (_, response) = try await client(Transport(status: status, body: body))
                .data(for: URLRequest(url: URL(string: "https://\(host).example.invalid/v1/me")!))
            XCTAssertEqual(response.statusCode, status)
        }
        let count = await refusals.count
        XCTAssertEqual(count, 0)
    }

    /// Translation shows the reason at once: no second attempt and no "network unavailable".
    func testTheReasonReachesTheScreens() {
        XCTAssertEqual(ContextAnalysisError.updateRequired.userMessage, "This version of the app is no longer supported. Update the app to continue.")
        XCTAssertFalse(ContextAnalysisError.updateRequired.endsWithNewRequests)
    }

    @MainActor func testTheStoreButtonNeedsTheIDOfTheApp() {
        XCTAssertEqual(AppUpdateGate(required: true, storeID: "1234567890").storeURL?.absoluteString, "https://apps.apple.com/app/id1234567890")
        for missing in [nil, "", "$(APP_STORE_ID)", "12a"] { XCTAssertNil(AppUpdateGate(required: true, storeID: missing).storeURL) }
    }
}
