import Foundation
import OSLog
import Observation
import SwiftData

/// Everything opened for one profile. Dropping the session releases the profile's SwiftData store and vocabulary index.
@MainActor @Observable
final class ProfileSession {
    static let schema: [any PersistentModel.Type] = [LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self,
        ReadVocabularyBatch.self, UserActivityEvent.self, SentenceTranslation.self, BookSentenceTranslation.self,
        SelectionAnswer.self, SentenceAnswer.self, ListeningAnswer.self]
    let profileID: String
    let container: ModelContainer
    let readingVocabulary: ReadingVocabularyStore
    let translationCoordinator = DictionaryTranslationCoordinator()
    /// What the screens read: the profile's store, and an empty one once the profile closes (`releaseScreens`).
    private(set) var screenContainer: ModelContainer
    private static let empty = try? ModelContainer(for: Schema(schema), configurations: ModelConfiguration(isStoredInMemoryOnly: true))

    init(profileID: String, inMemory: Bool) throws {
        self.profileID = profileID
        let store = ProfileStorage.url(.store, profile: profileID)
        let configuration: ModelConfiguration
        if inMemory { configuration = ModelConfiguration(isStoredInMemoryOnly: true) }
        else {
            try FileManager.default.createDirectory(at: store.deletingLastPathComponent(), withIntermediateDirectories: true)
            configuration = ModelConfiguration(url: store)
        }
        container = try ModelContainer(for: Schema(Self.schema), configurations: configuration)
        screenContainer = container
        readingVocabulary = ReadingVocabularyStore(indexURL: inMemory ? nil : ProfileStorage.url(.vocabularyIndex, profile: profileID)
            .appending(path: "index-v1.sqlite"))
    }

    /// Points the queries of the screens to an empty store that is never closed. Screens read by an accessibility client may stay in
    /// memory long after they are gone, and their queries answer every save of any store: one whose own store is closed stops the
    /// app at the first save of the next profile.
    func releaseScreens() async {
        guard let empty = Self.empty else { return }
        screenContainer = empty
        await Self.screensUpdate()
    }

    /// SwiftUI hands a store over, removes screens and cancels their tasks in its next update.
    static func screensUpdate() async { try? await Task.sleep(for: .milliseconds(50)) }

    /// Guest data worth offering to move: anything the learner created or read.
    func hasLearningData() -> Bool {
        let context = ModelContext(container)
        return ((try? context.fetchCount(FetchDescriptor<LearningItem>())) ?? 0) > 0
            || ((try? context.fetchCount(FetchDescriptor<DictionaryEntry>())) ?? 0) > 0
            || ((try? context.fetchCount(FetchDescriptor<ReadVocabularyWord>())) ?? 0) > 0
            || ((try? context.fetchCount(FetchDescriptor<UserActivityEvent>())) ?? 0) > 0
    }
}

/// Device-level account state: which profile is active and the one-time guest transfer.
@MainActor @Observable
final class AccountModel {
    static let shared = AccountModel()
    nonisolated static let activeKey = "account.active-profile.v1"
    nonisolated static let guestTransferredKey = "account.guest-transferred.v1"
    /// Accounts deleted on the server whose files are still on this device. The next launch removes them.
    nonisolated static let filesToDeleteKey = "account.files-to-delete.v1"

    private(set) var profile: AccountProfile
    private(set) var session: ProfileSession?
    private(set) var busy = false
    private(set) var openError: String?
    /// A new account waiting for the learner's decision about guest data.
    private(set) var transferOffer: AccountProfile?
    var message: String?

    private let defaults: UserDefaults
    private let inMemory: Bool
    private let releaseTimeout: Duration
    private static let logger = Logger(subsystem: "ForeignLanguageLearner", category: "Login")
    private let flow = CognitoLoginFlow()
    private let cloud: AccountSession

    init(defaults: UserDefaults = .standard, inMemory: Bool = LaunchArguments.contains("--uitesting"),
         cloud: AccountSession = .shared, releaseTimeout: Duration = .seconds(5)) {
        var inMemory = inMemory
        #if DEBUG
        if AccountUIFixture.enabled {
            // A real on-disk store under a throwaway root, so sign-in and guest transfer move real files.
            AccountUIFixture.prepare(defaults: defaults)
            inMemory = false
        }
        #endif
        self.defaults = defaults; self.inMemory = inMemory; self.cloud = cloud
        self.releaseTimeout = releaseTimeout
        let saved = defaults.data(forKey: Self.activeKey).flatMap { try? JSONDecoder().decode(AccountProfile.self, from: $0) }
        profile = inMemory ? .guest : saved ?? .guest
        ProfileStorage.currentID = profile.id
        if !inMemory { finishDeletions() }
        open()
    }

