import Foundation
import OSLog
import Observation
import SwiftData

/// Everything opened for one profile. Dropping the session releases the profile's SwiftData store and vocabulary index.
@MainActor
final class ProfileSession {
    static let schema: [any PersistentModel.Type] = [LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self,
        ReadVocabularyBatch.self, UserActivityEvent.self, SentenceTranslation.self, BookSentenceTranslation.self]
    let profileID: String
    let container: ModelContainer
    let readingVocabulary: ReadingVocabularyStore
    let translationCoordinator = DictionaryTranslationCoordinator()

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
        readingVocabulary = ReadingVocabularyStore(indexURL: inMemory ? nil : ProfileStorage.url(.vocabularyIndex, profile: profileID)
            .appending(path: "index-v1.sqlite"))
    }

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
        // No store of a deleted account can be open before the first session.
        for id in filesToDelete where (try? Self.deleteFiles(of: id)) != nil { filesToDelete.remove(id) }
        open()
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
        catch { session = nil; openError = error.localizedDescription }
    }

    func signIn(with provider: SignInProvider) async {
        #if DEBUG
        if AccountUIFixture.enabled { await signIn(identity: AccountUIFixture.identity(provider)); return }
        #endif
        guard !busy else { return }
        guard CatalogModel.shared.downloading.isEmpty else {
            message = AppLanguage.text("Wait for catalog downloads to finish before changing the account."); return
        }
        busy = true; message = nil; defer { busy = false }
        do {
            let result = try await flow.signIn(cloud.login(provider))
            await open(identity: try await cloud.signIn(code: result.code, verifier: result.verifier))
        } catch is CancellationError {
        } catch {
            Self.logger.error("Sign-in failed: \(String(reflecting: error), privacy: .public)")
            message = error.localizedDescription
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
            message = error.localizedDescription
        }
    }
    #endif

    /// Opens the account for a verified identity, first offering the one-time guest transfer when it applies.
    private func open(identity: AccountIdentity) async {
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
        do { try await cloud.signOut() } catch { message = error.localizedDescription }
    }

    /// True while an account with a live cloud session is open: guests get the free shelf only.
    func hasCatalogAccess() async -> Bool {
        guard !profile.isGuest else { return false }
        return await hasCloudSession()
    }

    /// False when the account is signed in locally but its cloud session ended (revoked or older than the refresh token).
    func hasCloudSession() async -> Bool {
        if profile.isGuest { return true }
        return ((try? await cloud.credentialsSnapshot()) ?? nil) != nil
    }

    func signOut() async {
        guard !busy, !profile.isGuest else { return }
        guard CatalogModel.shared.downloading.isEmpty else {
            message = AppLanguage.text("Wait for catalog downloads to finish before changing the account."); return
        }
        busy = true; message = nil; defer { busy = false }
        // The session is cleared even when revocation fails, so the profile switches to the guest either way.
        do { try await cloud.signOut() } catch { message = error.localizedDescription }
        await switchProfile(to: .guest, moveGuest: false)
    }

    /// Members of the `operator` group cannot delete their account in the app; the backend refuses it too.
    func isOperator() async -> Bool {
        profile.isGuest ? false : ((try? await cloud.isOperator()) ?? false)
    }

    /// Deletes the account on the server, then everything it kept on this device, and opens the guest. Nothing changes on this
    /// device until the server has confirmed.
    func deleteAccount() async {
        guard !busy, !profile.isGuest else { return }
        guard CatalogModel.shared.downloading.isEmpty else {
            message = AppLanguage.text("Wait for catalog downloads to finish before changing the account."); return
        }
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
            message = error.localizedDescription
            return
        }
        await switchProfile(to: .guest, moveGuest: false)
        guard profile.isGuest else { return }
        do {
            guard container == nil else { throw ProfileStorageError.storeInUse }
            try Self.deleteFiles(of: deleted)
        } catch {
            Self.logger.error("Files of a deleted account stay: \(String(reflecting: error), privacy: .public)")
            filesToDelete.insert(deleted)
            message = AppLanguage.text("The account is deleted. Its data on this device will be removed the next time the app starts.")
        }
        // Cognito keeps no Apple token that could revoke the link, so Apple's TN3194 asks to direct the person to do it.
        if provider == .apple, message == nil {
            message = AppLanguage.text("The account is deleted. To also stop using your Apple Account with this app, open iOS Settings → your name → Sign in with Apple, choose this app and tap Stop Using.")
        }
    }

    private func switchProfile(to target: AccountProfile, moveGuest: Bool) async {
        CatalogModel.shared.suspendAutomaticDownloads()
        let previous = profile
        let released = await closeSession()
        do {
            if moveGuest {
                guard released else { throw ProfileStorageError.storeInUse }
                // Standard defaults already hold the guest's values; they become the account's, except the consent.
                try ProfileStorage.moveGuest(to: target.id)
                ContextAnalysisSettings.forgetGuestConsent(in: defaults)
                defaults.set(true, forKey: Self.guestTransferredKey)
            } else {
                try ProfileDefaults.capture(from: defaults, to: ProfileStorage.url(.defaults, profile: previous.id))
                try ProfileDefaults.restore(into: defaults, from: ProfileStorage.url(.defaults, profile: target.id))
            }
            profile = target
            save(target)
            // Whoever signs in to a deleted account again keeps what is there.
            filesToDelete.remove(target.id)
        } catch {
            // Stay on the previous profile with its own values.
            if !moveGuest { try? ProfileDefaults.restore(into: defaults, from: ProfileStorage.url(.defaults, profile: previous.id)) }
            message = error.localizedDescription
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
        let vocabulary = session?.readingVocabulary.index
        session = nil
        await vocabulary?.close()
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

    private func save(_ value: AccountProfile) {
        if value.isGuest { defaults.removeObject(forKey: Self.activeKey) }
        else { defaults.set(try? JSONEncoder().encode(value), forKey: Self.activeKey) }
    }
}

#if DEBUG
enum AccountUIFixture {
    static var enabled: Bool { ProcessInfo.processInfo.arguments.contains("--account-fixture") }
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
