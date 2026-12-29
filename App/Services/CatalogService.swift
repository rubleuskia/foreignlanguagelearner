import Foundation
import Observation
import SwiftData

struct CatalogBook: Codable, Identifiable, Sendable, Hashable {
    let id: String
    let title: String
    let language: String
    let author: String
    let genres: [String]
    let shelves: [String]
    let coverURL: URL?
    let duration: String
    let chapterCount: Int
    let parentID: String?
    let parentTitle: String?
    let sourceURL: URL
    let sourceVersion: String
    var excerpt: String? = nil
    var chapters: [String]? = nil
    var prepared: LibraryBook? = nil

    static func == (lhs: Self, rhs: Self) -> Bool { lhs.id == rhs.id && lhs.sourceVersion == rhs.sourceVersion }
    func hash(into hasher: inout Hasher) { hasher.combine(id); hasher.combine(sourceVersion) }
    /// Covers are loaded from the provider's site only.
    var trustedCoverURL: URL? { coverURL.flatMap { CatalogCoverLoader.isCover($0) ? $0 : nil } }
    var libraryIdentity: LibraryBook {
        prepared ?? LibraryBook(id: id, title: title, language: language, bytes: 0, sha256: "", author: author)
    }
    /// A free book. `twin` is the same book in the open catalog, which knows its cover, length and genres; without it the cover
    /// is the one the library names for the book.
    static func ready(_ book: LibraryBook, twin: CatalogBook? = nil) -> Self {
        .init(id: book.id, title: book.title, language: book.language, author: book.metadata.author ?? "",
              genres: twin?.genres ?? [], shelves: ["ready"] + (twin?.shelves ?? []), coverURL: twin?.coverURL ?? book.metadata.coverURL,
              duration: twin?.duration ?? "", chapterCount: book.metadata.chapterCount ?? 0,
              parentID: nil, parentTitle: nil, sourceURL: book.metadata.credits?.url ?? URL(string: "https://wolnelektury.pl/")!,
              sourceVersion: book.sha256, prepared: book)
    }
}

extension CloudAlignmentService {
    func catalogPage(cursor: String?) async throws -> CatalogPage {
        try await request("v1/catalog/books", cursor: cursor)
    }
    func catalogDetail(_ id: String) async throws -> CatalogBook { try await request("v1/catalog/books/\(id)") }
    func openCatalogPage(cursor: String?) async throws -> CatalogPage { try await anonymous("v1/catalog/public-books", cursor: cursor) }
    func openCatalogDetail(_ id: String) async throws -> CatalogBook { try await anonymous("v1/catalog/public-books/\(id)") }
    func importCatalogBook(_ id: String) async throws -> CloudAlignmentJob {
        try await request("v1/catalog/books/\(id)/import", method: "POST")
    }
    /// The prepared catalog book that audio files with these SHA-256 are, or `nil`. Asked before own files are uploaded:
    /// the provider's recordings can be downloaded from its site, and the catalog has them synchronized already.
    func recognizeCatalogBook(audio: [String]) async throws -> CatalogBook? {
        #if DEBUG
        if CatalogRecognitionUIFixture.enabled { return await CatalogRecognitionUIFixture.book }
        #endif
        struct Answer: Decodable { let book: CatalogBook? }
        let answer: Answer = try await request("v1/catalog/recognize", method: "POST", body: JSONEncoder().encode(["audio_sha256": audio]))
        return answer.book
    }
}

extension Error {
    /// Task cancellation surfaces from URLSession as `URLError(.cancelled)`, whose system text ("cancelled", "anulowane", …)
    /// is not an error for the user: SwiftUI cancels `.task` work whenever a view disappears or re-renders.
    var isCancellation: Bool {
        if self is CancellationError { return true }
        let error = self as NSError
        return error.domain == NSURLErrorDomain && error.code == NSURLErrorCancelled
    }
}