    /// Ends the account deletions that the last launch could not: no store of a deleted account can be open before the first session.
    private func finishDeletions() {
        if filesToDelete.contains(profile.id) {
            // The app was closed on the way to the guest, or could not open it. The standard defaults may still hold the account's
            // values, the consent among them.
            do { try ProfileDefaults.restore(into: defaults, from: ProfileStorage.url(.defaults, profile: AccountProfile.guest.id)) }
            catch { Self.logger.error("The guest's settings are unreadable: \(String(reflecting: error), privacy: .public)") }
            activate(.guest)
            ProfileStorage.currentID = profile.id
        }
        for id in filesToDelete where (try? Self.deleteFiles(of: id)) != nil { filesToDelete.remove(id) }
    }

    private var filesToDelete: Set<String> {
        get { Set(defaults.stringArray(forKey: Self.filesToDeleteKey) ?? []) }
        set {
            if newValue.isEmpty { defaults.removeObject(forKey: Self.filesToDeleteKey) }
            else { defaults.set(newValue.sorted(), forKey: Self.filesToDeleteKey) }
        }
    }

    private static func deleteFiles(of id: String) throws {
        try ProfileStorage.delete(id)
        let drafts = CloudAlignmentFiles.drafts(profile: id)
        if FileManager.default.fileExists(atPath: drafts.path) { try FileManager.default.removeItem(at: drafts) }
    }

    private func open() {
        do { session = try ProfileSession(profileID: profile.id, inMemory: inMemory); openError = nil }
        catch { session = nil; openError = error.interfaceText }
    }

    /// A book on its way from the catalog and files on their way to the synchronization belong to the open account, so it stays open
    /// until they arrive; the message says so.
    private func filesAreStill() -> Bool {
        guard !CatalogModel.shared.downloads.isEmpty || CloudAlignmentModel.isWorking else { return true }
        message = AppLanguage.text("Wait for the files to finish loading before changing the account.")
        return false
    }

    func signIn(with provider: SignInProvider) async {
        guard !busy, filesAreStill() else { return }
        #if DEBUG
        if AccountUIFixture.enabled {
            await signIn(identity: AccountUIFixture.identity(provider))
            AccountUIFixture.signIns += 1
            return
        }
        #endif
        busy = true; message = nil; defer { busy = false }
        do {
            let result = try await flow.signIn(cloud.login(provider))
            await open(identity: try await cloud.signIn(code: result.code, verifier: result.verifier))
        } catch is CancellationError {
        } catch {
            Self.logger.error("Sign-in failed: \(String(reflecting: error), privacy: .public)")
            message = error.interfaceText
        }
    }

    #if DEBUG
    private func signIn(identity: AccountIdentity) async {
        guard !busy else { return }
        busy = true; message = nil; defer { busy = false }
        await open(identity: identity)
    }
    #endif

    #if DEBUG
    /// Signs the synthetic test user in with the session `live-test ios` left in the container. The guest's data stays with the guest,
    /// and cloud analysis is switched on: the test user is no person whose consent is needed.
    func openLiveTestSession() async {
        guard LiveTestSession.requested, !busy else { return }
        busy = true; message = nil; defer { busy = false }
        do {
            guard let test = try LiveTestSession.take() else { return }
            try await cloud.adopt(accessToken: test.accessToken, refreshToken: test.refreshToken, expiresAt: test.expiresAt,
                                  identity: LiveTestSession.identity)
            let target = AccountProfile.account(.google, subject: LiveTestSession.identity.subject, email: nil, name: LiveTestSession.identity.name)
            if target.id != profile.id { await switchProfile(to: target, moveGuest: false) }
            guard profile.id == target.id else { return }
            ContextAnalysisSettings.setCloudAnalysisEnabled(true, in: defaults)
            Self.logger.info("Live test session opened")
        } catch {
            Self.logger.error("Live test session failed: \(String(reflecting: error), privacy: .public)")
            message = error.interfaceText
        }
    }
    #endif

