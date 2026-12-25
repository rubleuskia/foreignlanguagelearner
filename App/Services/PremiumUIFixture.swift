#if DEBUG
import Foundation

/// Stands in for the account backend, and with `--premium-fixture` for the App Store too, so the free and the paid app
/// can be tried without either. The gate for own books and for synchronizing own files and the Premium screen share this
/// state: a stub purchase really lifts the limit. Compiled into Debug builds only.
///
/// - `--book-limit-fixture`: all free own books are used, Premium is not on sale.
/// - `--premium-fixture`: the same, but Premium can be bought from a stub App Store.
/// - `--slow-premium-fixture`: with one of the others, the backend answers after five seconds, as after a pause.
/// - `--premium-storekit-fixture`: Apple's local StoreKit testing (scheme "Premium StoreKit") with the stub backend.
final class PremiumUIFixture: @unchecked Sendable {
    static let shared = PremiumUIFixture()
    static let enabled = ["--book-limit-fixture", "--premium-fixture", "--premium-storekit-fixture"].contains(where: has)

    private static func has(_ argument: String) -> Bool { ProcessInfo.processInfo.arguments.contains(argument) }

    private let lock = NSLock()
    private var expires: Date?
    private let account = UUID()

    private var allowance: LibraryAllowance {
        let expires = lock.withLock { self.expires }
        let premium = expires.map { $0 > .now } ?? false
        return LibraryAllowance(premium: premium, premiumExpiresAt: premium ? expires.map { Int($0.timeIntervalSince1970) } : nil,
            catalogBooks: .init(limit: 3, used: 1, remaining: 2), personalBooks: .init(limit: 3, used: 3, remaining: 0),
            modelRequests: premium ? .init(limit: 5000, used: 0, remaining: 5000) : .init(limit: 100, used: 40, remaining: 60),
            purchases: Self.has("--book-limit-fixture") ? nil : .init(appAccountToken: account, products: [PremiumProduct.yearly, PremiumProduct.monthly]))
    }

    var backend: PremiumBackend {
        PremiumBackend(signedIn: { true }, allowance: {
            if Self.has("--slow-premium-fixture") { try await Task.sleep(for: .seconds(5)) }
            return self.allowance
        }, activate: { signed in
            let expires = Self.expiry(signed) ?? .now.addingTimeInterval(30 * 86_400)
            self.lock.withLock { self.expires = expires }
            return self.allowance
        })
    }

    var gate: PersonalBookGate {
        PersonalBookGate(signedIn: { true }, allowance: { self.allowance },
                         take: { _ in if !self.allowance.premium { throw LibraryLimit.personalBooks } })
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
             PremiumPlan(id: PremiumProduct.yearly, period: .year, price: "$39.99", monthlyPrice: "$3.33", trialDays: 7)]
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
