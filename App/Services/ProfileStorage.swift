import CryptoKit
import Foundation
import os

/// The external account a learner signs in with, through the Cognito pool's hosted login.
enum SignInProvider: String, Codable, Sendable, CaseIterable {
    case google, apple
    /// The provider's name in the pool: `identity_provider` of the login and `providerName` in the ID token.
    var cognitoName: String { self == .google ? "Google" : "SignInWithApple" }
    var title: String { self == .google ? "Google" : "Apple" }
}

/// Who owns the learning data currently on screen: the device guest or a signed-in account.
struct AccountProfile: Codable, Sendable, Equatable, Identifiable {
    let id: String
    /// `nil` for the guest.
    let provider: SignInProvider?
    var email: String? = nil
    var name: String? = nil

    static let guest = AccountProfile(id: "guest", provider: nil)
    var isGuest: Bool { provider == nil }

    /// The directory name never contains the raw provider subject.
    static func account(_ provider: SignInProvider, subject: String, email: String?, name: String?) -> Self {
        let digest = SHA256.hash(data: Data("\(provider.rawValue)|\(subject)".utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
        return .init(id: "\(provider.rawValue)-\(digest)", provider: provider, email: email, name: name)
    }
}

/// Locations of per-profile learning data. Guest data keeps the original Application Support / Caches layout;
/// each account lives in `Profiles/<id>/` under both roots. Device-level data (diagnostics, operator library and
/// cloud alignment jobs, reader appearance) stays outside every profile.
enum ProfileStorage {
    /// Profile-owned entries under the profile's Application Support root.
    enum Item: String, CaseIterable, Sendable {
        case store = "default.store", storeSHM = "default.store-shm", storeWAL = "default.store-wal"
        case library = "Library", resourceJournals = "ResourceJournals", importStaging = "ImportStaging"
        case importJournals = "ImportJournals", libraryTrash = "LibraryTrash", deleteJournals = "DeleteJournals"
        case defaults = "ProfileDefaults.plist"
        /// What the backend last said about the account's Premium (`PremiumSnapshot`). Written only while the account is open, so
        /// a profile that has it has a store too; the guest has none.
        case premium = "PremiumSnapshot.json"
        /// Disposable projection rebuilt from the store; deleted instead of moved.
        case vocabularyIndex = "VocabularyIndex"
        var isDerived: Bool { self == .vocabularyIndex }
        var isFile: Bool { self == .defaults || self == .premium || rawValue.hasPrefix("default.store") }
    }
    /// Profile-owned derived caches under the profile's Caches root; always deleted, never moved.
    enum CacheItem: String, CaseIterable, Sendable {
        case activity = "Activity", vocabularyPositions = "VocabularyPositions-v1"
    }

    struct Roots: Sendable, Equatable {
        let applicationSupport: URL
        let caches: URL
        static var system: Self {
            ProfileStorage.fixtureRoots.withLock { $0 } ?? .init(applicationSupport: .applicationSupportDirectory, caches: .cachesDirectory)
        }
        func applicationSupport(for id: String) -> URL {
            id == AccountProfile.guest.id ? applicationSupport : applicationSupport.appending(path: "Profiles/\(id)", directoryHint: .isDirectory)
        }
        func caches(for id: String) -> URL {
            id == AccountProfile.guest.id ? caches : caches.appending(path: "Profiles/\(id)", directoryHint: .isDirectory)
        }
    }

    private static let active = OSAllocatedUnfairLock(initialState: AccountProfile.guest.id)
    /// Tests only: profile data on disk under a throwaway root instead of the app's real directories.
    fileprivate static let fixtureRoots = OSAllocatedUnfairLock<Roots?>(initialState: nil)
    static func useFixtureRoots(_ roots: Roots?) { fixtureRoots.withLock { $0 = roots } }
    static var currentID: String {
        get { active.withLock { $0 } }
        set { active.withLock { $0 = newValue } }
    }

    static func url(_ item: Item, profile: String = currentID, roots: Roots = .system) -> URL {
        roots.applicationSupport(for: profile).appending(path: item.rawValue, directoryHint: item.isFile ? .notDirectory : .isDirectory)
    }
    static func url(_ item: CacheItem, profile: String = currentID, roots: Roots = .system) -> URL {
        roots.caches(for: profile).appending(path: item.rawValue, directoryHint: .isDirectory)
    }

    /// True when the profile has never stored learning data on this device.
    static func isEmpty(_ profile: String, roots: Roots = .system) -> Bool {
        let manager = FileManager.default
        return !Item.allCases.contains { !$0.isDerived && manager.fileExists(atPath: url($0, profile: profile, roots: roots).path) }
    }

    /// Moves every guest-owned entry into an empty account profile and drops guest projections and caches.
    /// The SwiftData container for the guest store must already be released.
    static func moveGuest(to profile: String, roots: Roots = .system) throws {
        precondition(profile != AccountProfile.guest.id)
        guard isEmpty(profile, roots: roots) else { throw ProfileStorageError.targetNotEmpty }
        let manager = FileManager.default
        try manager.createDirectory(at: roots.applicationSupport(for: profile), withIntermediateDirectories: true)
        var moved: [Item] = []
        do {
            for item in Item.allCases where !item.isDerived {
                let source = url(item, profile: AccountProfile.guest.id, roots: roots)
                guard manager.fileExists(atPath: source.path) else { continue }
                try manager.moveItem(at: source, to: url(item, profile: profile, roots: roots))
                moved.append(item)
            }
        } catch {
            // All or nothing: put back what already moved so the guest keeps a consistent store and library.
            for item in moved.reversed() {
                try? manager.moveItem(at: url(item, profile: profile, roots: roots), to: url(item, profile: AccountProfile.guest.id, roots: roots))
            }
            throw error
        }
        for item in Item.allCases where item.isDerived {
            let source = url(item, profile: AccountProfile.guest.id, roots: roots)
            if manager.fileExists(atPath: source.path) { try? manager.removeItem(at: source) }
        }
        try? removeCaches(of: AccountProfile.guest.id, roots: roots)
    }

    /// Removes everything an account kept on this device. Its SwiftData container must already be released.
    static func delete(_ profile: String, roots: Roots = .system) throws {
        precondition(profile != AccountProfile.guest.id)
        for root in [roots.applicationSupport(for: profile), roots.caches(for: profile)]
        where FileManager.default.fileExists(atPath: root.path) {
            try FileManager.default.removeItem(at: root)
        }
    }

    static func removeCaches(of profile: String, roots: Roots = .system) throws {
        for item in CacheItem.allCases {
            let cache = url(item, profile: profile, roots: roots)
            if FileManager.default.fileExists(atPath: cache.path) { try FileManager.default.removeItem(at: cache) }
        }
    }
}

enum ProfileStorageError: Error, LocalizedError, Equatable {
    case targetNotEmpty
    /// Something still keeps the profile's store open, so its files must stay where they are.
    case storeInUse
    var errorDescription: String? {
        switch self {
        case .targetNotEmpty: AppLanguage.text("This account already has data on this device. Guest data was not moved.")
        case .storeInUse: AppLanguage.text("The library is still in use. Guest data was not moved. Please try again.")
        }
    }
}

/// UserDefaults values that belong to a profile. The standard defaults always hold the active profile's values;
/// inactive profiles keep theirs in `ProfileDefaults.plist` inside their own root.
enum ProfileDefaults {
    static let prefixes = ["source-language.", "learning.", "onboarding.", "contextAnalysis."]
    static func isScoped(_ key: String) -> Bool { prefixes.contains { key.hasPrefix($0) } }

    /// Saves the active profile's scoped values to `file` and removes them from `defaults`.
    static func capture(from defaults: UserDefaults, to file: URL) throws {
        let values = defaults.dictionaryRepresentation().filter { isScoped($0.key) }
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try PropertyListSerialization.data(fromPropertyList: values, format: .binary, options: 0).write(to: file, options: .atomic)
        values.keys.forEach(defaults.removeObject(forKey:))
    }

    /// Loads a profile's saved values into `defaults`; a profile without a file starts from defaults. The file stays until the
    /// profile is recorded as the active one (`AccountModel`).
    static func restore(into defaults: UserDefaults, from file: URL) throws {
        defaults.dictionaryRepresentation().keys.filter(isScoped).forEach(defaults.removeObject(forKey:))
        guard FileManager.default.fileExists(atPath: file.path) else { return }
        let data = try Data(contentsOf: file)
        guard let values = try PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any] else { return }
        for (key, value) in values where isScoped(key) { defaults.set(value, forKey: key) }
    }
}
