import Foundation
import OSLog

/// What the backend last said about the Premium of an account, kept on the device per profile: it decides which catalog
/// books of the library open, also without a connection. A guest has none, and neither has an operator.
struct PremiumSnapshot: Codable, Equatable, Sendable {
    var premium: Bool
    /// Unix seconds; absent without an active Premium.
    var premiumExpiresAt: Int?
    /// The catalog books the person keeps without Premium.
    var freeCatalogBooks: [String]
    /// The numbers of the plans as the backend last gave them: the texts about limits use them also without a connection.
    var limits: PlanLimits?
    /// Unix seconds of the answer, by the clock of this device.
    var checkedAt: Int
    /// The latest time this device has shown since the answer: a clock set back does not reopen books.
    var clock: Int

    init(premium: Bool, premiumExpiresAt: Int?, freeCatalogBooks: [String], limits: PlanLimits? = nil, checkedAt: Int, clock: Int) {
        self.premium = premium; self.premiumExpiresAt = premiumExpiresAt; self.freeCatalogBooks = freeCatalogBooks
        self.limits = limits; self.checkedAt = checkedAt; self.clock = clock
    }

    /// The answer of the backend at `time`. It is the newest truth, so the clock starts from it again: a device whose date
    /// was once far ahead by mistake is not held to that date for good.
    init(_ allowance: LibraryAllowance, at time: Int) {
        self.init(premium: allowance.premium, premiumExpiresAt: allowance.premiumExpiresAt,
                  freeCatalogBooks: allowance.freeCatalogBooks, limits: allowance.limits, checkedAt: time, clock: time)
    }
}

/// Whether a book of the library opens. Own books and videos always do; a catalog book that came with Premium opens
/// while Premium lasts, and for `grace` after the last end the app has heard of, because a renewal may not have reached it.
enum CatalogBookAccess: Equatable, Sendable {
    case open
    /// The backend said that Premium has ended.
    case premiumEnded
    /// Premium may have been renewed, but the app has not heard from the backend since the stored end and the grace.
    case needsCheck

    static let grace = 7 * 86_400

    /// `catalogID` is the catalog id of the book (`LearningItem.builtinLibraryID`), `now` is in Unix seconds.
    static func state(catalogID: String?, snapshot: PremiumSnapshot?, now: Int) -> Self {
        guard let catalogID, let snapshot, !snapshot.freeCatalogBooks.contains(catalogID) else { return .open }
        guard snapshot.premium else { return .premiumEnded }
        let time = max(now, snapshot.clock)
        return time <= (snapshot.premiumExpiresAt ?? snapshot.checkedAt) + grace ? .open : .needsCheck
    }

    /// What the Premium page says to a learner whose book stays closed.
    var limit: LibraryLimit? {
        switch self {
        case .open: nil
        case .premiumEnded: .premiumEnded
        case .needsCheck: .premiumCheckNeeded
        }
    }
}

/// Where the snapshots are kept. Each profile has its own; `save(nil, …)` removes it.
struct PremiumSnapshotStore: Sendable {
    var load: @Sendable (_ profile: String) -> PremiumSnapshot?
    var save: @Sendable (_ snapshot: PremiumSnapshot?, _ profile: String) -> Void

    /// A file in the profile's own directory (`ProfileStorage.Item.premium`).
    static func files(roots: ProfileStorage.Roots? = nil) -> Self {
        let logger = Logger(subsystem: "ForeignLanguageLearner", category: "Premium")
        @Sendable func url(_ profile: String) -> URL { ProfileStorage.url(.premium, profile: profile, roots: roots ?? .system) }
        return Self(load: { profile in
            guard let data = try? Data(contentsOf: url(profile)) else { return nil }
            return try? JSONDecoder().decode(PremiumSnapshot.self, from: data)
        }, save: { snapshot, profile in
            let file = url(profile)
            do {
                guard let snapshot else {
                    if FileManager.default.fileExists(atPath: file.path) { try FileManager.default.removeItem(at: file) }
                    return
                }
                try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
                try JSONEncoder().encode(snapshot).write(to: file, options: .atomic)
            } catch {
                logger.error("The Premium snapshot was not saved: \(String(reflecting: error), privacy: .public)")
            }
        })
    }

    /// Nothing reaches the disk: tests and the DEBUG fixture.
    static func memory() -> Self {
        let values = OSAllocatedUnfairLock<[String: PremiumSnapshot]>(initialState: [:])
        return Self(load: { profile in values.withLock { $0[profile] } },
                    save: { snapshot, profile in values.withLock { $0[profile] = snapshot } })
    }
}
