import Foundation

/// What the signed-in account may still use, as `GET /v1/me` reports it. Books are counted for the person's whole life: a
/// deleted book keeps its place. Contextual translations are counted for life too, with Premium for a calendar month.
struct LibraryAllowance: Decodable, Sendable, Equatable {
    struct Shelf: Decodable, Sendable, Equatable { let limit: Int; let used: Int; let remaining: Int }
    let premium: Bool
    let premiumExpiresAt: Int?
    let catalogBooks: Shelf
    let personalBooks: Shelf
    /// The catalog books the person keeps without Premium: those with a free place and those free for everyone. Always in
    /// the answer; the default only spares the stubs.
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
        case premium, premiumExpiresAt = "premium_expires_at", catalogBooks = "catalog_books", personalBooks = "personal_books",
             freeCatalogBooks = "free_catalog_books", modelRequests = "model_requests", purchases
    }
}

/// Why a book cannot be added or opened. The limits screen explains each case and offers the next step.
enum LibraryLimit: String, Error, LocalizedError, Identifiable, Sendable {
    case signInRequired, catalogBooks, personalBooks, premiumRequired, alignmentHours, modelRequests
    /// A catalog book of the library that came with Premium: Premium has ended, or the app could not ask about it for too long.
    case premiumEnded, premiumCheckNeeded
    var id: Self { self }
    init?(code: String) {
        switch code {
        case "CATALOG_BOOK_LIMIT": self = .catalogBooks
        case "PERSONAL_BOOK_LIMIT": self = .personalBooks
        case "PREMIUM_REQUIRED": self = .premiumRequired
        case "ALIGNMENT_HOURS_LIMIT": self = .alignmentHours
        default: return nil
        }
    }
    var errorDescription: String? {
        let message = switch self {
        case .signInRequired: "Sign in to add books. Free books are counted per account."
        case .catalogBooks: "You have added all your free catalog books. Deleting a book does not free a place."
        case .personalBooks: "You have added all your free own books. Deleting a book does not free a place."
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
    private struct Admitted: Decodable { let id: UUID }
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
    /// Takes a free place for an own book. Repeating the same `id` after a failed import costs nothing.
    func claimPersonalBook(_ id: UUID) async throws {
        let body = try JSONEncoder().encode(["id": id.uuidString.lowercased()])
        let _: Admitted = try await request("v1/library/personal-books", method: "POST", body: body)
    }
}

/// Asks the account backend before an own book enters the library, or before own files go to be synchronized. Replacing the
/// files of an existing book, saved YouTube videos, the built-in free book and restoring a backup are not new books and do
/// not come here.
struct PersonalBookGate: Sendable {
    var signedIn: @MainActor @Sendable () async -> Bool
    var allowance: @Sendable () async throws -> LibraryAllowance?
    var take: @Sendable (UUID) async throws -> Void

    static let live: PersonalBookGate = {
        #if DEBUG
        if PremiumUIFixture.enabled { return PremiumUIFixture.shared.gate }
        // UI tests import as a guest without a backend.
        if ProcessInfo.processInfo.arguments.contains("--uitesting") {
            return PersonalBookGate(signedIn: { true }, allowance: { nil }, take: { _ in })
        }
        #endif
        let service = CloudAlignmentService()
        return PersonalBookGate(signedIn: { await AccountModel.shared.hasCatalogAccess() },
                                allowance: { try await service.libraryAllowance() },
                                take: { try await service.claimPersonalBook($0) })
    }()

    /// The reason to stop before the learner picks files; `nil` also when the backend cannot be reached, because
    /// `claim` decides anyway.
    @MainActor func obstacle() async -> LibraryLimit? {
        guard await signedIn() else { return .signInRequired }
        guard let value = try? await allowance(), !value.premium, value.personalBooks.remaining == 0 else { return nil }
        return .personalBooks
    }

    /// The same for a button that waits for the answer: a slow backend counts as one that cannot be reached, and the import
    /// screen asks again by itself.
    @MainActor func obstacle(within time: Duration) async -> LibraryLimit? {
        let answer = Task { await obstacle() }
        let timeout = Task { try await Task.sleep(for: time); answer.cancel() }
        defer { timeout.cancel() }
        return await answer.value
    }

    /// The reason to stop before the learner picks files to synchronize, which only Premium gives. An own-book place is not
    /// needed for it. `nil` for operators, and when the backend cannot be reached, because it decides anyway.
    @MainActor func alignmentObstacle() async -> LibraryLimit? {
        guard await signedIn() else { return .signInRequired }
        guard let value = try? await allowance(), !value.premium else { return nil }
        return .premiumRequired
    }

    @MainActor func claim(_ id: UUID) async throws {
        guard await signedIn() else { throw LibraryLimit.signInRequired }
        try await take(id)
    }
}
