#if DEBUG
import Foundation
import SwiftData

/// Stands in for the account backend, and with `--premium-fixture` for the App Store too, so the free and the paid app
/// can be tried without either. The gate for own books and for synchronizing own files and the Premium screen share this
/// state: a stub purchase really lifts the limit. Compiled into Debug builds only.
///
/// - `--book-limit-fixture`: an account without Premium, and Premium is not on sale.
/// - `--premium-fixture`: the same, but Premium can be bought from a stub App Store.
/// - `--slow-premium-fixture`: with one of the others, the backend answers after five seconds, as after a pause.
/// - `--premium-storekit-fixture`: Apple's local StoreKit testing (scheme "Premium StoreKit") with the stub backend.
/// - `--premium-ended-fixture`: with one of the others, Premium has ended and a book of the library (`endedBookID`) is a
///   catalog book that came with it: it stays closed until Premium is bought. The answers of
///   the stub backend reach `CatalogBookLock` as those of the real one do.
/// - `--premium-used-fixture`: with one of the others, Premium is active from the start and most of its requests are used.
/// - `--trial-exhausted-fixture`: with one of the others, no free requests are left.
/// - `--session-ended-fixture`: with one of the others and `--account-fixture`, the first sign-in has ended; the second one lasts.
/// - `--cloud-storage-fixture`: with one of the others, two own books are kept in the cloud and can be deleted from it.
final class PremiumUIFixture: @unchecked Sendable {
    static let shared = PremiumUIFixture()
    static let enabled = ["--book-limit-fixture", "--premium-fixture", "--premium-storekit-fixture"].contains(where: has)
    static let ended = enabled && has("--premium-ended-fixture")
    static let endedBookID = "lalka"

    private static func has(_ argument: String) -> Bool { ProcessInfo.processInfo.arguments.contains(argument) }

    /// The numbers the stub backend gives; the screens show these and have none of their own.
    static let limits = PlanLimits(trialRequests: 100, premiumRequests: 5000, questionsPerDay: 30, pageSentencesPerRequest: 3,
                                   alignmentHours: 20, alignmentsPerDay: 10, storageGigabytes: 10, downloadGigabytesPerDay: 5,
                                   preciseTranslationRequests: 30)

    private let lock = NSLock()
    private static let used = has("--premium-used-fixture")
    private var expires: Date? = used ? .now.addingTimeInterval(30 * 86_400) : nil
    private let account = UUID()
    private var cloudBooks: [CloudAlignmentJob] = has("--cloud-storage-fixture") ? [
        CloudAlignmentJob(job_id: "small", title: "Short own story", language: "pl", status: "succeeded", progress: 100, error_code: nil, stored_bytes: 250_000_000),
        CloudAlignmentJob(job_id: "large", title: "Long own novel", language: "pl", status: "succeeded", progress: 100, error_code: nil, stored_bytes: 1_500_000_000),
    ] : []

    private var allowance: LibraryAllowance {
        let expires = lock.withLock { self.expires }
        let premium = expires.map { $0 > .now } ?? false
        let limits = Self.limits
        let requests = Self.used ? 4_250 : 0
        let free = Self.has("--trial-exhausted-fixture") ? limits.trialRequests : 40
        return LibraryAllowance(premium: premium, premiumExpiresAt: premium ? expires.map { Int($0.timeIntervalSince1970) } : nil,
            modelRequests: premium ? .init(limit: limits.premiumRequests, used: requests, remaining: limits.premiumRequests - requests)
                : .init(limit: limits.trialRequests, used: free, remaining: limits.trialRequests - free),
            limits: limits,
            purchases: Self.has("--book-limit-fixture") ? nil : .init(appAccountToken: account, products: [PremiumProduct.yearly, PremiumProduct.monthly]))
    }

    /// An answer with `library`, as the service reports each of them (`CloudAlignmentService.libraryAllowance`).
    private func answer() async -> LibraryAllowance {
        let value = allowance
        if Self.ended { await CatalogBookLock.shared.record(value, for: await CatalogBookLock.shared.owner()) }
        return value
    }