@MainActor @Observable final class CatalogModel {
    static let shared = CatalogModel()
    struct Pending: Codable { let book: CatalogBook; var job: CloudAlignmentJob }
    var books: [CatalogBook] = []
    /// Books for the shelves. A work inside a collection is reached through it, unless the collection itself is not offered.
    var shelfBooks: [CatalogBook] {
        let ids = Set(books.map(\.id))
        return books.filter { book in book.parentID.map { !ids.contains($0) } ?? true }
    }
    /// An empty list after a failure says nothing about the search: the failure shown above it explains it.
    func foundNothing(in filtered: [CatalogBook]) -> Bool {
        !loading && error == nil && filtered.isEmpty && (legacyError == nil || !books.isEmpty)
    }
    var pending: [String: Pending] = [:]
    var loading = false
    enum DownloadStage { case downloading, importing }
    /// The books on their way to the library, by ID, whichever screen asked for them. The model owns a download, not the
    /// screen: another tab or a closed screen does not stop it.
    private(set) var downloads: [String: DownloadStage] = [:]
    /// Why the last download of a book failed, by its ID.
    private(set) var downloadErrors: [String: String] = [:]
    var error: String?
    var legacyError: String?
    /// Set when the book needs Premium; the view shows its page.
    var limit: LibraryLimit?
    /// False for guests: they see the catalog and add its books after signing in.
    private(set) var hasCatalogAccess = false
    /// A book that another screen sends the learner to: own files that turned out to be it. The catalog comes forward on its page.
    var bookToOpen: CatalogBook?
    /// The book whose page offered the sign-in. The change of account rebuilds every screen, and the catalog opens on it again.
    var bookToReturnTo: CatalogBook?
    var returnsToBook: Bool { bookToReturnTo != nil && !AccountModel.shared.profile.isGuest }
    private var transfers: [String: Task<PersistentIdentifier?, any Error>] = [:]
    private var automatic: Set<String> = []
    private var polling = false
    private let service = CloudAlignmentService()
    private let legacy = BuiltinLibraryService()
    private let fetchPrepared: @Sendable (LibraryBook) async throws -> URL
    private let browser: any CatalogBrowsing
    private let cache: CatalogCache
    private let directory: URL
    private let now: @Sendable () -> Date
    private let catalogAccess: @MainActor @Sendable () async -> Bool
    private var snapshot = CatalogSnapshot()
    /// The pages of the catalog on screen: the first load shows them before they are all there.
    private var catalogShown: [CatalogBook] = []
    private var restored = false
    private var stateURL: URL { directory.appending(path: "catalog-imports.json") }

