import SwiftData
import XCTest
@testable import ForeignLanguageLearner

/// Account switches on real store files under a throwaway root: files move or disappear only after their store is closed.
@MainActor final class AccountSwitchTests: XCTestCase {
    private let account = AccountProfile.account(.google, subject: "107", email: nil, name: nil)
    private let credentials = SwitchCredentialStore()
    private var base: URL!
    private var suite = ""
    private var defaults: UserDefaults!
    private var openProfile = ""

    override func setUp() async throws {
        base = FileManager.default.temporaryDirectory.appending(path: "AccountSwitchTests-\(UUID().uuidString)")
        let roots = ProfileStorage.Roots(applicationSupport: base.appending(path: "Support"), caches: base.appending(path: "Caches"))
        try FileManager.default.createDirectory(at: roots.applicationSupport, withIntermediateDirectories: true)
        openProfile = ProfileStorage.currentID
        ProfileStorage.useFixtureRoots(roots)
        suite = "AccountSwitchTests-\(UUID().uuidString)"
        defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
    }

    override func tearDown() async throws {
        ProfileStorage.useFixtureRoots(nil)
        ProfileStorage.currentID = openProfile
        defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.removeItem(at: base)
    }

    func testGuestStoreMovesOnlyAfterARunningBackupHasEnded() async throws {
        let model = launch()
        try addPhrases(5_000, to: model)
        weak var guest = model.session?.container
        let context = try XCTUnwrap(guest?.mainContext)
        let backup = Task { try await LibraryBackupService.exportInBackground(context: context) }
        try await Task.sleep(for: .milliseconds(50))

        await model.resolveTransfer(account, move: true)

        XCTAssertNil(guest, "The guest's store moved while it was open")
        XCTAssertNil(model.openError)
        XCTAssertEqual(model.profile.id, account.id)
        XCTAssertEqual(try phrases(in: model), 5_000)
        do { _ = try await backup.value; XCTFail("The backup outlived its profile") } catch { XCTAssertTrue(error is CancellationError, "\(error)") }
    }

    func testGuestStoreThatStaysOpenIsNotMoved() async throws {
        let model = launch(), file = ProfileStorage.url(.store, profile: "guest")
        try addPhrases(3, to: model)
        defaults.set(2, forKey: "learning.cooldown.level.1")
        try credentials.save(savedSession)
        var holder = try XCTUnwrap(model.session?.container) as ModelContainer?

        await model.resolveTransfer(account, move: true)

        XCTAssertTrue(model.profile.isGuest)
        XCTAssertEqual(model.message, ProfileStorageError.storeInUse.localizedDescription)
        XCTAssertTrue(ProfileStorage.isEmpty(account.id))
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        XCTAssertEqual(try phrases(in: model), 3)
        XCTAssertEqual(defaults.integer(forKey: "learning.cooldown.level.1"), 2)
        XCTAssertFalse(defaults.bool(forKey: AccountModel.guestTransferredKey))
        XCTAssertNil(try credentials.load(), "The guest kept the account's cloud session")

        // Nothing is lost: the same transfer succeeds once the store is free.
        XCTAssertNotNil(holder); holder = nil
        await model.resolveTransfer(account, move: true)
        XCTAssertEqual(model.profile.id, account.id)
        XCTAssertEqual(try phrases(in: model), 3)
    }

    func testDeletedAccountsOpenStoreIsRemovedAtTheNextLaunch() async throws {
        let model = launch(), folder = ProfileStorage.Roots.system.applicationSupport(for: account.id)
        await model.resolveTransfer(account, move: false)
        try addPhrases(3, to: model)
        try credentials.save(savedSession)
        var holder = try XCTUnwrap(model.session?.container) as ModelContainer?

        await model.deleteAccount()

        XCTAssertTrue(model.profile.isGuest)
        XCTAssertNotNil(model.message)
        // The store is still whole for whoever reads it.
        XCTAssertEqual(try ModelContext(XCTUnwrap(holder)).fetchCount(FetchDescriptor<DictionaryEntry>()), 3)
        XCTAssertTrue(FileManager.default.fileExists(atPath: folder.path))

        holder = nil
        _ = launch()
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
        XCTAssertNil(defaults.stringArray(forKey: AccountModel.filesToDeleteKey))
    }