    var backend: PremiumBackend {
        // With an open catalog of a guest the account is really absent until the sign-in.
        PremiumBackend(signedIn: {
            if Self.has("--session-ended-fixture") { return AccountUIFixture.signIns > 1 }
            return !GuestCatalogUIFixture.enabled || !AccountModel.shared.profile.isGuest
        }, allowance: {
            if Self.has("--slow-premium-fixture") { try await Task.sleep(for: .seconds(5)) }
            return await self.answer()
        }, activate: { signed in
            let expires = Self.expiry(signed) ?? .now.addingTimeInterval(30 * 86_400)
            self.lock.withLock { self.expires = expires }
            return await self.answer()
        }, usage: { self.usage })
    }

    private var usage: AlignmentUsage {
        let stored = lock.withLock { cloudBooks.reduce(Int64(0)) { $0 + ($1.stored_bytes ?? 0) } }
        let limits = Self.limits
        return AlignmentUsage(audioSeconds: .init(limit: Int64(limits.alignmentHours) * 3600, used: stored > 0 ? 12_600 : 0),
                              jobsToday: .init(limit: Int64(limits.alignmentsPerDay), used: 0),
                              storageBytes: .init(limit: Int64(limits.storageGigabytes) * 1_000_000_000, used: stored),
                              hoursResetAt: Int(Date.now.timeIntervalSince1970) + 86_400)
    }

    /// "Books in the cloud" over the same state: a deleted book frees its storage on the Premium page too.
    var storage: CloudStorageModel.Backend {
        CloudStorageModel.Backend(books: { self.lock.withLock { self.cloudBooks } }, usage: { self.usage },
                                  delete: { id in self.lock.withLock { self.cloudBooks.removeAll { $0.id == id } } })
    }

    /// A book with text, the last by its title ("Text example" of `--progressive-books-fixture`), becomes the catalog book
    /// that came with Premium. The learner was reading it, so "Continue reading" offers it.
    @MainActor static func seed(context: ModelContext) throws {
        guard ended else { return }
        let items = try context.fetch(FetchDescriptor<LearningItem>())
        guard !items.contains(where: { $0.builtinLibraryID == endedBookID }),
              let item = items.filter(\.hasText).max(by: { $0.title < $1.title }) else { return }
        item.builtinLibraryID = endedBookID
        item.lastPlayedAt = .now
        try context.save()
    }

    var gate: PersonalBookGate {
        PersonalBookGate(signedIn: { true }, allowance: { self.allowance }, known: { self.allowance.premium })
    }

    var store: any PurchaseStore {
        if Self.has("--premium-storekit-fixture") { return StoreKitPurchaseStore() }
        return StubStore()
    }

    /// StoreKit's local signature proves nothing, so only the period is read from the transaction.
    private static func expiry(_ signed: String) -> Date? {
        struct Payload: Decodable { let expiresDate: Double }
        let parts = signed.split(separator: ".")
        guard parts.count == 3 else { return nil }
        let text = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        guard let data = Data(base64Encoded: text.padding(toLength: (text.count + 3) / 4 * 4, withPad: "=", startingAt: 0)),
              let payload = try? JSONDecoder().decode(Payload.self, from: data) else { return nil }
        return Date(timeIntervalSince1970: payload.expiresDate / 1000)
    }

    private struct StubStore: PurchaseStore {
        func plans(_ ids: [String]) async throws -> [PremiumPlan] {
            [PremiumPlan(id: PremiumProduct.monthly, period: .month, price: "$5.99"),
             PremiumPlan(id: PremiumProduct.yearly, period: .year, price: "$39.99", monthlyPrice: "$3.33")]
        }
        func buy(_ id: String, account: UUID) async throws -> PurchaseOutcome {
            .purchased(StorePurchase(productID: id, account: account, signed: "stub", unfinished: true) { })
        }
        func owned() async -> [StorePurchase] { [] }
        func updates() -> AsyncStream<StorePurchase> { AsyncStream { $0.finish() } }
        func sync() async throws { }
    }
}
#endif
