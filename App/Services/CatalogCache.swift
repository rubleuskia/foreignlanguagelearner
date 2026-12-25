import Foundation

struct CatalogPage: Decodable, Sendable {
    let books: [CatalogBook]
    let cursor: String?
}

protocol CatalogBrowsing: Sendable {
    /// `signedIn`: the account's catalog; otherwise the open one, the same prepared books without a sign-in.
    func page(cursor: String?, signedIn: Bool) async throws -> CatalogPage
    func readyBooks() async throws -> [LibraryBook]
}

struct CatalogBrowser: CatalogBrowsing {
    let service: CloudAlignmentService
    let library: BuiltinLibraryService
    func page(cursor: String?, signedIn: Bool) async throws -> CatalogPage {
        signedIn ? try await service.catalogPage(cursor: cursor) : try await service.openCatalogPage(cursor: cursor)
    }
    func readyBooks() async throws -> [LibraryBook] { try await library.books().books }
}

struct CatalogSnapshot: Codable, Sendable {
    var catalog: [CatalogBook] = []
    var ready: [LibraryBook] = []
    var catalogDate: Date?
    var readyDate: Date?
    /// False when `catalog` is the open one. An operator's holds books that nobody else may add.
    var catalogSignedIn: Bool? = nil

    static func isFresh(_ date: Date?, at now: Date) -> Bool {
        guard let date else { return false }
        return (0..<3600).contains(now.timeIntervalSince(date))
    }
}

/// Only completed metadata responses are persisted; imports and signed URLs stay separate.
actor CatalogCache {
    private struct Stored: Codable {
        let version: Int
        let api: URL
        let snapshot: CatalogSnapshot
    }
    private let file: URL
    private let api: URL

    init(directory: URL = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appending(path: "BookCatalog", directoryHint: .isDirectory), api: URL = BuiltinLibraryService.baseURL) {
        file = directory.appending(path: "metadata.json"); self.api = api
    }

    func load() -> CatalogSnapshot? {
        guard let data = try? Data(contentsOf: file),
              let stored = try? JSONDecoder().decode(Stored.self, from: data),
              stored.version == 1, stored.api == api else { return nil }
        return stored.snapshot
    }

    func save(_ snapshot: CatalogSnapshot) {
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try JSONEncoder().encode(Stored(version: 1, api: api, snapshot: snapshot)).write(to: file, options: .atomic)
        } catch {
            // Cache eviction or a full disk must not turn a successful metadata fetch into a failure.
        }
    }
}
