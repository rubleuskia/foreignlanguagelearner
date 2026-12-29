import XCTest
@testable import ForeignLanguageLearner

/// "Books in the cloud": the list of the person's own books the service keeps, and deleting one to free storage.
@MainActor final class CloudStorageModelTests: XCTestCase {
    private final class Cloud: @unchecked Sendable {
        var books: [CloudAlignmentJob]
        var failure: (any Error)?
        var usageFails = false
        private(set) var deleted: [String] = []
        init(_ books: [CloudAlignmentJob]) { self.books = books }

        var usage: AlignmentUsage {
            AlignmentUsage(audioSeconds: .init(limit: 72_000, used: 0), jobsToday: .init(limit: 10, used: 0),
                           storageBytes: .init(limit: 10_000_000_000, used: books.reduce(0) { $0 + ($1.stored_bytes ?? 0) }), hoursResetAt: 0)
        }
        var backend: CloudStorageModel.Backend {
            .init(books: { self.books }, usage: { if self.usageFails { throw URLError(.timedOut) }; return self.usage }, delete: { id in
                if let failure = self.failure { throw failure }
                self.deleted.append(id)
                self.books.removeAll { $0.id == id }
            })
        }
    }

    private func book(_ id: String, _ title: String, bytes: Int64?, status: String = "succeeded") -> CloudAlignmentJob {
        CloudAlignmentJob(job_id: id, title: title, language: "pl", status: status, progress: 100, error_code: nil, stored_bytes: bytes)
    }

    func testTheBooksAreListedLargestFirstWithWhatIsUsed() async {
        let cloud = Cloud([book("s", "Small", bytes: 200_000_000), book("n", "No files yet", bytes: nil, status: "awaiting_upload"),
                           book("l", "Large", bytes: 1_500_000_000), book("m", "Middle", bytes: 900_000_000)])
        let model = CloudStorageModel(backend: cloud.backend, deleted: { _ in })
        XCTAssertFalse(model.loaded)
        await model.load()
        XCTAssertTrue(model.loaded)
        XCTAssertEqual(model.books.map(\.title), ["Large", "Middle", "Small", "No files yet"])
        XCTAssertEqual(model.usage?.storageBytes, .init(limit: 10_000_000_000, used: 2_600_000_000))
        XCTAssertNil(model.message)
    }

    func testDeletingABookFreesItsStorageAndTellsTheScreenOfTheSynchronization() async {
        let cloud = Cloud([book("s", "Small", bytes: 200_000_000), book("l", "Large", bytes: 1_500_000_000)])
        var left: [String] = []
        let model = CloudStorageModel(backend: cloud.backend, deleted: { left.append($0) })
        await model.load()
        let deleted = await model.delete(model.books[0])
        XCTAssertTrue(deleted)
        XCTAssertEqual(cloud.deleted, ["l"])
        XCTAssertEqual(left, ["l"])
        XCTAssertEqual(model.books.map(\.title), ["Small"])
        XCTAssertEqual(model.usage?.storageBytes.used, 200_000_000, "What is used is read again")
        XCTAssertNil(model.deleting)
    }

    func testABookThatIsBeingSynchronizedStaysAndTheReasonIsShown() async {
        useInterfaceLanguage("en")
        let cloud = Cloud([book("l", "Large", bytes: 1_500_000_000, status: "aligning")])
        cloud.failure = CloudStorageProblem.inProgress
        var left: [String] = []
        let model = CloudStorageModel(backend: cloud.backend, deleted: { left.append($0) })
        await model.load()
        let deleted = await model.delete(model.books[0])
        XCTAssertFalse(deleted)
        XCTAssertEqual(model.message, "A book that is being synchronized cannot be deleted yet.")
        XCTAssertEqual(model.books.map(\.id), ["l"])
        XCTAssertEqual(left, [])
        // Once it has finished, the same button deletes it.
        cloud.failure = nil
        let later = await model.delete(model.books[0])
        XCTAssertTrue(later)
        XCTAssertNil(model.message)
        XCTAssertEqual(model.books.map(\.id), [])
    }

    /// The list is what a book is deleted from; what is used is only shown above it.
    func testTheListWorksWithoutTheAnswerAboutWhatIsUsed() async {
        let cloud = Cloud([book("l", "Large", bytes: 1_500_000_000)])
        cloud.usageFails = true
        let model = CloudStorageModel(backend: cloud.backend, deleted: { _ in })
        await model.load()
        XCTAssertEqual(model.books.map(\.id), ["l"])
        XCTAssertNil(model.usage)
        XCTAssertNil(model.message)
    }

    func testAListThatDidNotLoadSaysSo() async {
        useInterfaceLanguage("en")
        let model = CloudStorageModel(backend: .init(books: { throw URLError(.notConnectedToInternet) },
                                                     usage: { throw URLError(.notConnectedToInternet) }, delete: { _ in }), deleted: { _ in })
        await model.load()
        XCTAssertFalse(model.loaded)
        XCTAssertEqual(model.message, "No network connection. Check the connection and try again.")
    }
}
