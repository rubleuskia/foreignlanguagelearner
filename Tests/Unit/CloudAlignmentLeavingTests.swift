import XCTest
@testable import ForeignLanguageLearner

/// What happens to the files of a synchronization when their account or their page is left halfway.
@MainActor final class CloudAlignmentLeavingTests: XCTestCase {
    private var root: URL!

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appending(path: "CloudAlignmentLeavingTests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: root) }

    // MARK: - R4-PAR-06

    func testAnUploadOfOneAccountIsFinishedInItsName() async throws {
        let server = AlignmentServer()
        let model = try await upload(to: server) {}
        XCTAssertNil(model.error)
        XCTAssertEqual(model.draft.job?.status, "queued")
        let sent = await server.sent
        XCTAssertEqual(sent, ["first POST recognize", "first POST book-alignments", "first GET job", "first POST upload", "first POST complete",
                              "first POST start"])
    }

    /// The check before the switch is not the only guard: another session may open by any other way.
    func testAnUploadSendsNothingInTheNameOfAnotherAccount() async throws {
        useInterfaceLanguage("en")
        let server = AlignmentServer()
        let session = AccountSession(clientID: "client", store: MemoryCredentials(), client: server)
        let model = try await upload(to: server, session: session) {
            try await session.adopt(accessToken: "second", refreshToken: "second", expiresAt: .now.addingTimeInterval(900),
                                    identity: .init(provider: .google, subject: "second", email: nil, name: nil))
        }
        let sent = await server.sent
        XCTAssertEqual(sent, ["first POST recognize", "first POST book-alignments", "first GET job", "first POST upload"])
        XCTAssertEqual(model.error, "The account changed. Refresh and try again.")
        XCTAssertFalse(model.working)
    }

    /// Submits a book as the account `first`; `whileSending` runs while its files are on their way.
    private func upload(to server: AlignmentServer, session: AccountSession? = nil,
                        whileSending: @escaping @Sendable () async throws -> Void) async throws -> CloudAlignmentModel {
        let session = session ?? AccountSession(clientID: "client", store: MemoryCredentials(), client: server)
        try await session.adopt(accessToken: "first", refreshToken: "first", expiresAt: .now.addingTimeInterval(900),
                                identity: .init(provider: .google, subject: "first", email: nil, name: nil))
        let service = CloudAlignmentService(authentication: session, client: server, send: { _, _ in
            try await whileSending()
            return 200
        })
        let audio = root.appending(path: "Book.mp3"), text = root.appending(path: "Book.txt")
        for url in [audio, text] { try Data("A long book".utf8).write(to: url) }
        let model = CloudAlignmentModel(service: service, directory: root.appending(path: "draft"))
        await model.selectAudio([audio])
        await model.selectText(text)
        await model.submit()
        return model
    }

    // MARK: - R4-PAR-07

    func testABookThatArrivesAfterItsPageWasLeftIsDeleted() async throws {
        let file = root.appending(path: "result.zip"), gate = AsyncStream<Void>.makeStream()
        var page = CloudResultDownload() as CloudResultDownload?
        weak var left = page
        let arrived = expectation(description: "the file arrives")
        page?.start {
            for await _ in gate.stream { break }
            try Data("PK".utf8).write(to: file)
            arrived.fulfill()
            return file
        }
        await Task.yield()
        page = nil
        XCTAssertNil(left)
        gate.continuation.finish()
        await fulfillment(of: [arrived], timeout: 5)
        for _ in 0..<100 where FileManager.default.fileExists(atPath: file.path) { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
    }

    func testTheBookStaysUntilItsImportScreenCloses() async throws {
        let file = root.appending(path: "result.zip")
        try Data("PK".utf8).write(to: file)
        let page = CloudResultDownload()
        page.start { file }
        XCTAssertTrue(page.running)
        while page.running { await Task.yield() }
        XCTAssertEqual(page.archive?.url, file)
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        page.archive = nil
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
    }

    func testAFailedDownloadIsExplainedAndCanBeRepeated() async throws {
        useInterfaceLanguage("en")
        let page = CloudResultDownload()
        page.start { throw BookDownloadError.downloadFailed }
        while page.running { await Task.yield() }
        XCTAssertEqual(page.error, "Could not download the book. Please try again.")
        XCTAssertNil(page.archive)
        page.start { throw CancellationError() }
        XCTAssertNil(page.error)
        while page.running { await Task.yield() }
        XCTAssertNil(page.error)
    }
}

private final class MemoryCredentials: AccountCredentialStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: AccountCredentials?
    func load() throws -> AccountCredentials? { lock.withLock { stored } }
    func save(_ value: AccountCredentials?) throws { lock.withLock { stored = value } }
}

/// The routes of a synchronization. `sent` names each request with the account in whose name it came.
private actor AlignmentServer: ContextAnalysisHTTPClient {
    private(set) var sent: [String] = []

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let url = request.url!, account = request.value(forHTTPHeaderField: "Authorization")!.replacingOccurrences(of: "Bearer ", with: "")
        sent.append("\(account) \(request.httpMethod!) \(url.lastPathComponent)")
        let body = switch url.lastPathComponent {
        case "upload": #"{"url":"https://books.s3.eu-north-1.amazonaws.com/input.zip","headers":{}}"#
        case "complete": Self.job("uploaded")
        case "start": Self.job("queued")
        default: Self.job("awaiting_upload")
        }
        return (Data(body.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
    }

    private static func job(_ status: String) -> String {
        #"{"job_id":"job","title":"Book","language":"pl","status":"\#(status)","progress":0}"#
    }
}
