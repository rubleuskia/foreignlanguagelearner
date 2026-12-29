import Foundation

/// What the signed-in account may use, as `GET /v1/me` reports it. The catalog, except for a few chosen books, and own books
/// come with Premium. Contextual translations are counted for the person's whole life, with Premium for a calendar month.
struct LibraryAllowance: Decodable, Sendable, Equatable {
    struct Shelf: Decodable, Sendable, Equatable { let limit: Int; let used: Int; let remaining: Int }
    let premium: Bool
    let premiumExpiresAt: Int?
    /// The catalog books free for everyone. Always in the answer; the default only spares the stubs.
    var freeCatalogBooks: [String] = []
    /// Contextual translations, word explanations and questions together.
    var modelRequests: Shelf? = nil
    /// Absent while Premium is not on sale.
    var purchases: Offer? = nil

    struct Offer: Decodable, Sendable, Equatable {
        /// Attached to a purchase, so the backend knows whose it is.
        let appAccountToken: UUID
        let products: [String]
        enum CodingKeys: String, CodingKey { case appAccountToken = "app_account_token", products }
    }
    enum CodingKeys: String, CodingKey {
        case premium, premiumExpiresAt = "premium_expires_at", freeCatalogBooks = "free_catalog_books", modelRequests = "model_requests", purchases
    }
}

/// Why a book cannot be added or opened. The limits screen explains each case and offers the next step.
enum LibraryLimit: String, Error, LocalizedError, Identifiable, Sendable {
    case catalogBook, personalBooks, premiumRequired, alignmentHours, modelRequests
    /// A catalog book of the library that came with Premium: Premium has ended, or the app could not ask about it for too long.
    case premiumEnded, premiumCheckNeeded
    var id: Self { self }
    init?(code: String) {
        switch code {
        case "PREMIUM_REQUIRED": self = .premiumRequired
        case "ALIGNMENT_HOURS_LIMIT": self = .alignmentHours
        default: return nil
        }
    }
    var errorDescription: String? {
        let message = switch self {
        case .catalogBook: "This book is part of Premium. The books marked “Free” are open to everyone."
        case .personalBooks: "Adding your own books is part of Premium."
        case .premiumRequired: "Synchronizing your own audio and text is part of Premium."
        case .alignmentHours: "You have used all synchronization hours for this month. New hours start on the 1st."
        case .modelRequests: ContextAnalysisError.trialExhausted.userMessage
        case .premiumEnded: "This catalog book was added with Premium. Renew Premium to keep reading."
        case .premiumCheckNeeded: "Connect to the internet to check your Premium."
        }
        return AppLanguage.text(message)
    }
}

extension CloudAlignmentService {
    private struct Profile: Decodable { let library: LibraryAllowance? }
    private struct Activated: Decodable { let library: LibraryAllowance }

    /// `nil` for operators, who have no limits.
    func libraryAllowance() async throws -> LibraryAllowance? {
        let owner = await CatalogBookLock.shared.owner()
        let profile: Profile = try await request("v1/me")
        await CatalogBookLock.shared.record(profile.library, for: owner)
        return profile.library
    }
    /// Reports a purchase signed by the App Store. Repeating it is harmless.
    func activatePurchase(_ signed: String) async throws -> LibraryAllowance {
        let owner = await CatalogBookLock.shared.owner()
        let body = try JSONEncoder().encode(["signed_transaction": signed])
        let result: Activated = try await request("v1/purchases/apple", method: "POST", body: body)
        await CatalogBookLock.shared.record(result.library, for: owner)
        return result.library
    }
}

/// Own books come with Premium: asked before the learner is shown where to choose files, and again before the files enter the
/// library, whether they make a new book or replace those of an existing one. A book the service has synchronized, saved
/// YouTube videos, the free books and restoring a backup do not come here.
struct PersonalBookGate: Sendable {
    /// What the files are chosen for; it decides what the Premium page says.
    enum Purpose: Sendable {
        case book, synchronization
        var limit: LibraryLimit { self == .book ? .personalBooks : .premiumRequired }
    }
    var signedIn: @MainActor @Sendable () async -> Bool
    /// `nil` for operators, who have no limits.
    var allowance: @Sendable () async throws -> LibraryAllowance?
    /// Whether the account has Premium by the last answer kept on this device; `nil` when that says nothing.
    var known: @MainActor @Sendable () -> Bool? = { nil }

    static let live: PersonalBookGate = {
        #if DEBUG
        if PremiumUIFixture.enabled { return PremiumUIFixture.shared.gate }
        // UI tests import as a guest without a backend.
        if ProcessInfo.processInfo.arguments.contains("--uitesting") {
            return PersonalBookGate(signedIn: { true }, allowance: { nil })
        }
        #endif
        let service = CloudAlignmentService()
        return PersonalBookGate(signedIn: { await AccountModel.shared.hasCatalogAccess() },
                                allowance: { try await service.libraryAllowance() },
                                known: { CatalogBookLock.shared.knownPremium })
    }()

    /// Answers at once, from what the device knows: whether the Premium page opens in place of the import. Without knowledge
    /// the import opens and asks the backend itself (`obstacle`).
    @MainActor func knownObstacle(_ purpose: Purpose = .book) async -> LibraryLimit? {
        guard await signedIn() else { return purpose.limit }
        return known() == false ? purpose.limit : nil
    }

    /// The reason to stop before the learner picks files. `nil` for operators, and when the backend cannot be reached,
    /// because `claim`, or for a synchronization the backend, decides anyway.
    @MainActor func obstacle(_ purpose: Purpose = .book) async -> LibraryLimit? {
        guard await signedIn() else { return purpose.limit }
        guard let value = try? await allowance(), !value.premium else { return nil }
        return purpose.limit
    }

    /// Lets the files of an own book into the library or throws. Without a connection the last known Premium is enough.
    @MainActor func claim() async throws {
        guard await signedIn() else { throw LibraryLimit.personalBooks }
        do {
            guard let value = try await allowance(), !value.premium else { return }
        } catch {
            if !error.isCancellation, known() == true { return }
            throw error
        }
        throw LibraryLimit.personalBooks
    }
}