    /// Opens the account for a verified identity, first offering the one-time guest transfer when it applies.
    func open(identity: AccountIdentity) async {
        let target = AccountProfile.account(identity.provider, subject: identity.subject, email: identity.email, name: identity.name)
        if target.id == profile.id { save(target); profile = target; return }
        if profile.isGuest, !defaults.bool(forKey: Self.guestTransferredKey), ProfileStorage.isEmpty(target.id),
           session?.hasLearningData() == true {
            transferOffer = target
            return
        }
        await switchProfile(to: target, moveGuest: false)
    }

    /// Answers the transfer offer for `target`: `true` moves guest data into it, `false` keeps it with the guest.
    /// The target is passed in because dismissing the dialog clears `transferOffer` before the action's task runs.
    func resolveTransfer(_ target: AccountProfile, move: Bool) async {
        guard !busy, !target.isGuest, profile.isGuest else { return }
        transferOffer = nil
        busy = true; defer { busy = false }
        await switchProfile(to: target, moveGuest: move)
    }

    func cancelTransfer() { transferOffer = nil }

    /// Cancelling the sign-in at the transfer question keeps the guest on screen, so the new account's cloud session ends.
    func cancelSignIn() async {
        transferOffer = nil
        guard profile.isGuest else { return }
        do { try await cloud.signOut() } catch { message = error.interfaceText }
    }

    /// True while an account with a live cloud session is open: guests get the free shelf only.
    func hasCatalogAccess() async -> Bool {
        guard !profile.isGuest else { return false }
        return await hasCloudSession()
    }

    /// False when the account is signed in locally but its cloud session ended (revoked or older than the refresh token).
    func hasCloudSession() async -> Bool {
        if profile.isGuest { return true }
        #if DEBUG
        if AccountUIFixture.sessionIsOpen { return true }
        #endif
        return ((try? await cloud.credentialsSnapshot()) ?? nil) != nil
    }

    func signOut() async {
        guard !busy, !profile.isGuest, filesAreStill() else { return }
        busy = true; message = nil; defer { busy = false }
        // The session is cleared even when revocation fails, so the profile switches to the guest either way.
        do { try await cloud.signOut() } catch { message = error.interfaceText }
        await switchProfile(to: .guest, moveGuest: false)
    }

    /// Members of the `operator` group cannot delete their account in the app; the backend refuses it too.
    func isOperator() async -> Bool {
        profile.isGuest ? false : ((try? await cloud.isOperator()) ?? false)
    }

    /// Deletes the account on the server, then everything it kept on this device, and opens the guest. Nothing changes on this
    /// device until the server has confirmed.
    func deleteAccount() async {
        guard !busy, !profile.isGuest, filesAreStill() else { return }
        busy = true; message = nil; defer { busy = false }
        let deleted = profile.id, provider = profile.provider
        weak var container = session?.container
        do {
            #if DEBUG
            if !AccountUIFixture.enabled { try await cloud.deleteAccount() }
            #else
            try await cloud.deleteAccount()
            #endif
        } catch {
            Self.logger.error("Account deletion failed: \(String(reflecting: error), privacy: .public)")
            message = error.interfaceText
            return
        }
        // Whatever happens from here on, the next launch opens the guest and deletes the files. The cloud session has already ended.
        filesToDelete.insert(deleted)
        await switchProfile(to: .guest, moveGuest: false)
        do {
            guard profile.isGuest, container == nil else { throw ProfileStorageError.storeInUse }
            try Self.deleteFiles(of: deleted)
            filesToDelete.remove(deleted)
        } catch {
            Self.logger.error("Files of a deleted account stay: \(String(reflecting: error), privacy: .public)")
            message = AppLanguage.text("The account is deleted. Its data on this device will be removed the next time the app starts.")
        }
        // Cognito keeps no Apple token that could revoke the link, so Apple's TN3194 asks to direct the person to do it.
        if provider == .apple, message == nil {
            message = AppLanguage.text("The account is deleted. To also stop using your Apple Account with this app, open iOS Settings → your name → Sign in with Apple, choose this app and tap Stop Using.")
        }
    }

