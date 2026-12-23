import Foundation
import StoreKit

/// Products in App Store Connect. The backend sells and accepts the same list (`AppleOptions.Products` in the CDK app).
enum PremiumProduct {
    static let monthly = "com.rubleuskia.foreignlanguagelearner.premium.monthly"
    static let yearly = "com.rubleuskia.foreignlanguagelearner.premium.yearly"
    static let all: Set<String> = [monthly, yearly]
}

struct PremiumPlan: Identifiable, Equatable, Sendable {
    enum Period: Sendable { case month, year }
    let id: String
    let period: Period
    /// Formatted by the App Store for the buyer's country.
    let price: String
    /// A yearly price divided by 12, for comparison with the monthly plan.
    var monthlyPrice: String? = nil
    /// Free days offered to this buyer; `nil` when there is no trial or it was already used.
    var trialDays: Int? = nil
}

/// A purchase whose signature StoreKit has checked. The backend checks it again and decides what it gives.
struct StorePurchase: Sendable {
    let productID: String
    /// The app account the purchase was made for.
    let account: UUID?
    let signed: String
    /// An unfinished purchase is delivered again at every launch until the backend has accepted it.
    var unfinished = false
    let finish: @Sendable () async -> Void
}

enum PurchaseOutcome: Sendable { case purchased(StorePurchase), pending, cancelled }

enum PurchaseProblem: String, Error, LocalizedError, Sendable {
    case otherAccount, rejected
    init?(code: String) {
        switch code {
        case "PURCHASE_ACCOUNT_CONFLICT": self = .otherAccount
        case "INVALID_APPLE_SIGNATURE", "INVALID_TRANSACTION", "UNSUPPORTED_PRODUCT", "UNSUPPORTED_OWNERSHIP", "ACCOUNT_BINDING_REQUIRED",
             "WRONG_APPLE_APPLICATION": self = .rejected
        default: return nil
        }
    }
    var errorDescription: String? {
        let message = switch self {
        case .otherAccount: "This subscription was bought for another account. Sign in with that account to use it."
        case .rejected: "The App Store did not confirm this purchase."
        }
        return AppLanguage.text(message)
    }
}

/// The only place where the app talks to the App Store. Tests and the DEBUG fixture replace it.
protocol PurchaseStore: Sendable {
    func plans(_ ids: [String]) async throws -> [PremiumPlan]
    func buy(_ id: String, account: UUID) async throws -> PurchaseOutcome
    /// Current subscriptions of the Apple Account on this device and purchases not finished yet.
    func owned() async -> [StorePurchase]
    /// Renewals, refunds, approved requests and purchases from other devices while the app runs.
    func updates() -> AsyncStream<StorePurchase>
    /// Asks the App Store for purchases again; may show a password prompt.
    func sync() async throws
}

struct StoreKitPurchaseStore: PurchaseStore {
    func plans(_ ids: [String]) async throws -> [PremiumPlan] {
        var plans: [PremiumPlan] = []
        for product in try await Product.products(for: ids) {
            guard let subscription = product.subscription, subscription.subscriptionPeriod.value == 1 else { continue }
            let period: PremiumPlan.Period
            switch subscription.subscriptionPeriod.unit {
            case .month: period = .month
            case .year: period = .year
            default: continue
            }
            var trial: Int?
            if let offer = subscription.introductoryOffer, offer.paymentMode == .freeTrial, await subscription.isEligibleForIntroOffer {
                trial = Self.days(offer.period)
            }
            plans.append(PremiumPlan(id: product.id, period: period, price: product.displayPrice,
                monthlyPrice: period == .year ? (product.price / 12).formatted(product.priceFormatStyle) : nil, trialDays: trial))
        }
        return plans
    }

    func buy(_ id: String, account: UUID) async throws -> PurchaseOutcome {
        guard let product = try await Product.products(for: [id]).first else { throw StoreKitError.notAvailableInStorefront }
        switch try await product.purchase(options: [.appAccountToken(account)]) {
        case .success(let result):
            guard let purchase = Self.purchase(result, unfinished: true) else { throw PurchaseProblem.rejected }
            return .purchased(purchase)
        case .pending: return .pending
        case .userCancelled: return .cancelled
        @unknown default: return .pending
        }
    }

    func owned() async -> [StorePurchase] {
        var found: [String: StorePurchase] = [:]
        for await result in Transaction.currentEntitlements { if let value = Self.purchase(result) { found[value.signed] = value } }
        for await result in Transaction.unfinished { if let value = Self.purchase(result, unfinished: true) { found[value.signed] = value } }
        return Array(found.values)
    }

    func updates() -> AsyncStream<StorePurchase> {
        AsyncStream { continuation in
            let task = Task {
                for await result in Transaction.updates {
                    if let value = Self.purchase(result, unfinished: true) { continuation.yield(value) }
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    func sync() async throws {
        do { try await AppStore.sync() }
        catch StoreKitError.userCancelled { throw CancellationError() }
    }

    private static func purchase(_ result: VerificationResult<Transaction>, unfinished: Bool = false) -> StorePurchase? {
        guard case .verified(let transaction) = result, PremiumProduct.all.contains(transaction.productID) else { return nil }
        return StorePurchase(productID: transaction.productID, account: transaction.appAccountToken, signed: result.jwsRepresentation,
                             unfinished: unfinished) { await transaction.finish() }
    }

    private static func days(_ period: Product.SubscriptionPeriod) -> Int? {
        switch period.unit {
        case .day: period.value
        case .week: period.value * 7
        case .month: period.value * 30
        case .year: period.value * 365
        @unknown default: nil
        }
    }
}
