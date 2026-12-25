import Foundation
import SwiftData
import XCTest
@testable import ForeignLanguageLearner

final class CatalogLoadingTests: XCTestCase {
    private let date = Date(timeIntervalSince1970: 1_800_000_000)
    private func book(_ id: String, parent: String? = nil) -> CatalogBook {
        CatalogBook(id: id, title: id, language: "pl", author: "Author", genres: [], shelves: ["novels"],
            coverURL: nil, duration: "1:00", chapterCount: 1, parentID: parent, parentTitle: parent,
            sourceURL: URL(string: "https://wolnelektury.pl/katalog/lektura/\(id)/")!, sourceVersion: "v1")
    }
    private func directory() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }
    @MainActor func testWorksOfAnUnpreparedCollectionStayOnTheShelves() throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let model = CatalogModel(browser: Browser(pages: []), cache: CatalogCache(directory: root), directory: root)
        model.books = [book("collection"), book("inside", parent: "collection"), book("alone", parent: "not-offered")]
        XCTAssertEqual(model.shelfBooks.map(\.id), ["collection", "alone"])
    }
    func testCacheRoundTripAndIsolationFromDifferentAPI() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let cache = CatalogCache(directory: root)
        await cache.save(CatalogSnapshot(catalog: [book("saved")], catalogDate: date))
        let restored = await CatalogCache(directory: root).load()
        XCTAssertEqual(restored?.catalog.map(\.id), ["saved"])
        XCTAssertEqual(restored?.catalogDate, date)
        let different = await CatalogCache(directory: root, api: URL(string: "https://other.test")!).load()
        XCTAssertNil(different)
        try Data("broken".utf8).write(to: root.appending(path: "metadata.json"))
        let corrupt = await cache.load()
        XCTAssertNil(corrupt)
    }
    func testFreshnessRejectsExpiredAndFutureDates() {
        XCTAssertFalse(CatalogSnapshot.isFresh(nil, at: date))
        XCTAssertTrue(CatalogSnapshot.isFresh(date.addingTimeInterval(-3599), at: date))
        XCTAssertFalse(CatalogSnapshot.isFresh(date.addingTimeInterval(-3600), at: date))
        XCTAssertFalse(CatalogSnapshot.isFresh(date.addingTimeInterval(1), at: date))
    }
    @MainActor func testRelaunchShowsFreshCacheWithoutNetwork() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let cache = CatalogCache(directory: root)
        await cache.save(CatalogSnapshot(catalog: [book("saved")], catalogDate: date, readyDate: date))
        let browser = Browser(pages: [])
        let date = date
        let model = CatalogModel(browser: browser, cache: CatalogCache(directory: root), directory: root, now: { date }, catalogAccess: { true })
        await model.reload(force: false)
        XCTAssertEqual(model.books.map(\.id), ["saved"])
        let counts = await browser.counts()
        XCTAssertEqual(counts.0, 0); XCTAssertEqual(counts.1, 0)
        XCTAssertNil(model.error)
    }
    /// Guests get the open catalog; one saved for an account may hold books that only an operator can start and is not shown.
    @MainActor func testAGuestSeesTheOpenCatalogAndNotTheSavedOneOfAnAccount() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let cache = CatalogCache(directory: root)
        await cache.save(CatalogSnapshot(catalog: [book("saved")], catalogDate: date, readyDate: nil))
        let free = LibraryBook(id: "free", title: "Free", language: "pl", bytes: 1, sha256: "a")
        let browser = Browser(pages: [.success(CatalogPage(books: [book("remote")], cursor: nil))], ready: [free])
        let date = date
        var signedIn = false
        let model = CatalogModel(browser: browser, cache: cache, directory: root, now: { date }, catalogAccess: { signedIn })
        await model.reload(force: false)
        XCTAssertFalse(model.hasCatalogAccess)
        XCTAssertEqual(model.books.map(\.id), ["free", "remote"])
        XCTAssertNil(model.error)
        var requests = await browser.signedIn
        XCTAssertEqual(requests, [false], "a guest asks for the open catalog")

        // After the sign-in the open catalog stays on the screen until the account's arrives, however fresh it is.
        signedIn = true
        await browser.add(.failure(URLError(.notConnectedToInternet)))
        await model.reload(force: false)
        XCTAssertEqual(model.books.map(\.id), ["free", "remote"])
        await browser.add(.success(CatalogPage(books: [book("account")], cursor: nil)))
        await model.reload(force: false)
        XCTAssertEqual(model.books.map(\.id), ["free", "account"])
        requests = await browser.signedIn
        XCTAssertEqual(requests, [false, true, true])
    }
    @MainActor func testCancelledRequestIsNotShownAsAnError() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let model = CatalogModel(browser: Browser(pages: [.failure(URLError(.cancelled))], failReady: true),
            cache: CatalogCache(directory: root), directory: root, catalogAccess: { true })
        await model.reload()
        XCTAssertNil(model.error)
        XCTAssertTrue(URLError(.cancelled).isCancellation)
        XCTAssertTrue(CancellationError().isCancellation)
        XCTAssertFalse(URLError(.notConnectedToInternet).isCancellation)
    }

    /// R4-IOS1-04: the system wrote "The Internet connection appears to be offline." on a Russian screen.
    @MainActor func testANetworkErrorIsShownInTheInterfaceLanguage() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let expected: [(URLError.Code, String, String)] = [
            (.notConnectedToInternet, "ru", "Нет подключения к сети. Проверьте соединение и попробуйте снова."),
            (.timedOut, "ru", "Время ожидания ответа истекло. Попробуйте снова."),
            (.notConnectedToInternet, "pl", AppLanguage.text("No network connection. Check the connection and try again.", language: "pl")),
        ]
        for (code, language, message) in expected {
            useInterfaceLanguage(language)
            let model = CatalogModel(browser: Browser(pages: [.failure(URLError(code))]), cache: CatalogCache(directory: root),
                                     directory: root, catalogAccess: { true })
            await model.reload()
            XCTAssertEqual(model.error, message)
        }
    }

    /// The service is shared with cloud alignment, whose text a guest saw above the catalog.
    @MainActor func testAnUnknownAnswerIsAboutTheCatalogAndNotAlignment() async throws {
        struct Missing: ContextAnalysisHTTPClient {
            func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
                (Data(#"{"message":"Not Found"}"#.utf8), HTTPURLResponse(url: request.url!, statusCode: 404, httpVersion: nil, headerFields: nil)!)
            }
        }
        useInterfaceLanguage("ru")
        do {
            _ = try await CloudAlignmentService(client: Missing()).openCatalogPage(cursor: nil)
            XCTFail("The answer was accepted")
        } catch { XCTAssertEqual(error.interfaceText, "Каталог временно недоступен. Попробуйте позже.") }
        XCTAssertEqual(CloudAlignmentService.message(for: "HTTP_500"), "Облачная синхронизация временно недоступна. Повторите попытку.")
    }

    /// R4-IOS1-02: a download belongs to the model, so a screen can leave it, stop it and try again.
    @MainActor func testADownloadIsSharedStoppedAndRepeated() async throws {
        useInterfaceLanguage("en")
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let container = try ModelContainer(for: Schema(ProfileSession.schema), configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let free = CatalogBook.ready(LibraryBook(id: "free", title: "Free", language: "pl", bytes: 1, sha256: "a"))
        let calls = Calls()
        let model = CatalogModel(browser: Browser(pages: []), cache: CatalogCache(directory: root), directory: root, fetchPrepared: { _ in
            if await calls.next() == 1 { try await Task.sleep(for: .seconds(60)) }
            throw URLError(.notConnectedToInternet)
        }, catalogAccess: { false })
        let first = Task { await model.download(free, context: container.mainContext) != nil }
        while model.downloads["free"] == nil { await Task.yield() }
        XCTAssertEqual(model.downloads["free"], .downloading)
        // The same book from another screen is the same download.
        let second = await model.download(free, context: container.mainContext)
        XCTAssertNil(second)
        model.cancelDownload("free")
        let added = await first.value
        XCTAssertFalse(added)
        XCTAssertEqual(model.downloads.count, 0)
        XCTAssertNil(model.downloadErrors["free"], "A stopped download is not a failure")

        await model.download(free, context: container.mainContext)
        XCTAssertEqual(model.downloadErrors["free"], "No network connection. Check the connection and try again.")
        XCTAssertNil(model.error, "The failure belongs to the book, not to the catalog")
        let count = await calls.count
        XCTAssertEqual(count, 2)
    }

    private actor Calls {
        private(set) var count = 0
        func next() -> Int { count += 1; return count }
    }

    @MainActor func testStaleCacheRemainsVisibleWhenOffline() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let cache = CatalogCache(directory: root)
        let old = date.addingTimeInterval(-7200), date = date
        await cache.save(CatalogSnapshot(catalog: [book("saved")], catalogDate: old, readyDate: old))
        let model = CatalogModel(browser: Browser(pages: [.failure(URLError(.notConnectedToInternet))], failReady: true),
            cache: cache, directory: root, now: { date }, catalogAccess: { true })
        await model.reload(force: false)
        XCTAssertEqual(model.books.map(\.id), ["saved"])
        XCTAssertNotNil(model.error); XCTAssertNotNil(model.legacyError)
        let stored = await cache.load()
        XCTAssertEqual(stored?.catalogDate, old)
    }
    @MainActor func testFirstPagesAndReadyBooksAppearBeforeRemainingPagesFinish() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let gate = Gate(), cache = CatalogCache(directory: root)
        let browser = Browser(pages: [.success(.init(books: [book("first")], cursor: "next")),
            .success(.init(books: [book("second")], cursor: nil))], gate: gate,
            ready: [LibraryBook(id: "ready", title: "Ready", language: "pl", bytes: 1, sha256: "hash", author: "Author")])
        let model = CatalogModel(browser: browser, cache: cache, directory: root, catalogAccess: { true })
        let loading = Task { await model.reload() }
        await gate.waitUntilEntered()
        XCTAssertTrue(model.books.contains { $0.id == "first" })
        // Ready books must not wait behind the remaining catalog pages.
        await browser.waitUntilReadyReturned()
        for _ in 0..<20 where !model.books.contains(where: { $0.id == "ready" }) { await Task.yield() }
        XCTAssertTrue(model.books.contains { $0.id == "ready" })
        XCTAssertTrue(model.loading)
        let incomplete = await cache.load()
        XCTAssertNil(incomplete)
        await gate.release(); await loading.value
        XCTAssertEqual(model.books.map(\.id), ["ready", "first", "second"])
        let stored = await cache.load()
        XCTAssertEqual(stored?.catalog.map(\.id), ["first", "second"])
        let cursors = await browser.cursors
        XCTAssertEqual(cursors, [nil, "next"])
    }
    @MainActor func testForcedRefreshKeepsCompleteSnapshotUntilReplacementIsReady() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let cache = CatalogCache(directory: root), gate = Gate(), date = date
        await cache.save(CatalogSnapshot(catalog: [book("old")], catalogDate: date, readyDate: date))
        let browser = Browser(pages: [.success(.init(books: [book("new")], cursor: "next")),
            .success(.init(books: [], cursor: nil))], gate: gate)
        let model = CatalogModel(browser: browser, cache: cache, directory: root, now: { date }, catalogAccess: { true })
        let loading = Task { await model.reload() }
        await gate.waitUntilEntered()
        XCTAssertEqual(model.books.map(\.id), ["old"])
        await gate.release(); await loading.value
        XCTAssertEqual(model.books.map(\.id), ["new"])
        let stored = await cache.load()
        XCTAssertEqual(stored?.catalog.map(\.id), ["new"])
    }
    @MainActor func testFailedPaginationDoesNotCachePartialCatalog() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let cache = CatalogCache(directory: root)
        let browser = Browser(pages: [.success(.init(books: [book("partial")], cursor: "next")),
            .failure(URLError(.networkConnectionLost))])
        let model = CatalogModel(browser: browser, cache: cache, directory: root, catalogAccess: { true })
        await model.reload()
        XCTAssertEqual(model.books.map(\.id), ["partial"])
        XCTAssertNotNil(model.error)
        let stored = await cache.load()
        XCTAssertNil(stored?.catalogDate)
        XCTAssertTrue(stored?.catalog.isEmpty == true)
    }
    @MainActor func testEmptySuccessfulRefreshClearsRemovedBooksAndCachesEmptyResult() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        let cache = CatalogCache(directory: root), date = date
        await cache.save(CatalogSnapshot(catalog: [book("removed")], catalogDate: date, readyDate: date))
        let browser = Browser(pages: [.success(.init(books: [], cursor: nil))])
        let model = CatalogModel(browser: browser, cache: cache, directory: root, now: { date }, catalogAccess: { true })
        await model.reload()
        await model.reload(force: false)
        XCTAssertTrue(model.books.isEmpty)
        let counts = await browser.counts()
        XCTAssertEqual(counts.0, 1); XCTAssertEqual(counts.1, 1)
    }

    /// "No books found. Try another search." under a failed load blamed the search for a missing connection.
    @MainActor func testAFailedLoadIsNotCalledAnEmptySearchResult() async throws {
        let root = try directory(); defer { try? FileManager.default.removeItem(at: root) }
        func model(_ pages: [Result<CatalogPage, Error>], failReady: Bool, signedIn: Bool) async -> CatalogModel {
            let model = CatalogModel(browser: Browser(pages: pages, failReady: failReady),
                cache: CatalogCache(directory: root.appending(path: UUID().uuidString)), directory: root, catalogAccess: { signedIn })
            await model.reload()
            return model
        }
        let empty = Result<CatalogPage, Error>.success(.init(books: [], cursor: nil))
        let guest = await model([], failReady: true, signedIn: false)
        XCTAssertNotNil(guest.legacyError)
        XCTAssertFalse(guest.foundNothing(in: []), "guest offline")
        let account = await model([empty], failReady: true, signedIn: true)
        XCTAssertNil(account.error); XCTAssertNotNil(account.legacyError)
        XCTAssertFalse(account.foundNothing(in: []), "only the ready books failed")
        let catalog = await model([.failure(URLError(.notConnectedToInternet))], failReady: false, signedIn: true)
        XCTAssertFalse(catalog.foundNothing(in: []), "the catalog failed")

        let loaded = await model([empty], failReady: false, signedIn: true)
        XCTAssertTrue(loaded.foundNothing(in: []))
        let searched = await model([.success(.init(books: [book("one")], cursor: nil))], failReady: true, signedIn: true)
        XCTAssertTrue(searched.foundNothing(in: []), "the search left nothing of the loaded books")
        XCTAssertFalse(searched.foundNothing(in: searched.books))
    }

    private actor Browser: CatalogBrowsing {
        var pages: [Result<CatalogPage, Error>]
        let gate: Gate?
        let ready: [LibraryBook]
        let failReady: Bool
        var cursors: [String?] = []
        var readyCalls = 0
        var readyWaiter: CheckedContinuation<Void, Never>?
        init(pages: [Result<CatalogPage, Error>], gate: Gate? = nil, ready: [LibraryBook] = [], failReady: Bool = false) {
            self.pages = pages; self.gate = gate; self.ready = ready; self.failReady = failReady
        }
        var signedIn: [Bool] = []
        func add(_ page: Result<CatalogPage, Error>) { pages.append(page) }
        func page(cursor: String?, signedIn: Bool) async throws -> CatalogPage {
            cursors.append(cursor); self.signedIn.append(signedIn)
            if cursors.count == 2 { await gate?.enter() }
            guard !pages.isEmpty else { throw URLError(.badServerResponse) }
            return try pages.removeFirst().get()
        }
        func readyBooks() async throws -> [LibraryBook] {
            readyCalls += 1; readyWaiter?.resume(); readyWaiter = nil
            if failReady { throw URLError(.notConnectedToInternet) }
            return ready
        }
        func waitUntilReadyReturned() async {
            if readyCalls == 0 { await withCheckedContinuation { readyWaiter = $0 } }
        }
        func counts() -> (Int, Int) { (cursors.count, readyCalls) }
    }
    private actor Gate {
        var continuation: CheckedContinuation<Void, Never>?
        var waiter: CheckedContinuation<Void, Never>?
        func enter() async {
            await withCheckedContinuation { continuation = $0; waiter?.resume(); waiter = nil }
        }
        func waitUntilEntered() async {
            if continuation == nil { await withCheckedContinuation { waiter = $0 } }
        }
        func release() { continuation?.resume(); continuation = nil }
    }
}
