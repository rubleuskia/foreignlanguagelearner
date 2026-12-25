import CryptoKit
import Foundation
import XCTest
@testable import ForeignLanguageLearner

/// Audio chosen for a synchronization that is a prepared catalog book: it is recognized by the SHA-256 of its files and
/// read from the catalog, and nothing is uploaded.
@MainActor final class CatalogRecognitionTests: XCTestCase {
    private var root: URL!

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appending(path: "CatalogRecognitionTests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: root) }

    // MARK: - The hash of a chosen file

    func testAChosenFileIsHashedWhileItIsCopied() throws {
        let short = try file("abc.mp3", Data("abc".utf8))
        XCTAssertEqual(try CloudAlignmentFiles.stage(short, audio: true, directory: root).sha256,
                       "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        // Longer than the block of 1 MiB the copy reads at a time, and not a whole number of blocks.
        let bytes = Data((0..<2_600_001).map { UInt8(truncatingIfNeeded: $0 &* 31 &+ $0 / 251) })
        let staged = try CloudAlignmentFiles.stage(try file("long.mp3", bytes), audio: true, directory: root)
        XCTAssertEqual(staged.sha256, Self.sha256(bytes))
        XCTAssertEqual(try Data(contentsOf: root.appending(path: staged.name)), bytes)
    }

    // MARK: - The question to the catalog

    func testTheCatalogIsAskedWithTheHashesAndAnswersWithItsBook() async throws {
        let server = Server((200, #"{"book":\#(Self.book)}"#), (200, #"{"book":null}"#), (500, #"{"error":{"code":"INTERNAL"}}"#))
        let service = service(server), hashes = [Self.sha256(Data("1".utf8)), Self.sha256(Data("2".utf8))]
        let book = try await service.recognizeCatalogBook(audio: hashes)
        XCTAssertEqual(book?.id, "lalka-tom-pierwszy")
        XCTAssertEqual(book?.title, "Lalka")
        XCTAssertEqual(book?.author, "Bolesław Prus")
        XCTAssertEqual(book?.sourceVersion, "v7")
        XCTAssertEqual(book?.chapterCount, 2)
        XCTAssertEqual(book?.coverURL, URL(string: "https://wolnelektury.pl/media/book/cover/lalka.jpg"))
        XCTAssertNil(book?.prepared)
        let last = await server.last
        let request = try XCTUnwrap(last)
        XCTAssertEqual(request.httpMethod, "POST")
        XCTAssertEqual(request.url?.absoluteString, "https://api.example.test/v1/catalog/recognize")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer token")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: try XCTUnwrap(request.httpBody)) as? [String: [String]])
        XCTAssertEqual(body, ["audio_sha256": hashes])
        let none = try await service.recognizeCatalogBook(audio: hashes)
        XCTAssertNil(none)
        do {
            _ = try await service.recognizeCatalogBook(audio: hashes)
            XCTFail("A failure was taken for an answer")
        } catch { }
    }

    // MARK: - The files of a catalog book

    func testRecognizedAudioIsNotUploadedAndItsBookOpensInTheCatalog() async throws {
        let server = Server((200, #"{"book":\#(Self.book)}"#))
        let model = CloudAlignmentModel(service: service(server), directory: root.appending(path: "draft"))
        let second = try file("2.mp3", Data("second".utf8)), first = try file("1.mp3", Data("first".utf8))
        await model.selectAudio([second, first])
        await model.selectText(try file("Lalka.txt", Data("A long book".utf8)))
        XCTAssertNil(model.error)
        XCTAssertEqual(model.catalogBook?.id, "lalka-tom-pierwszy")
        XCTAssertFalse(model.canSubmit, "The files of a catalog book are not synchronized")
        await model.submit()
        XCTAssertNil(model.draft.job)
        XCTAssertFalse(FileManager.default.fileExists(atPath: root.appending(path: "draft/input.zip").path), "Nothing is packed")
        let sent = await server.sent, asked = await server.asked
        XCTAssertEqual(sent, ["POST /v1/catalog/recognize"])
        XCTAssertEqual(asked, [[Self.sha256(Data("first".utf8)), Self.sha256(Data("second".utf8))]], "In the order of the names")
        // The answer stays with the draft when the app is opened again.
        let reopened = CloudAlignmentModel(service: service(server), directory: root.appending(path: "draft"))
        XCTAssertEqual(reopened.catalogBook?.id, "lalka-tom-pierwszy")
        XCTAssertFalse(reopened.canSubmit)

        // "Open it in the catalog" sends the catalog to the page of that book.
        let book = try XCTUnwrap(model.catalogBook)
        let catalog = CatalogModel(browser: NoCatalog(), cache: CatalogCache(directory: root.appending(path: "cache")), directory: root)
        try await catalog.open(book.id, known: book)
        XCTAssertEqual(catalog.bookToOpen, book)
        // A job that failed on the server names only the id; a book the catalog has on hand needs no request.
        catalog.bookToOpen = nil; catalog.books = [book]
        try await catalog.open(book.id)
        XCTAssertEqual(catalog.bookToOpen, book)
    }

    func testAnUnansweredQuestionDoesNotStopTheSynchronization() async throws {
        useInterfaceLanguage("en")
        let audio = try file("Book.mp3", Data("own recording".utf8)), text = try file("Book.txt", Data("A long book".utf8))
        // The server fails, refuses, and cannot be reached.
        let failures: [[(Int, String)]] = [[(500, "{}")], [(403, #"{"error":{"code":"PREMIUM_REQUIRED"}}"#)], []]
        for (index, answers) in failures.enumerated() {
            let server = Server(answers)
            let model = CloudAlignmentModel(service: service(server), directory: root.appending(path: "draft-\(index)"))
            await model.selectAudio([audio])
            await model.selectText(text)
            XCTAssertNil(model.error); XCTAssertNil(model.limit)
            XCTAssertNil(model.catalogBook)
            XCTAssertTrue(model.canSubmit)
            await model.submit()
            XCTAssertNil(model.error)
            XCTAssertEqual(model.draft.job?.status, "queued")
            let sent = await server.sent
            XCTAssertEqual(sent, ["POST /v1/catalog/recognize", "POST /v1/book-alignments", "GET /v1/book-alignments/job",
                                  "POST /v1/book-alignments/job/upload", "POST /v1/book-alignments/job/complete", "POST /v1/book-alignments/job/start"])
        }
    }

    func testTheCatalogIsAskedAgainOnlyWhenTheAudioChanges() async throws {
        let server = Server((200, #"{"book":null}"#), (200, #"{"book":\#(Self.book)}"#), (200, #"{"book":null}"#))
        let model = CloudAlignmentModel(service: service(server), directory: root.appending(path: "draft"))
        let own = try file("own.mp3", Data("own recording".utf8)), provider = try file("provider.mp3", Data("the provider's file".utf8))
        await model.selectText(try file("Book.txt", Data("A long book".utf8)))
        await model.selectAudio([own])
        XCTAssertNil(model.catalogBook); XCTAssertTrue(model.canSubmit)
        // The same file chosen once more, under another name.
        await model.selectAudio([try file("copy.mp3", Data("own recording".utf8))])
        var asked = await server.asked
        XCTAssertEqual(asked.count, 1, "The same files are not asked about twice")
        XCTAssertTrue(model.canSubmit)
        await model.selectAudio([own, provider])
        XCTAssertEqual(model.catalogBook?.id, "lalka-tom-pierwszy"); XCTAssertFalse(model.canSubmit)
        // Other files are another question: the book found for the previous ones does not stay with them.
        await model.selectAudio([own])
        XCTAssertNil(model.catalogBook); XCTAssertTrue(model.canSubmit)
        asked = await server.asked
        XCTAssertEqual(asked.map(\.count), [1, 2, 1])
    }

    // MARK: - A job the server ended

    func testAJobEndedByTheServerNamesTheCatalogBookAndIsNotSentAgain() async throws {
        useInterfaceLanguage("en")
        let recognized = try JSONDecoder().decode(CloudAlignmentJob.self, from: Data("""
            {"job_id":"job","title":"Lalka","language":"pl","status":"failed","progress":20,"error_code":"CATALOG_BOOK",
             "catalog_book_id":"lalka-tom-pierwszy"}
            """.utf8))
        XCTAssertTrue(recognized.isCatalogBook)
        XCTAssertEqual(recognized.catalog_book_id, "lalka-tom-pierwszy")
        XCTAssertEqual(recognized.statusText, "This book is already in the catalog, with its audio and text synchronized.")
        XCTAssertEqual(recognized.statusLine, recognized.statusText)
        let failed = try JSONDecoder().decode(CloudAlignmentJob.self, from: Data("""
            {"job_id":"job","title":"Book","language":"pl","status":"failed","progress":20,"error_code":"ALIGNMENT_FAILED"}
            """.utf8))
        XCTAssertFalse(failed.isCatalogBook)
        XCTAssertNil(failed.catalog_book_id)
        XCTAssertEqual(failed.statusText, "Alignment failed")
        XCTAssertEqual(AppLanguage.text("Open it in the catalog", language: "ru"), "Открыть в каталоге")
        XCTAssertEqual(AppLanguage.text("Open it in the catalog", language: "pl"), "Otwórz w katalogu")
        useInterfaceLanguage("ru")
        XCTAssertEqual(recognized.statusText, "Эта книга уже есть в каталоге, аудио и текст синхронизированы.")

        // "Try again" would upload the same files to the same end.
        let server = Server()
        let model = CloudAlignmentModel(service: service(server), directory: root.appending(path: "draft"))
        model.draft.title = "Lalka"; model.draft.audio = [.init(file: "saved.mp3", name: "Lalka.mp3", sha256: "00")]; model.draft.text = "saved.txt"
        model.draft.job = recognized
        let key = model.draft.key
        await model.retry()
        XCTAssertEqual(model.draft.job?.id, "job")
        XCTAssertEqual(model.draft.key, key)
        let sent = await server.sent
        XCTAssertEqual(sent, [])
    }

    // MARK: - Support

    private func file(_ name: String, _ content: Data) throws -> URL {
        let directory = root.appending(path: "picked")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appending(path: name)
        try content.write(to: url)
        return url
    }

    private func service(_ server: Server) -> CloudAlignmentService {
        let api = URL(string: "https://api.example.test")!
        return CloudAlignmentService(authentication: AccountSession(clientID: "client", apiURL: api, store: Store(), client: server),
                                     baseURL: api, client: server, send: { _, _ in 200 })
    }

    private static func sha256(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }

    /// A book as `POST /v1/catalog/recognize` and `GET /v1/catalog/books` send it.
    private static let book = """
        {"id":"lalka-tom-pierwszy","title":"Lalka","language":"pl","author":"Bolesław Prus","genres":["Powieść"],"shelves":["novels"],
         "coverURL":"https://wolnelektury.pl/media/book/cover/lalka.jpg","duration":"12:34:56","excerpt":"W początkach roku 1878",
         "chapterCount":2,"parentID":null,"parentTitle":null,"sourceURL":"https://wolnelektury.pl/katalog/lektura/lalka-tom-pierwszy/",
         "sourceVersion":"v7"}
        """
}

private struct Store: AccountCredentialStoring {
    func load() throws -> AccountCredentials? {
        AccountCredentials(clientID: "client", apiURL: URL(string: "https://api.example.test")!, subject: "s", email: nil, name: nil,
            isOperator: false, accessToken: "token", refreshToken: "refresh", expiresAt: .distantFuture)
    }
    func save(_ value: AccountCredentials?) throws { }
}

private struct NoCatalog: CatalogBrowsing {
    func page(cursor: String?, signedIn: Bool) async throws -> CatalogPage { CatalogPage(books: [], cursor: nil) }
    func readyBooks() async throws -> [LibraryBook] { [] }
}

/// The backend of a synchronization. `recognize` gives the next of `answers`, and cannot be reached when none is left.
private actor Server: ContextAnalysisHTTPClient {
    private var answers: [(Int, String)]
    private(set) var sent: [String] = []
    /// The hashes of each question to the catalog.
    private(set) var asked: [[String]] = []
    private(set) var last: URLRequest?

    init(_ answers: (Int, String)...) { self.answers = answers }
    init(_ answers: [(Int, String)]) { self.answers = answers }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let url = request.url!
        sent.append("\(request.httpMethod!) \(url.path)")
        var status = 200
        let body: String
        switch url.lastPathComponent {
        case "recognize":
            last = request
            asked.append((try JSONDecoder().decode([String: [String]].self, from: request.httpBody ?? Data()))["audio_sha256"] ?? [])
            guard !answers.isEmpty else { throw URLError(.notConnectedToInternet) }
            (status, body) = answers.removeFirst()
        case "upload": body = #"{"url":"https://books.s3.eu-north-1.amazonaws.com/input.zip","headers":{}}"#
        case "complete": body = Self.job("uploaded")
        case "start": body = Self.job("queued")
        default: body = Self.job("awaiting_upload")
        }
        return (Data(body.utf8), HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil)!)
    }

    private static func job(_ status: String) -> String {
        #"{"job_id":"job","title":"Book","language":"pl","status":"\#(status)","progress":0}"#
    }
}
