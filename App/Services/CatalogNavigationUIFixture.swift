#if DEBUG
import Foundation
import SwiftData

@MainActor enum CatalogNavigationUIFixture {
    static var enabled: Bool {
        ProcessInfo.processInfo.arguments.contains("--uitesting") &&
        ProcessInfo.processInfo.arguments.contains("--catalog-navigation-fixture")
    }
    static let books = ["Antek", "Lalka"].map { title in
        CatalogBook(id: title.lowercased(), title: title, language: "pl", author: "Bolesław Prus",
            genres: ["Nowela"], shelves: ["novels"], coverURL: nil, duration: "1:02:07", chapterCount: 1,
            parentID: nil, parentTitle: nil, sourceURL: URL(string: "https://wolnelektury.pl/")!,
            sourceVersion: "fixture", excerpt: "Fixture excerpt", chapters: ["Chapter 1"])
    }
    static var snapshot: CatalogSnapshot {
        CatalogSnapshot(catalog: books, catalogDate: Date(), readyDate: Date())
    }
    static var requests: [String: CatalogModel.Pending] {
        Dictionary(uniqueKeysWithValues: books.map { book in
            (book.id, CatalogModel.Pending(book: book, job: job(book, review: true)))
        })
    }
    private static func job(_ book: CatalogBook, review: Bool) -> CloudAlignmentJob {
        .init(job_id: book.id, title: book.title, language: book.language,
              status: review ? "succeeded_with_review" : "succeeded", progress: 100, error_code: nil)
    }
    static func update(_ pending: inout [String: CatalogModel.Pending]) {
        for id in Array(pending.keys) {
            guard let value = pending[id] else { continue }
            pending[id] = .init(book: value.book, job: job(value.book, review: value.job.status == "succeeded"))
        }
    }
}

/// `--builtin-library-fixture`: the free books of a guest without the network, and "Lalka" is in the library when it has a book.
@MainActor enum BuiltinLibraryUIFixture {
    static var enabled: Bool { LaunchArguments.contains("--uitesting") && LaunchArguments.contains("--builtin-library-fixture") }
    static let books: [LibraryBook] = [
        .init(id: "lalka", title: "Lalka", language: "pl", bytes: 600_000_000, sha256: "fixture"),
        .init(id: "robinson-crusoe", title: "Robinson Crusoe", language: "pl", bytes: 60_000_000, sha256: "fixture"),
        .init(id: GuidedTour.bookID, title: "Alicja w Krainie Czarów", language: "pl", bytes: 70_000_000, sha256: "fixture")]

    static func seed(context: ModelContext) throws {
        guard enabled else { return }
        let items = try context.fetch(FetchDescriptor<LearningItem>())
        guard !items.contains(where: { $0.builtinLibraryID == "lalka" }), let item = items.first else { return }
        item.builtinLibraryID = "lalka"
        try context.save()
    }
}

/// `--guest-catalog-fixture`: the free books and an open catalog of two books without the network. With `--account-fixture` a
/// sign-in opens the same catalog for the account.
struct GuestCatalogUIFixture: CatalogBrowsing {
    static var enabled: Bool { LaunchArguments.contains("--uitesting") && LaunchArguments.contains("--guest-catalog-fixture") }
    static var cache: CatalogCache {
        CatalogCache(directory: FileManager.default.temporaryDirectory.appending(path: "GuestCatalog-\(UUID().uuidString)", directoryHint: .isDirectory))
    }
    func page(cursor: String?, signedIn: Bool) async throws -> CatalogPage {
        CatalogPage(books: await CatalogNavigationUIFixture.books, cursor: nil)
    }
    @MainActor func readyBooks() async throws -> [LibraryBook] { BuiltinLibraryUIFixture.books.filter { $0.id == GuidedTour.bookID } }
}
#endif