    func testDeletedAccountsClosedStoreIsRemovedAtOnce() async throws {
        let model = launch(), folder = ProfileStorage.Roots.system.applicationSupport(for: account.id)
        await model.resolveTransfer(account, move: false)
        try addPhrases(3, to: model)
        try credentials.save(savedSession)

        await model.deleteAccount()

        XCTAssertTrue(model.profile.isGuest)
        XCTAssertNil(model.message)
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
        XCTAssertNil(defaults.stringArray(forKey: AccountModel.filesToDeleteKey))
    }

    /// Signing in to the account again makes its files wanted: the postponed removal is off.
    func testReturningToADeletedAccountCancelsTheRemoval() async throws {
        let model = launch()
        defaults.set([account.id], forKey: AccountModel.filesToDeleteKey)
        await model.resolveTransfer(account, move: false)
        try addPhrases(2, to: model)
        await model.signOut()
        let next = launch()
        await next.resolveTransfer(account, move: false)
        XCTAssertEqual(try phrases(in: next), 2)
    }

    func testVocabularyIndexIsClosedBeforeItsFileIsDeleted() async throws {
        let model = launch(), folder = ProfileStorage.Roots.system.applicationSupport(for: account.id)
        let guest = try XCTUnwrap(model.session?.readingVocabulary.index)
        _ = try await guest.reconcile(["pl": ["dom"]])
        await model.resolveTransfer(account, move: true)
        do { _ = try await guest.summaries(); XCTFail("The guest's index is still in use") }
        catch { XCTAssertEqual(error as? ReadingVocabularyError, .notReady) }

        // Late work of a deleted account must not bring its folder back.
        let deleted = try XCTUnwrap(model.session?.readingVocabulary.index)
        try credentials.save(savedSession)
        await model.deleteAccount()
        _ = try? await deleted.summaries()
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
    }

    func testCancellingReadsWaitsUntilTheyHaveEnded() async throws {
        let model = launch(), container = try XCTUnwrap(model.session?.container)
        let ended = Flag()
        let read = Task {
            try await ProfileStoreReads.run(container) { _ in
                while !Task.isCancelled { usleep(1_000) }
                usleep(200_000)
                ended.set()
            }
        }
        try await Task.sleep(for: .milliseconds(20))
        await ProfileStoreReads.cancelAll()
        XCTAssertTrue(ended.isSet)
        try await read.value
    }

    private var savedSession: AccountCredentials {
        .init(clientID: "client", apiURL: BuiltinLibraryService.baseURL, subject: "107", email: nil, name: nil, isOperator: false,
              accessToken: "access", refreshToken: "refresh", expiresAt: .now.addingTimeInterval(900))
    }

    private func launch() -> AccountModel {
        AccountModel(defaults: defaults, inMemory: false,
                     cloud: AccountSession(clientID: "client", store: credentials, client: SwitchHTTPClient()),
                     releaseTimeout: .milliseconds(300))
    }

    private func addPhrases(_ count: Int, to model: AccountModel) throws {
        let context = try XCTUnwrap(model.session?.container.mainContext)
        let item = LearningItem(id: UUID(), title: "Book", mediaKind: "text", mediaFilename: "", transcriptFilename: "",
                                duration: 0, segments: [])
        for index in 0..<count {
            let text = "słowo \(index)"
            context.insert(DictionaryEntry(text: text, item: item, segmentIndex: 0,
                context: .init(text: text, selection: NSRange(location: 0, length: text.utf16.count)), audioStart: 0, audioEnd: 1))
        }
        try context.save()
    }

    private func phrases(in model: AccountModel) throws -> Int {
        try XCTUnwrap(model.session, model.openError ?? "").container.mainContext.fetchCount(FetchDescriptor<DictionaryEntry>())
    }
}

private final class Flag: @unchecked Sendable {
    private let lock = NSLock()
    private var value = false
    var isSet: Bool { lock.withLock { value } }
    func set() { lock.withLock { value = true } }
}

private final class SwitchCredentialStore: AccountCredentialStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: AccountCredentials?
    func load() throws -> AccountCredentials? { lock.withLock { stored } }
    func save(_ value: AccountCredentials?) throws { lock.withLock { stored = value } }
}

/// The server accepts every request.
private struct SwitchHTTPClient: ContextAnalysisHTTPClient {
    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        (Data("{}".utf8), HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
    }
}
