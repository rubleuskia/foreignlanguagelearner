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
    private func allowance(premium: Bool) -> LibraryAllowance { .init(premium: premium, premiumExpiresAt: nil) }

    private static let limitsJSON = #"{"trial_requests":100,"premium_requests":5000,"questions_per_day":30,"page_sentences_per_request":3,"alignment_hours":20,"alignments_per_day":10,"storage_gigabytes":10,"download_gigabytes_per_day":5}"#
    private static let limits = PlanLimits(trialRequests: 100, premiumRequests: 5000, questionsPerDay: 30, pageSentencesPerRequest: 3,
                                           alignmentHours: 20, alignmentsPerDay: 10, storageGigabytes: 10, downloadGigabytesPerDay: 5)

    func testProfileReportsTheFreeBooksAndOperatorsHaveNoLimits() async throws {
        let user = Client(200, #"{"role":"user","library":{"premium":false,"premium_expires_at":null,"free_catalog_books":["antek","lalka"],"model_requests":{"limit":100,"used":1,"remaining":99,"resets_at":null},"limits":\#(Self.limitsJSON)}}"#)
        let value = try await service(user).libraryAllowance()
        XCTAssertEqual(value?.freeCatalogBooks, ["antek", "lalka"], "The catalog books that stay without Premium")
        XCTAssertEqual(value?.modelRequests, .init(limit: 100, used: 1, remaining: 99))
        XCTAssertEqual(value?.limits, Self.limits, "The numbers of the plans come from the backend")
        XCTAssertNil(value?.purchases, "Premium is not on sale")
        let unlimited = try await service(Client(200, #"{"role":"operator"}"#)).libraryAllowance()
        XCTAssertNil(unlimited)
    }

    /// The numbers of the plans stay with the last answer, so the texts about limits have them without a connection.
    func testTheStoredAnswerKeepsTheNumbersOfThePlans() throws {
        let answer = LibraryAllowance(premium: true, premiumExpiresAt: 2_000_000_000, freeCatalogBooks: ["antek"], limits: Self.limits)
        let snapshot = PremiumSnapshot(answer, at: 1_999_000_000)
        XCTAssertEqual(snapshot.limits, Self.limits)
        let store = PremiumSnapshotStore.memory()
        store.save(snapshot, "profile")
        XCTAssertEqual(store.load("profile")?.limits, Self.limits)
        let read = try JSONDecoder().decode(PremiumSnapshot.self, from: JSONEncoder().encode(snapshot))
        XCTAssertEqual(read, snapshot)
        XCTAssertNil(PremiumSnapshot(LibraryAllowance(premium: false, premiumExpiresAt: nil), at: 0).limits)
    }

    func testWhatIsUsedOfTheHoursAndTheStorageIsRead() async throws {
        useInterfaceLanguage("en")
        let client = Client(200, #"{"audio_seconds":{"limit":72000,"used":12600},"jobs_today":{"limit":10,"used":2},"storage_bytes":{"limit":10000000000,"used":1750000000},"hours_reset_at":2000000000}"#)
        let usage = try await service(client).usage()
        XCTAssertEqual(usage, AlignmentUsage(audioSeconds: .init(limit: 72_000, used: 12_600), jobsToday: .init(limit: 10, used: 2),
                                             storageBytes: .init(limit: 10_000_000_000, used: 1_750_000_000), hoursResetAt: 2_000_000_000))
        let request = await client.requests[0]
        XCTAssertEqual(request.httpMethod, "GET")
        XCTAssertEqual(request.url?.path, "/v1/book-alignments/usage")
        XCTAssertEqual(usage.hoursUsedText, "3.5")
        XCTAssertEqual(usage.hoursLimit, 20)
        XCTAssertEqual(AlignmentUsage.size(usage.storageBytes.used), "1.75 GB", "Gigabytes of 1000, as the backend counts them")
        XCTAssertEqual(AlignmentUsage.size(usage.storageBytes.limit), "10 GB")
    }

    func testABookIsDeletedFromTheCloudAndOneBeingSynchronizedIsNot() async throws {
        useInterfaceLanguage("en")
        let client = Client(200, #"{"deleted":true}"#)
        try await service(client).delete("job-1")
        let request = await client.requests[0]
        XCTAssertEqual(request.httpMethod, "DELETE")
        XCTAssertEqual(request.url?.path, "/v1/book-alignments/job-1")
        do {
            try await service(Client(409, #"{"error":{"code":"ALIGNMENT_IN_PROGRESS"}}"#)).delete("job-1")
            XCTFail("expected a refusal")
        } catch {
            XCTAssertEqual(error as? CloudStorageProblem, .inProgress)
            XCTAssertEqual(error.interfaceText, "A book that is being synchronized cannot be deleted yet.")
        }
        // The same code at the start of a book keeps its own meaning.
        do { _ = try await service(Client(409, #"{"error":{"code":"ALIGNMENT_IN_PROGRESS"}}"#)).start("job-2"); XCTFail("expected a refusal") }
        catch { XCTAssertEqual(error.interfaceText, "Another book is being synchronized. Start this one when it is finished.") }
    }

    func testTheListOfOwnBooksCarriesWhatEachHoldsInTheCloud() async throws {
        let client = Client(200, #"{"jobs":[{"job_id":"a","title":"A","language":"pl","status":"succeeded","progress":100,"error_code":null,"stored_bytes":1500000000},{"job_id":"b","title":"B","language":"pl","status":"failed","progress":0,"error_code":"X"}]}"#)
        let jobs = try await service(client).jobs()
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: jobs.map { ($0.id, $0.stored_bytes) }), ["a": 1_500_000_000, "b": nil])
    }

    /// A full storage is not an error of the form: the screen offers the list of the books in the cloud, and the same files are
    /// sent once a book has been deleted there.
    @MainActor func testAFullStorageOffersTheBooksInTheCloudAndTheUploadCanBeRepeated() async throws {
        useInterfaceLanguage("en")
        let root = FileManager.default.temporaryDirectory.appending(path: "LibraryAllowanceTests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let audio = root.appending(path: "1.mp3"), text = root.appending(path: "Book.txt")
        try Data("audio".utf8).write(to: audio); try Data("A long book".utf8).write(to: text)
        let client = Client(403, #"{"error":{"code":"STORAGE_LIMIT_REACHED"}}"#)
        let model = CloudAlignmentModel(service: service(client), directory: root.appending(path: "draft"))
        await model.selectAudio([audio]); await model.selectText(text)
        await model.submit()
        XCTAssertTrue(model.storageFull)
        XCTAssertNil(model.error); XCTAssertNil(model.limit); XCTAssertNil(model.draft.job)
        XCTAssertEqual(CloudStorageProblem.full.interfaceText, "Your cloud storage is full. Delete a book from the cloud to upload a new one.")
        let key = model.draft.key

        model.leftCloud("another-book")
        XCTAssertFalse(model.storageFull, "There is room again")
        XCTAssertTrue(model.canSubmit, "The chosen files are still there")
        XCTAssertEqual(model.draft.key, key, "The same request is sent again")
        let sent = await client.requests.filter { $0.url?.path == "/v1/book-alignments" }.count
        await model.submit()
        let again = await client.requests.filter { $0.url?.path == "/v1/book-alignments" }.count
        XCTAssertEqual(again, sent + 1)
    }

    func testServerRefusalsBecomeLimitsAndOtherDenialsStayDenied() async throws {
        for (code, expected) in [("PREMIUM_REQUIRED", LibraryLimit.premiumRequired), ("ALIGNMENT_HOURS_LIMIT", .alignmentHours)] {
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

    func testPurchaseIsSentForActivationAndRefusalsAreExplained() async throws {
        let token = UUID()
        let client = Client(200, #"{"schema_version":1,"library":{"premium":true,"premium_expires_at":2000000000,"free_catalog_books":[],"purchases":{"app_account_token":"\#(token.uuidString.lowercased())","products":["p"]}}}"#)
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

    /// Own files are synchronized only with Premium: the service refuses the request before anything is uploaded, and again
    /// when the book is started.
    func testSynchronizingOwnFilesWithoutPremiumIsRefusedAsALimit() async throws {
        useInterfaceLanguage("en")
        XCTAssertEqual(LibraryLimit(code: "PREMIUM_REQUIRED"), .premiumRequired)
        XCTAssertEqual(LibraryLimit.premiumRequired.localizedDescription, "Synchronizing your own audio and text is part of Premium.")
        let refused = service(Client(403, #"{"error":{"code":"PREMIUM_REQUIRED"}}"#))
        do {
            _ = try await refused.create(title: "Book", language: "pl", package: .init(bytes: 1, sha256: "00"), key: UUID().uuidString)
            XCTFail("expected a limit")
        } catch { XCTAssertEqual(error as? LibraryLimit, .premiumRequired) }
        do { _ = try await refused.start("job"); XCTFail("expected a limit") }
        catch { XCTAssertEqual(error as? LibraryLimit, .premiumRequired) }
        // The month's hours are used up: refused before the upload too.
        do {
            _ = try await service(Client(403, #"{"error":{"code":"ALIGNMENT_HOURS_LIMIT"}}"#))
                .create(title: "Book", language: "pl", package: .init(bytes: 1, sha256: "00"), key: UUID().uuidString)
            XCTFail("expected a limit")
        } catch { XCTAssertEqual(error as? LibraryLimit, .alignmentHours) }
    }

    /// A refusal that arrives after the files were chosen opens the Premium page instead of an error.
    @MainActor func testARefusedSynchronizationOpensThePremiumPage() async throws {
        let root = FileManager.default.temporaryDirectory.appending(path: "LibraryAllowanceTests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let audio = root.appending(path: "1.mp3"), text = root.appending(path: "Book.txt")
        try Data("audio".utf8).write(to: audio); try Data("A long book".utf8).write(to: text)
        let model = CloudAlignmentModel(service: service(Client(403, #"{"error":{"code":"PREMIUM_REQUIRED"}}"#)),
                                        directory: root.appending(path: "draft"))
        await model.selectAudio([audio]); await model.selectText(text)
        XCTAssertTrue(model.canSubmit)
        await model.submit()
        XCTAssertEqual(model.limit, .premiumRequired)
        XCTAssertNil(model.error)
        XCTAssertNil(model.draft.job)
    }

    /// Every book archive counts against the day's downloads, a catalog book and an own result alike.
    func testTheDailyDownloadLimitIsExplained() async throws {
        useInterfaceLanguage("en")
        do {
            _ = try await service(Client(429, #"{"error":{"code":"DOWNLOAD_LIMIT_REACHED"}}"#)).download("job")
            XCTFail("expected a refusal")
        } catch {
            XCTAssertNil(error as? LibraryLimit)
            XCTAssertEqual(error.interfaceText, "You have reached today's download limit. Try again tomorrow.")
        }
        for catalog in [false, true] {
            XCTAssertEqual(CloudAlignmentService.message(for: "DOWNLOAD_LIMIT_REACHED", catalog: catalog),
                           "You have reached today's download limit. Try again tomorrow.")
        }
    }

    private func gate(signedIn: Bool = true, known: Bool? = nil, _ value: @escaping @Sendable () async throws -> LibraryAllowance?) -> PersonalBookGate {
        .init(signedIn: { signedIn }, allowance: value, known: { known })
    }

    /// Own files need Premium for a new book and for a synchronization alike; each says its own reason.
    @MainActor func testTheGateStopsGuestsAndAccountsWithoutPremium() async throws {
        let free = allowance(premium: false), premium = allowance(premium: true)
        for (purpose, limit) in [(PersonalBookGate.Purpose.book, LibraryLimit.personalBooks), (.synchronization, .premiumRequired)] {
            let results = [await gate(signedIn: false) { premium }.obstacle(purpose), await gate { free }.obstacle(purpose),
                           await gate { premium }.obstacle(purpose),
                           // An operator has no limits; without an answer the claim or the service decides.
                           await gate { nil }.obstacle(purpose), await gate { throw URLError(.notConnectedToInternet) }.obstacle(purpose)]
            XCTAssertEqual(results, [limit, limit, nil, nil, nil])
        }
    }

    /// The Premium page opens in place of the import only when the device knows that there is no Premium, and nothing is asked.
    @MainActor func testTheEntryIsDecidedWithoutARequest() async {
        func entry(signedIn: Bool = true, known: Bool?) async -> LibraryLimit? {
            await gate(signedIn: signedIn, known: known) { XCTFail("a request"); return nil }.knownObstacle()
        }
        let results = [await entry(signedIn: false, known: nil), await entry(known: false), await entry(known: true), await entry(known: nil)]
        XCTAssertEqual(results, [.personalBooks, .personalBooks, nil, nil])
    }

    @MainActor func testOwnFilesEnterTheLibraryOnlyWithPremium() async throws {
        let free = allowance(premium: false), premium = allowance(premium: true)
        try await gate { premium }.claim()
        try await gate { nil }.claim()
        // Without a connection the last known Premium is enough.
        try await gate(known: true) { throw URLError(.notConnectedToInternet) }.claim()
        for stopped in [gate(signedIn: false) { premium }, gate(known: true) { free }] {
            do { try await stopped.claim(); XCTFail("own files without Premium") }
            catch { XCTAssertEqual(error as? LibraryLimit, .personalBooks) }
        }
        for known in [nil, false] as [Bool?] {
            do { try await gate(known: known) { throw URLError(.notConnectedToInternet) }.claim(); XCTFail("nobody has said that there is Premium") }
            catch { XCTAssertEqual((error as? URLError)?.code, .notConnectedToInternet) }
        }
    }
}
