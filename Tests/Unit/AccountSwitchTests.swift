import SwiftData
import SwiftUI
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

    /// R5-IOS1-08: an accessibility client may keep the screens of a closed profile in memory, and their queries answer the saves of
    /// the next one. The screens keep no store open and do not stop the app.
    func testAScreenThatStaysInMemoryDoesNotReadTheClosedStore() async throws {
        let model = launch()
        await model.resolveTransfer(account, move: false)
        try addPhrases(3, to: model)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene), shown = ShownPhrases()
        window.rootViewController = UIHostingController(rootView: LeftScreen(session: model.session, shown: shown))
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        for _ in 0..<100 where shown.count != 3 { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(shown.count, 3)
        weak var closed = model.session?.container

        await model.signOut()

        XCTAssertTrue(model.profile.isGuest)
        XCTAssertNil(closed, "The screen keeps the store of the account open")
        try addPhrases(2, to: model)
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertEqual(shown.count, 0, "The screen shows phrases of a profile")
    }

    /// R4-PAR-06: files on their way to the synchronization are sent in the name of the open account.
    func testTheAccountWaitsForFilesOnTheirWayToTheSynchronization() async throws {
        useInterfaceLanguage("en")
        let model = launch()
        await model.resolveTransfer(account, move: false)
        try credentials.save(savedSession)
        let text = base.appending(path: "book.txt")
        try Data("A long book".utf8).write(to: text)
        let upload = CloudAlignmentModel.current
        let choosing = Task { await upload.selectText(text) }
        while !upload.working { await Task.yield() }

        await model.signOut()
        XCTAssertEqual(model.message, "Wait for the files to finish loading before changing the account.")
        XCTAssertEqual(model.profile.id, account.id)
        model.message = nil
        await model.deleteAccount()
        XCTAssertEqual(model.message, "Wait for the files to finish loading before changing the account.")
        XCTAssertEqual(model.profile.id, account.id)
        XCTAssertNotNil(try credentials.load(), "The session of the upload ended")

        await choosing.value
        await model.signOut()
        XCTAssertTrue(model.profile.isGuest)
        XCTAssertNil(model.message)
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

    /// The app may be closed while the account's screens go: by then the removal is recorded and the cloud session is gone.
    func testDeletionIsRecordedBeforeTheGuestOpens() async throws {
        let model = try await launchWithAccount()
        var holder = try XCTUnwrap(model.session?.container) as ModelContainer?
        let deletion = Task { await model.deleteAccount() }
        while model.session != nil { await Task.yield() }

        XCTAssertNotNil(holder)
        XCTAssertNotNil(defaults.data(forKey: AccountModel.activeKey), "The guest is not open yet")
        XCTAssertEqual(defaults.stringArray(forKey: AccountModel.filesToDeleteKey), [account.id])
        XCTAssertNil(try credentials.load())
        holder = nil
        await deletion.value
        XCTAssertTrue(model.profile.isGuest)
        XCTAssertNil(defaults.stringArray(forKey: AccountModel.filesToDeleteKey))
    }

    func testLaunchAfterAnInterruptedDeletionOpensTheGuest() async throws {
        var model = try await launchWithAccount() as AccountModel?
        try await closeApp(&model)
        defaults.set([account.id], forKey: AccountModel.filesToDeleteKey)

        try assertGuestIsWhole(launch())
        try assertGuestIsWhole(launch())
    }

    /// The guest's values were already back in the standard defaults when the app closed.
    func testLaunchAfterADeletionInterruptedAtItsLastStepKeepsTheGuestsSettings() async throws {
        var model = try await launchWithAccount() as AccountModel?
        try await closeApp(&model)
        defaults.set([account.id], forKey: AccountModel.filesToDeleteKey)
        try ProfileDefaults.capture(from: defaults, to: ProfileStorage.url(.defaults, profile: account.id))
        try ProfileDefaults.restore(into: defaults, from: ProfileStorage.url(.defaults, profile: "guest"))

        try assertGuestIsWhole(launch())
    }

    func testGuestThatCouldNotOpenAfterADeletionOpensAtTheNextLaunch() async throws {
        var model = try await launchWithAccount() as AccountModel?
        let guestValues = ProfileStorage.url(.defaults, profile: "guest").path
        try FileManager.default.setAttributes([.posixPermissions: 0], ofItemAtPath: guestValues)
        await model?.deleteAccount()

        XCTAssertEqual(model?.profile.id, account.id)
        XCTAssertEqual(model?.message, AppLanguage.text("The account is deleted. Its data on this device will be removed the next time the app starts."))
        XCTAssertEqual(try phrases(in: XCTUnwrap(model)), 3)
        let hasCloudSession = await model?.hasCloudSession()
        XCTAssertEqual(hasCloudSession, false)

        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: guestValues)
        try await closeApp(&model)
        try assertGuestIsWhole(launch())
    }

    /// The deleted account is still on screen, and its learner signs in again: a new account with the same files.
    func testSigningInAgainOnAnOpenDeletedAccountCancelsTheRemoval() async throws {
        var model = try await launchWithAccount() as AccountModel?
        defaults.set([account.id], forKey: AccountModel.filesToDeleteKey)
        await model?.open(identity: AccountIdentity(provider: .google, subject: "107", email: nil, name: nil))
        try await closeApp(&model)

        let next = launch()
        XCTAssertEqual(next.profile.id, account.id)
        XCTAssertEqual(try phrases(in: next), 3)
    }

    /// The account's values could not be written to its file, so it stays open and must keep them.
    func testAccountThatCouldNotBeLeftKeepsItsSettings() async throws {
        let model = try await launchWithAccount()
        try FileManager.default.createDirectory(at: ProfileStorage.url(.defaults, profile: account.id), withIntermediateDirectories: false)
        await model.signOut()

        XCTAssertEqual(model.profile.id, account.id)
        XCTAssertNotNil(model.message)
        XCTAssertEqual(defaults.double(forKey: cooldown), 9)
        XCTAssertTrue(ContextAnalysisSettings.isCloudAnalysisEnabled(in: defaults))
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

    private let cooldown = "learning.cooldown.level.1"

    /// The account is open with 3 phrases, its own setting and consent; the guest left 2 phrases and another setting.
    private func launchWithAccount() async throws -> AccountModel {
        let model = launch()
        try addPhrases(2, to: model)
        defaults.set(6.0, forKey: cooldown)
        await model.resolveTransfer(account, move: false)
        try addPhrases(3, to: model)
        defaults.set(9.0, forKey: cooldown)
        ContextAnalysisSettings.setCloudAnalysisEnabled(true, in: defaults)
        try credentials.save(savedSession)
        return model
    }

    /// Ends the process as far as the files can tell: nothing keeps the store open and nothing else changes.
    private func closeApp(_ model: inout AccountModel?) async throws {
        weak var container = model?.session?.container
        await model?.session?.readingVocabulary.index.close()
        model = nil
        await ActivityStatisticsCache.shared.reset()
        await ProfileStoreReads.cancelAll()
        for _ in 0..<100 where container != nil { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertNil(container)
    }

    private func assertGuestIsWhole(_ model: AccountModel, line: UInt = #line) throws {
        XCTAssertTrue(model.profile.isGuest, line: line)
        XCTAssertEqual(ProfileStorage.currentID, "guest", line: line)
        XCTAssertNil(defaults.data(forKey: AccountModel.activeKey), line: line)
        XCTAssertEqual(try phrases(in: model), 2, line: line)
        XCTAssertEqual(defaults.double(forKey: cooldown), 6, "The guest's own setting", line: line)
        XCTAssertFalse(ContextAnalysisSettings.isCloudAnalysisEnabled(in: defaults), "Consent of the deleted account", line: line)
        XCTAssertFalse(FileManager.default.fileExists(atPath: ProfileStorage.Roots.system.applicationSupport(for: account.id).path), line: line)
        XCTAssertNil(defaults.stringArray(forKey: AccountModel.filesToDeleteKey), line: line)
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

@MainActor private final class ShownPhrases { var count = -1 }

/// Stays after its profile has closed, as the screens read by an accessibility client do.
private struct LeftScreen: View {
    weak var session: ProfileSession?
    let shown: ShownPhrases

    var body: some View {
        if let session { Phrases(shown: shown).modelContainer(session.screenContainer) }
    }

    private struct Phrases: View {
        @Query private var entries: [DictionaryEntry]
        let shown: ShownPhrases

        var body: some View {
            Text(verbatim: "\(entries.count)").onChange(of: entries.count, initial: true) { shown.count = entries.count }
        }
    }
}
