import Foundation
import XCTest
@testable import ForeignLanguageLearner

final class LibraryAllowanceTests: XCTestCase {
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
    private func service(_ client: Client) -> CloudAlignmentService {
        let api = URL(string: "https://api.example.test")!
        return CloudAlignmentService(authentication: AccountSession(clientID: "client", apiURL: api, store: Store(), client: client),
                                     baseURL: api, client: client)
    }
    private func allowance(premium: Bool = false, personalLeft: Int) -> LibraryAllowance {
        .init(premium: premium, premiumExpiresAt: nil, catalogBooks: .init(limit: 3, used: 0, remaining: 3),
              personalBooks: .init(limit: 3, used: 3 - personalLeft, remaining: personalLeft))
    }

    func testProfileReportsBothShelvesAndOperatorsHaveNoLimits() async throws {
        let user = Client(200, #"{"role":"user","library":{"premium":false,"catalog_books":{"limit":3,"used":1,"remaining":2},"personal_books":{"limit":3,"used":3,"remaining":0},"model_requests":{"limit":1000,"used":1,"remaining":999,"resets_at":2000000000}}}"#)
        let value = try await service(user).libraryAllowance()
        XCTAssertEqual(value?.catalogBooks, .init(limit: 3, used: 1, remaining: 2))
        XCTAssertEqual(value?.personalBooks.remaining, 0)
        XCTAssertEqual(value?.modelRequests, .init(limit: 1000, used: 1, remaining: 999))
        let unlimited = try await service(Client(200, #"{"role":"operator"}"#)).libraryAllowance()
        XCTAssertNil(unlimited)
    }

    func testServerRefusalsBecomeLimitsAndOtherDenialsStayDenied() async throws {
        for (code, expected) in [("CATALOG_BOOK_LIMIT", LibraryLimit.catalogBooks), ("PERSONAL_BOOK_LIMIT", .personalBooks),
                                 ("ALIGNMENT_HOURS_LIMIT", .alignmentHours)] {
            do {
                _ = try await service(Client(403, #"{"error":{"code":"\#(code)"}}"#)).importCatalogBook("book")
                XCTFail("expected a limit")
            } catch { XCTAssertEqual(error as? LibraryLimit, expected) }
        }
        do {
            _ = try await service(Client(403, #"{"error":{"code":"OPERATOR_REQUIRED"}}"#)).importCatalogBook("book")
            XCTFail("expected a denial")
        } catch { guard case AccountSessionError.denied = error else { return XCTFail("\(error)") } }
    }

    func testClaimSendsTheSameIdentifierOnRetry() async throws {
        let id = UUID()
        let client = Client(200, #"{"schema_version":1,"id":"\#(id.uuidString.lowercased())"}"#)
        let service = service(client)
        try await service.claimPersonalBook(id)
        try await service.claimPersonalBook(id)
        let requests = await client.requests
        XCTAssertEqual(requests.map(\.url?.path), ["/v1/library/personal-books", "/v1/library/personal-books"])
        XCTAssertEqual(requests.map(\.httpBody), Array(repeating: Data(#"{"id":"\#(id.uuidString.lowercased())"}"#.utf8), count: 2))
    }

    func testPurchaseIsSentForActivationAndRefusalsAreExplained() async throws {
        let token = UUID()
        let client = Client(200, #"{"schema_version":1,"library":{"premium":true,"premium_expires_at":2000000000,"catalog_books":{"limit":3,"used":3,"remaining":0},"personal_books":{"limit":3,"used":3,"remaining":0},"purchases":{"app_account_token":"\#(token.uuidString.lowercased())","products":["p"]}}}"#)
        let value = try await service(client).activatePurchase("a.b.c")
        XCTAssertEqual(value.premiumExpiresAt, 2_000_000_000)
        XCTAssertEqual(value.purchases, .init(appAccountToken: token, products: ["p"]))
        let request = await client.requests[0]
        XCTAssertEqual(request.url?.path, "/v1/purchases/apple")
        XCTAssertEqual(request.httpBody, Data(#"{"signed_transaction":"a.b.c"}"#.utf8))
        for (status, code, expected) in [(409, "PURCHASE_ACCOUNT_CONFLICT", PurchaseProblem.otherAccount), (400, "INVALID_APPLE_SIGNATURE", .rejected)] {
            do {
                _ = try await service(Client(status, #"{"error":{"code":"\#(code)"}}"#)).activatePurchase("a.b.c")
                XCTFail("expected a refusal")
            } catch { XCTAssertEqual(error as? PurchaseProblem, expected) }
        }
        do {
            _ = try await service(Client(503, #"{"error":{"code":"APPLE_STATUS_UNAVAILABLE"}}"#)).activatePurchase("a.b.c")
            XCTFail("expected an outage")
        } catch { XCTAssertNil(error as? PurchaseProblem) }
    }

    @MainActor func testGateStopsGuestsAndFullShelvesButLeavesOutagesToTheClaim() async throws {
        func gate(signedIn: Bool = true, _ value: @escaping @Sendable () async throws -> LibraryAllowance?) -> PersonalBookGate {
            .init(signedIn: { signedIn }, allowance: value, take: { _ in })
        }
        let full = allowance(personalLeft: 0), free = allowance(personalLeft: 1), premium = allowance(premium: true, personalLeft: 0)
        let guest = gate(signedIn: false) { free }
        let results = [await guest.obstacle(), await gate { full }.obstacle(), await gate { free }.obstacle(),
                       await gate { premium }.obstacle(), await gate { nil }.obstacle(),
                       await gate { throw URLError(.notConnectedToInternet) }.obstacle()]
        XCTAssertEqual(results, [.signInRequired, .personalBooks, nil, nil, nil, nil])
        do { try await guest.claim(UUID()); XCTFail("a guest cannot add books") }
        catch { XCTAssertEqual(error as? LibraryLimit, .signInRequired) }
    }
}