    init(browser: (any CatalogBrowsing)? = nil, cache: CatalogCache = CatalogCache(),
         directory: URL = CloudAlignmentFiles.root, now: @escaping @Sendable () -> Date = { Date() },
         fetchPrepared: (@Sendable (LibraryBook) async throws -> URL)? = nil,
         catalogAccess: @escaping @MainActor @Sendable () async -> Bool = { await AccountModel.shared.hasCatalogAccess() }) {
        self.fetchPrepared = fetchPrepared ?? { [legacy] in try await legacy.download($0) }
        #if DEBUG
        self.browser = browser ?? (GuestCatalogUIFixture.enabled ? GuestCatalogUIFixture() : CatalogBrowser(service: service, library: legacy))
        self.cache = GuestCatalogUIFixture.enabled ? GuestCatalogUIFixture.cache : cache
        #else
        self.browser = browser ?? CatalogBrowser(service: service, library: legacy)
        self.cache = cache
        #endif
         self.directory = directory; self.now = now
        #if DEBUG
        if CatalogNavigationUIFixture.enabled { self.catalogAccess = { true } }
        else if GuestCatalogUIFixture.enabled { self.catalogAccess = { !AccountModel.shared.profile.isGuest } }
        else { self.catalogAccess = catalogAccess }
        #else
        self.catalogAccess = catalogAccess
        #endif
        #if DEBUG
        if CatalogNavigationUIFixture.enabled {
            snapshot = CatalogNavigationUIFixture.snapshot
            hasCatalogAccess = true
            books = snapshot.catalog; pending = CatalogNavigationUIFixture.requests
            restored = true
            return
        }
        #endif
        if let data = try? Data(contentsOf: stateURL), let stored = try? JSONDecoder().decode([String: Pending].self, from: data) { pending = stored }
    }
    func save() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try JSONEncoder().encode(pending).write(to: stateURL, options: .atomic)
    }
    func reload(force: Bool = true) async {
        guard !loading else { return }
        #if DEBUG
        if BuiltinLibraryUIFixture.enabled {
            // Neither read from the cache nor saved to it: the next launch on this simulator would show the fixture.
            snapshot.ready = BuiltinLibraryUIFixture.books; display()
            return
        }
        #endif
        loading = true; error = nil; legacyError = nil
        defer { loading = false }
        hasCatalogAccess = await catalogAccess()
        if !restored {
            if let saved = await cache.load() { snapshot = saved }
            restored = true
        }
        // Another catalog than the one on hand: an account's is not for a guest, an open one is shown until the account's arrives.
        if !hasCatalogAccess, snapshot.catalogSignedIn != false { snapshot.catalog = [] }
        if (snapshot.catalogSignedIn ?? true) != hasCatalogAccess { snapshot.catalogDate = nil }
        display()
        guard !Task.isCancelled else { return }
        let date = now()
        async let catalogChanged = refreshCatalog(force: force, at: date)
        async let readyChanged = refreshReady(force: force, at: date)
        let changed = await (catalogChanged, readyChanged)
        if changed.0 || changed.1 { await cache.save(snapshot) }
    }
    private func display(catalog: [CatalogBook]? = nil) {
        books = Self.merged(ready: snapshot.ready, catalog: catalog ?? snapshot.catalog)
        catalogShown = catalog ?? snapshot.catalog
    }
    /// The free books first. The open catalog has them too, under other ids: one book is not offered both free and with Premium.
    static func merged(ready: [LibraryBook], catalog: [CatalogBook]) -> [CatalogBook] {
        let sources = Set(ready.compactMap { $0.metadata.credits?.url })
        let twins = Dictionary(catalog.filter { sources.contains($0.sourceURL) }.map { ($0.sourceURL, $0) }, uniquingKeysWith: { first, _ in first })
        return ready.map { book in .ready(book, twin: book.metadata.credits.flatMap { twins[$0.url] }) }
            + catalog.filter { !sources.contains($0.sourceURL) }
    }
    /// Whether the book waits for Premium: every book of the catalog except the free ones, for a guest and for an account without it.
    func needsPremium(_ book: CatalogBook) -> Bool {
        guard book.prepared == nil else { return false }
        return !hasCatalogAccess || (PremiumModel.shared.allowance?.premium ?? CatalogBookLock.shared.knownPremium) == false
    }
    /// Books are marked "Free" or "Premium" only for a person to whom the difference matters.
    var marksAccess: Bool {
        !hasCatalogAccess || (PremiumModel.shared.allowance?.premium ?? CatalogBookLock.shared.knownPremium) == false
    }
    private func refreshCatalog(force: Bool, at date: Date) async -> Bool {
        guard force || !CatalogSnapshot.isFresh(snapshot.catalogDate, at: date) else { return false }
        var collected: [CatalogBook] = [], cursor: String?, seen: Set<String> = []
        let showPages = snapshot.catalog.isEmpty, signedIn = hasCatalogAccess
        do {
            repeat {
                try Task.checkCancellation()
                let page = try await browser.page(cursor: cursor, signedIn: signedIn)
                try Task.checkCancellation()
                collected += page.books
                if showPages { display(catalog: collected) }
                cursor = page.cursor
                if let cursor, !seen.insert(cursor).inserted { throw CloudAlignmentFiles.invalid("Invalid catalog cursor.") }
            } while cursor != nil
            snapshot.catalog = collected; snapshot.catalogDate = date; snapshot.catalogSignedIn = signedIn
            display()
            return true
        } catch where error.isCancellation { return false }
        catch { if !Task.isCancelled { self.error = error.interfaceText }; return false }
    }
    private func refreshReady(force: Bool, at date: Date) async -> Bool {
        guard force || !CatalogSnapshot.isFresh(snapshot.readyDate, at: date) else { return false }
        do {
            let ready = try await browser.readyBooks()
            try Task.checkCancellation()
            snapshot.ready = ready; snapshot.readyDate = date
            // Preserve already visible first-load pages while the catalog is still arriving.
            display(catalog: catalogShown)
            return true
        } catch where error.isCancellation { return false }
        catch { if !Task.isCancelled { legacyError = error.interfaceText }; return false }
    }
    /// The excerpt and the chapters, which the list does not carry.
    func detail(_ book: CatalogBook) async -> CatalogBook? {
        if book.chapters != nil { return book }
        guard book.prepared == nil else { return nil }
        return hasCatalogAccess ? try? await service.catalogDetail(book.id) : try? await service.openCatalogDetail(book.id)
    }
    /// Opens the page of a catalog book from outside the catalog. A caller that has only the id gets the book loaded.
    func open(_ id: String, known: CatalogBook? = nil) async throws {
        let book = if let book = known ?? books.first(where: { $0.id == id }) { book } else { try await service.catalogDetail(id) }
        // A free book is opened as the free one.
        bookToOpen = books.first { $0.prepared?.metadata.credits?.url == book.sourceURL } ?? book
    }
    func start(_ book: CatalogBook) async {
        guard downloads[book.id] == nil else { return }
        error = nil
        do {
            let job = try await service.importCatalogBook(book.id)
            pending[book.id] = .init(book: book, job: job)
            try save()
            automatic.insert(book.id)
        } catch where error.isCancellation {
        } catch let limit as LibraryLimit { self.limit = Self.explained(limit)
        } catch { self.error = error.interfaceText }
    }
    /// The service gives one code for everything that needs Premium.
    private static func explained(_ limit: LibraryLimit) -> LibraryLimit { limit == .premiumRequired ? .catalogBook : limit }
    func suspendAutomaticDownloads() { automatic.removeAll() }
    func poll(context: ModelContext) async {
        #if DEBUG
        if CatalogNavigationUIFixture.enabled {
            CatalogNavigationUIFixture.update(&pending)
            return
        }
        #endif
        guard !polling else { return }
        polling = true
        defer { polling = false }
        for id in Array(pending.keys) {
            guard var value = pending[id] else { continue }
            do {
                if !value.job.terminal { value.job = try await service.status(value.job.id); pending[id] = value; try save() }
                if value.job.succeeded, automatic.contains(id) { await download(value.book, context: context) }
            } catch where error.isCancellation { return }
            catch { self.error = error.interfaceText }
        }
    }
    /// Brings the book into the library; returns it, or `nil` when the download failed, was cancelled or already goes on.
    @discardableResult func download(_ book: CatalogBook, context: ModelContext) async -> LearningItem? {
        let id = book.id
        guard downloads[id] == nil else { return nil }
        downloads[id] = .downloading; downloadErrors[id] = nil; error = nil
        let transfer = Task { try await self.transfer(book, context: context) }
        transfers[id] = transfer
        defer { downloads[id] = nil; transfers[id] = nil; automatic.remove(id) }
        do {
            // An automatic download stops with the poll that started it, when the app leaves the foreground.
            let item = try await withTaskCancellationHandler { try await transfer.value } onCancel: { transfer.cancel() }
            return item.flatMap { context.model(for: $0) as? LearningItem }
        } catch where error.isCancellation { return nil }
        catch let limit as LibraryLimit { self.limit = Self.explained(limit); return nil }
        catch {
            downloadErrors[id] = error.interfaceText
            // Nobody has the page of this book open.
            if automatic.contains(id) { self.error = error.interfaceText }
            return nil
        }
    }
    /// Stops a download; a book that is already being added to the library gets there.
    func cancelDownload(_ id: String) {
        if downloads[id] == .downloading { transfers[id]?.cancel() }
    }
    private func transfer(_ book: CatalogBook, context: ModelContext) async throws -> PersistentIdentifier? {
        let url: URL
        if let prepared = book.prepared { url = try await fetchPrepared(prepared) }
        else {
            guard let job = pending[book.id]?.job, job.succeeded else { return nil }
            url = try await service.download(job.id)
        }
        defer { try? FileManager.default.removeItem(at: url) }
        try Task.checkCancellation()
        downloads[book.id] = .importing
        return try await CatalogImporter.commit(url, book: book, context: context).persistentModelID
    }
}

