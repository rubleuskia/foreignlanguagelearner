import Foundation
import XCTest
@testable import ForeignLanguageLearner

@MainActor
final class FeedbackTests: XCTestCase {
    private struct Store: AccountCredentialStoring {
        func load() throws -> AccountCredentials? {
            AccountCredentials(clientID: "client", apiURL: URL(string: "https://api.example.test")!, subject: "s", email: nil, name: nil,
                isOperator: false, accessToken: "token", refreshToken: "refresh", expiresAt: .distantFuture)
        }
        func save(_ value: AccountCredentials?) throws { }
    }
    private actor Client: ContextAnalysisHTTPClient {
        private let status: Int, body: String
        private(set) var requests: [URLRequest] = []
        init(_ status: Int, _ body: String) { self.status = status; self.body = body }
        func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
            requests.append(request)
            return (Data(body.utf8), HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!)
        }
    }
    /// Records the drafts and fails the first `failures` of them.
    private actor Server {
        private(set) var drafts: [FeedbackDraft] = []
        private var failures: [any Error]
        private var list: FeedbackList
        init(failures: [any Error] = [], waiting: Int = 0) {
            self.failures = failures
            list = FeedbackList(pendingLimit: 3, items: (0..<waiting).map { FeedbackTests.message("\($0)") })
        }
        func items() -> FeedbackList { list }
        func send(_ draft: FeedbackDraft) throws -> FeedbackMessage {
            drafts.append(draft)
            if !failures.isEmpty { throw failures.removeFirst() }
            return FeedbackTests.message(draft.feedbackId, draft.text)
        }
        nonisolated var backend: FeedbackBackend {
            FeedbackBackend(signedIn: { true }, list: { await self.items() }, send: { try await self.send($0) })
        }
    }
    private nonisolated static func message(_ id: String, _ text: String = "text") -> FeedbackMessage {
        .init(id: id, text: text, status: .pending, createdAt: 1, answer: nil, answeredAt: nil)
    }
    private let device = SyncReport.Client(appVersion: "1.0 (1)", os: "iOS 26", device: "iPhone", locale: "ru_RU")
    private func service(_ client: Client) -> FeedbackService {
        let api = URL(string: "https://api.example.test")!
        return FeedbackService(authentication: AccountSession(clientID: "client", apiURL: api, store: Store(), client: client), baseURL: api, client: client)
    }

    func testListReadsAnswersAndCountsWaitingMessages() async throws {
        let client = Client(200, #"{"schema_version":1,"pending_limit":1,"items":[{"id":"b","text":"two","status":"pending","created_at":7},{"id":"a","text":"one","status":"answered","created_at":5,"answer":"ok","answered_at":6}]}"#)
        let list = try await service(client).list()
        XCTAssertTrue(list.limitReached)
        XCTAssertEqual(list.items[1], .init(id: "a", text: "one", status: .answered, createdAt: 5, answer: "ok", answeredAt: 6))
        let request = await client.requests[0]
        XCTAssertEqual(request.url?.path, "/v1/feedback")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer token")
    }

    func testSendEncodesTheServerContractAndExplainsRefusals() async throws {
        let draft = FeedbackDraft(feedbackId: "id", text: "Привет", client: device)
        let client = Client(201, #"{"id":"id","text":"Привет","status":"pending","created_at":7}"#)
        let sent = try await service(client).send(draft)
        XCTAssertEqual(sent.status, .pending)
        let request = await client.requests[0]
        let body = try XCTUnwrap(request.httpBody)
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertEqual(Set(json.keys), ["schema_version", "feedback_id", "text", "client"])
        XCTAssertEqual(Set((json["client"] as? [String: Any] ?? [:]).keys), ["app_version", "os", "device", "locale"])
        for (status, code, expected) in [(409, "FEEDBACK_LIMIT", FeedbackError.limitReached), (409, "IDEMPOTENCY_CONFLICT", .notSent(409)), (500, "X", .notSent(500))] {
            do { _ = try await service(Client(status, #"{"error":{"code":"\#(code)"}}"#)).send(draft); XCTFail("expected a refusal") }
            catch { XCTAssertEqual(error as? FeedbackError, expected) }
        }
    }

    func testARetryKeepsTheIdentifierUntilTheTextChanges() async {
        let server = Server(failures: [URLError(.timedOut), URLError(.timedOut)])
        let model = FeedbackModel(backend: server.backend, client: device)
        await model.load()
        model.text = "  First \u{0} "
        await model.send()
        XCTAssertNotNil(model.message)
        XCTAssertEqual(model.text, "  First \u{0} ")
        await model.send()
        model.text = "Second"
        await model.send()
        let drafts = await server.drafts
        XCTAssertEqual(drafts.map(\.text), ["First", "First", "Second"])
        XCTAssertEqual(drafts[0].feedbackId, drafts[1].feedbackId)
        XCTAssertNotEqual(drafts[1].feedbackId, drafts[2].feedbackId)
        XCTAssertEqual(model.text, "")
        XCTAssertNil(model.message)
        XCTAssertEqual(model.list?.items.map(\.text), ["Second"])
    }

    /// A server whose lists wait until the test lets them go.
    private actor SlowServer {
        private var waiting: [CheckedContinuation<Void, Never>] = []
        private var items: [FeedbackMessage] = [FeedbackTests.message("old")]
        private(set) var lists = 0
        func list() async -> FeedbackList {
            lists += 1
            let answer = FeedbackList(pendingLimit: 3, items: items)
            await withCheckedContinuation { waiting.append($0) }
            return answer
        }
        func send(_ draft: FeedbackDraft) -> FeedbackMessage {
            let sent = FeedbackTests.message(draft.feedbackId, draft.text)
            items.insert(sent, at: 0)
            return sent
        }
        func waitForList(_ count: Int) async { while lists < count { await Task.yield() } }
        func releaseLists() { waiting.forEach { $0.resume() }; waiting = [] }
        nonisolated var backend: FeedbackBackend {
            FeedbackBackend(signedIn: { true }, list: { await self.list() }, send: { await self.send($0) })
        }
    }

    /// R3-PAR-08: a list asked for before the message was sent does not know it, and its late answer replaced the shown one.
    func testALateListKeepsTheMessageSentMeanwhile() async {
        let server = SlowServer()
        let model = FeedbackModel(backend: server.backend, client: device)
        let opening = Task { await model.load() }
        await server.waitForList(1)
        await server.releaseLists()
        await opening.value
        XCTAssertEqual(model.list?.items.map(\.text), ["text"])

        let refresh = Task { await model.load() }
        await server.waitForList(2)
        model.text = "New"
        await model.send()
        XCTAssertEqual(model.list?.items.map(\.text), ["New", "text"])
        await server.releaseLists()
        // The stale answer is not shown; the list is asked for again.
        let releasing = Task { while !Task.isCancelled { await server.releaseLists(); await Task.yield() } }
        await refresh.value
        releasing.cancel()
        XCTAssertEqual(model.list?.items.map(\.text), ["New", "text"])
        XCTAssertFalse(model.loading)
    }

    func testTheFormStopsAtTheLimitAndAtTheLongestText() async {
        let model = FeedbackModel(backend: Server(waiting: 2).backend, client: device)
        await model.load()
        XCTAssertFalse(model.canSend)
        model.text = String(repeating: "я", count: 2001)
        XCTAssertFalse(model.canSend)
        model.text = String(repeating: "я", count: 2000)
        XCTAssertTrue(model.canSend)
        await model.send()
        model.text = "One more"
        XCTAssertTrue(model.limitReached)
        XCTAssertFalse(model.canSend)
    }
}
