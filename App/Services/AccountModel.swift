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

    private(set) var profile: AccountProfile
    private(set) var session: ProfileSession?
    private(set) var busy = false
    private(set) var openError: String?
    /// A new account waiting for the learner's decision about guest data.
    private(set) var transferOffer: AccountProfile?
    var message: String?

    private let defaults: UserDefaults
    private let inMemory: Bool
    private static let logger = Logger(subsystem: "ForeignLanguageLearner", category: "Login")
    private let flow = CognitoLoginFlow()
    private let cloud: AccountSession

    init(defaults: UserDefaults = .standard, inMemory: Bool = ProcessInfo.processInfo.arguments.contains("--uitesting"),
         cloud: AccountSession = .shared) {
        var inMemory = inMemory
        #if DEBUG
        if AccountUIFixture.enabled {
            // A real on-disk store under a throwaway root, so sign-in and guest transfer move real files.
            AccountUIFixture.prepare(defaults: defaults)
            inMemory = false
        }
        #endif
        self.defaults = defaults; self.inMemory = inMemory; self.cloud = cloud
        let saved = defaults.data(forKey: Self.activeKey).flatMap { try? JSONDecoder().decode(AccountProfile.self, from: $0) }
        profile = inMemory ? .guest : saved ?? .guest
        ProfileStorage.currentID = profile.id
        open()
    }

    private func open() {
        do { session = try ProfileSession(profileID: profile.id, inMemory: inMemory); openError = nil }
        catch { session = nil; openError = error.localizedDescription }
    }

    func signIn() async {
        #if DEBUG
        if AccountUIFixture.enabled { await signIn(identity: AccountUIFixture.identity); return }
        #endif
        guard !busy else { return }
        guard CatalogModel.shared.downloading.isEmpty else {
            message = AppLanguage.text("Wait for catalog downloads to finish before changing the account."); return
        }
        busy = true; message = nil; defer { busy = false }
        do {
            let result = try await flow.signIn(cloud.login)
            await open(identity: try await cloud.signIn(code: result.code, verifier: result.verifier))
        } catch is CancellationError {
        } catch {
            Self.logger.error("Sign-in failed: \(String(reflecting: error), privacy: .public)")
            message = error.localizedDescription
        }
    }

    #if DEBUG
    private func signIn(identity: GoogleIdentity) async {
        guard !busy else { return }
        busy = true; message = nil; defer { busy = false }
        await open(identity: identity)
    }
    #endif

    /// Opens the account for a verified identity, first offering the one-time guest transfer when it applies.
    private func open(identity: GoogleIdentity) async {
        let target = AccountProfile.google(subject: identity.subject, email: identity.email, name: identity.name)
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

    /// True while a member of the `operator` group is signed in: only then does the app call the full catalog.
    func hasOperatorAccess() async -> Bool {
        guard !profile.isGuest else { return false }
        return (try? await cloud.isOperator()) == true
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

    private func switchProfile(to target: AccountProfile, moveGuest: Bool) async {
        CatalogModel.shared.suspendAutomaticDownloads()
        let previous = profile
        // Tear down the UI and release the old store before touching its files.
        session = nil
        await Task.yield(); try? await Task.sleep(for: .milliseconds(300))
        await ActivityStatisticsCache.shared.reset()
        do {
            if moveGuest {
                // Standard defaults already hold the guest's values; they become the account's.
                try ProfileStorage.moveGuest(to: target.id)
                defaults.set(true, forKey: Self.guestTransferredKey)
            } else {
                try ProfileDefaults.capture(from: defaults, to: ProfileStorage.url(.defaults, profile: previous.id))
                try ProfileDefaults.restore(into: defaults, from: ProfileStorage.url(.defaults, profile: target.id))
            }
            profile = target
            save(target)
        } catch {
            // Stay on the previous profile with its own values.
            if !moveGuest { try? ProfileDefaults.restore(into: defaults, from: ProfileStorage.url(.defaults, profile: previous.id)) }
            message = error.localizedDescription
        }
        ProfileStorage.currentID = profile.id
        open()
    }

    private func save(_ value: AccountProfile) {
        if value.isGuest { defaults.removeObject(forKey: Self.activeKey) }
        else { defaults.set(try? JSONEncoder().encode(value), forKey: Self.activeKey) }
    }
}

#if DEBUG
enum AccountUIFixture {
    static var enabled: Bool { ProcessInfo.processInfo.arguments.contains("--account-fixture") }
    static let identity = GoogleIdentity(subject: "ui-fixture", email: "fixture@example.com", name: "Fixture")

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