enum CatalogImporter {
    @MainActor static func commit(_ archive: URL, book: CatalogBook, context: ModelContext) async throws -> LearningItem {
        let importer = BookImportService()
        let preview = try await importer.previewArchive(archive)
        var staged: BookImportService.Prepared?
        do {
            // The free packages carry no cover of their own.
            var cover: Data?
            if preview.coverFilename == nil, let url = book.trustedCoverURL {
                cover = await CatalogCoverLoader.shared.data(url).flatMap { try? BookCoverService.jpeg($0) }
            }
            let prepared = try await importer.prepare(preview, title: book.title, sourceLanguage: book.language,
                orderedTracks: preview.tracks, transcriptPath: preview.selectedTranscript, externalTranscript: nil, coverData: cover)
            _ = try await importer.vocabularyPreview(prepared)
            try Task.checkCancellation()
            try await importer.movePreparedToLibrary(prepared); staged = prepared
            try Task.checkCancellation()
            // The package keeps the titles of its manifest; only the book in the library has the short ones.
            let names = CatalogChapterNames.short(prepared.tracks.map(\.title), title: book.title, author: book.author)
            let tracks = zip(prepared.tracks, names).map { track, name in var track = track; track.title = name; return track }
            let item = LearningItem(id: prepared.itemID, title: prepared.title, mediaKind: "audio", mediaFilename: "",
                transcriptFilename: prepared.transcriptFilename, duration: prepared.duration, segments: [],
                sourceLanguageCode: prepared.sourceLanguage, tracks: tracks, lastTrackID: tracks.first?.id)
            item.coverFilename = prepared.coverFilename ?? ""
            item.bundledCoverName = book.prepared?.metadata.coverName ?? "cover-books"
            item.readingVocabularyMigrationVersion = 1
            let result = try BuiltinLibraryIdentity.commit(item, bookID: book.id, context: context)
            if result.id == item.id { await importer.complete(prepared) }
            else { await importer.rollback(prepared) }
            await importer.cancel(preview)
            return result
        } catch {
            if let staged { await importer.rollback(staged) }
            await importer.cancel(preview)
            throw error
        }
    }
}