    private func switchProfile(to target: AccountProfile, moveGuest: Bool) async {
        CatalogModel.shared.suspendAutomaticDownloads()
        // The Premium page belongs to the profile that is leaving; the screens of the new one would open it again.
        CatalogModel.shared.limit = nil
        let previous = profile
        let released = await closeSession()
        var captured = false
        do {
            if moveGuest {
                guard released else { throw ProfileStorageError.storeInUse }
                // Standard defaults already hold the guest's values; they become the account's, except the consent.
                try ProfileStorage.moveGuest(to: target.id)
                ContextAnalysisSettings.forgetGuestConsent(in: defaults)
                defaults.set(true, forKey: Self.guestTransferredKey)
            } else {
                try ProfileDefaults.capture(from: defaults, to: ProfileStorage.url(.defaults, profile: previous.id))
                captured = true
                try ProfileDefaults.restore(into: defaults, from: ProfileStorage.url(.defaults, profile: target.id))
            }
            activate(target)
        } catch {
            // Stay on the previous profile with its own values.
            if captured { try? ProfileDefaults.restore(into: defaults, from: ProfileStorage.url(.defaults, profile: previous.id)) }
            message = error.interfaceText
        }
        ProfileStorage.currentID = profile.id
        open()
        // The target did not open, so a cloud session begun for it must not serve the profile on screen.
        if profile.id != target.id { try? await cloud.signOut() }
    }

    /// Takes the profile's screens away, ends its background reads and waits until nothing keeps its store open.
    /// Returns false when something still does after `releaseTimeout`: the store's files must not be moved or deleted then.
    private func closeSession() async -> Bool {
        weak var container = session?.container
        session?.translationCoordinator.close()
        let vocabulary = session?.readingVocabulary
        await ProfileStoreReads.cancelAll()
        await session?.releaseScreens()
        // A task of a screen may still read the store until it is cancelled together with the screen.
        var open = session?.container
        session = nil
        await ProfileSession.screensUpdate()
        withExtendedLifetime(open) {}
        open = nil
        await vocabulary?.close()
        // The time is for what cannot be ended here: a read ends as soon as it notices.
        await ProfileStoreReads.cancelAll()
        let clock = ContinuousClock(), deadline = clock.now + releaseTimeout
        while true {
            await ActivityStatisticsCache.shared.reset()
            await ProfileStoreReads.cancelAll()
            if container == nil { return true }
            guard clock.now < deadline else {
                Self.logger.error("The store of the closed profile stays open")
                return false
            }
            try? await Task.sleep(for: .milliseconds(20))
        }
    }

    /// Makes `target` the profile of this and the next launch. Its saved values go only now that the standard defaults hold them for
    /// good: an app closed any earlier reads them again.
    private func activate(_ target: AccountProfile) {
        profile = target
        save(target)
        try? FileManager.default.removeItem(at: ProfileStorage.url(.defaults, profile: target.id))
    }

    private func save(_ value: AccountProfile) {
        // Whoever signs in to a deleted account again keeps what is there.
        filesToDelete.remove(value.id)
        if value.isGuest { defaults.removeObject(forKey: Self.activeKey) }
        else { defaults.set(try? JSONEncoder().encode(value), forKey: Self.activeKey) }
    }
}

#if DEBUG
enum AccountUIFixture {
    static var enabled: Bool { ProcessInfo.processInfo.arguments.contains("--account-fixture") }
    /// The fixture has no tokens, so its account looks like one whose session has ended. `--cloud-session-fixture` gives it a session.
    static var sessionIsOpen: Bool { enabled && ProcessInfo.processInfo.arguments.contains("--cloud-session-fixture") }
    @MainActor static var signIns = 0
    static func identity(_ provider: SignInProvider) -> AccountIdentity {
        AccountIdentity(provider: provider, subject: "ui-fixture", email: "fixture@example.com", name: "Fixture")
    }

    static func prepare(defaults: UserDefaults) {
        let base = FileManager.default.temporaryDirectory.appending(path: "AccountUIFixture", directoryHint: .isDirectory)
        try? FileManager.default.removeItem(at: base)
        let roots = ProfileStorage.Roots(applicationSupport: base.appending(path: "Support"), caches: base.appending(path: "Caches"))
        try? FileManager.default.createDirectory(at: roots.applicationSupport, withIntermediateDirectories: true)
        ProfileStorage.useFixtureRoots(roots)
        defaults.removeObject(forKey: AccountModel.activeKey)
        defaults.removeObject(forKey: AccountModel.guestTransferredKey)
        defaults.dictionaryRepresentation().keys.filter(ProfileDefaults.isScoped).forEach(defaults.removeObject(forKey:))
    }
}
#endif
