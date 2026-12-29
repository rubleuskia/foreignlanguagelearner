import Foundation
import Observation

/// "Books in the cloud": the person's own books the service keeps (`GET /v1/book-alignments`), largest first, and deleting one
/// to free storage. It works without Premium too, and never touches a book on the device.
@MainActor @Observable
final class CloudStorageModel {
    struct Backend: Sendable {
        var books: @Sendable () async throws -> [CloudAlignmentJob]
        var usage: @Sendable () async throws -> AlignmentUsage
        var delete: @Sendable (String) async throws -> Void

        static let live: Backend = {
            #if DEBUG
            if PremiumUIFixture.enabled { return PremiumUIFixture.shared.storage }
            #endif
            let service = CloudAlignmentService()
            return Backend(books: { try await service.jobs() }, usage: { try await service.usage() }, delete: { try await service.delete($0) })
        }()
    }

    private(set) var books: [CloudAlignmentJob] = []
    /// `nil` until the service has answered; the list works without it.
    private(set) var usage: AlignmentUsage?
    /// The list has been answered at least once.
    private(set) var loaded = false
    /// The id of the book being deleted.
    private(set) var deleting: String?
    private(set) var message: String?

    private let backend: Backend
    /// Tells the screen of the synchronization that a book has left the cloud.
    private let deleted: @MainActor (String) -> Void

    init(backend: Backend = .live, deleted: @escaping @MainActor (String) -> Void = { CloudAlignmentModel.current.leftCloud($0) }) {
        self.backend = backend; self.deleted = deleted
    }

    func load() async {
        do {
            books = Self.largestFirst(try await backend.books())
            loaded = true; message = nil
        } catch where error.isCancellation { return }
        catch { message = error.interfaceText }
        // What is used is shown above the list; the list is enough to delete a book.
        if let value = try? await backend.usage() { usage = value }
    }

    /// True when the book has left the cloud.
    @discardableResult func delete(_ book: CloudAlignmentJob) async -> Bool {
        guard deleting == nil else { return false }
        deleting = book.id; message = nil
        defer { deleting = nil }
        do { try await backend.delete(book.id) }
        catch where error.isCancellation { return false }
        catch { message = error.interfaceText; return false }
        books.removeAll { $0.id == book.id }
        deleted(book.id)
        await load()
        return true
    }

    static func largestFirst(_ books: [CloudAlignmentJob]) -> [CloudAlignmentJob] {
        books.sorted { ($0.stored_bytes ?? 0, $1.title, $1.id) > ($1.stored_bytes ?? 0, $0.title, $0.id) }
    }
}
