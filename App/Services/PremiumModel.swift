import Foundation

/// The account backend as Premium needs it.
struct PremiumBackend: Sendable {
    var signedIn: @MainActor @Sendable () async -> Bool
    /// `nil` for operators, who have no limits.
    var allowance: @Sendable () async throws -> LibraryAllowance?
    /// Sends a signed purchase and returns the allowance it gives.
    var activate: @Sendable (String) async throws -> LibraryAllowance
    /// The synchronization hours and the cloud storage the account has used (`GET /v1/book-alignments/usage`).
    var usage: @Sendable () async throws -> AlignmentUsage? = { nil }

    static let live: PremiumBackend = {
        #if DEBUG
        if PremiumUIFixture.enabled { return PremiumUIFixture.shared.backend }
        #endif
        let service = CloudAlignmentService()
        return PremiumBackend(signedIn: { await AccountModel.shared.hasCatalogAccess() },
                              allowance: { try await service.libraryAllowance() },
                              activate: { try await service.activatePurchase($0) },
                              usage: { try await service.usage() })
    }()
}

/// Buying Premium. The App Store takes the money, the backend decides what the account may do: the app never unlocks
/// anything itself, and finishes a purchase only after the backend has accepted it.
@MainActor @Observable
final class PremiumModel {
    static let shared = PremiumModel()

    private(set) var signedIn = false
    private(set) var allowance: LibraryAllowance?
    /// What the account has used of the synchronization hours and of the cloud storage; `nil` until the backend has answered.
    private(set) var usage: AlignmentUsage?
    private(set) var plans: [PremiumPlan] = []
    private(set) var busy = false
    /// Paid, but the backend has not confirmed it yet.
    private(set) var unconfirmed = false
    private(set) var message: String?
    /// The account or the prices did not load; the learner can ask for them again.
    private(set) var loadFailed = false
    /// The backend has not answered yet: the first request after a pause takes seconds.
    var loading: Bool { requests > 0 }
    /// A change of account starts a request before the one it cancelled has ended.
    private var requests = 0
    /// The account whose purchase waits for approval (Ask to Buy). StoreKit does not list such purchases, so the page would
    /// forget it when it is opened again.
    private var pending: UUID?
    /// Counts the changes of account: an answer that arrives after one belongs to nobody.
    private var session = 0

    var premium: Bool { allowance?.premium == true }
    /// Purchases are configured on the backend.
    var onSale: Bool { allowance?.purchases != nil }
    /// The same by the last answer for this account. `load` clears the allowance while it asks again, and a screen that offers
    /// Premium must not lose its button then: the Premium page it has opened would close with it.
    private(set) var offered = false

    /// The numbers of the plans: from the answer of this launch, else as the backend last gave them to this profile. `nil` for a
    /// guest and before the first answer: the texts then name no numbers.
    /// Shown on the button before it is tapped. An operator has no plan and is counted the same.
    var preciseTranslationRequests: Int { limits?.preciseTranslationRequests ?? 30 }
    var limits: PlanLimits? { allowance?.limits ?? storedLimits() }

    /// The line under "Get Premium" in Settings: what it gives.
    var status: String { AppLanguage.text(premium ? "Premium is active" : "The whole catalog and your own books") }

    private let store: any PurchaseStore
    private let backend: PremiumBackend
    private let storedLimits: @MainActor () -> PlanLimits?
    private var listener: Task<Void, Never>?

    init(store: (any PurchaseStore)? = nil, backend: PremiumBackend = .live,
         storedLimits: @escaping @MainActor () -> PlanLimits? = { CatalogBookLock.shared.snapshot()?.limits }) {
        #if DEBUG
        self.store = store ?? (PremiumUIFixture.enabled ? PremiumUIFixture.shared.store : StoreKitPurchaseStore())
        #else
        self.store = store ?? StoreKitPurchaseStore()
        #endif
        self.backend = backend; self.storedLimits = storedLimits
    }

    /// Loads what the account may use and, when Premium is on sale, the prices.
    func load() async {
        allowance = nil; plans = []; message = nil; unconfirmed = false; loadFailed = false
        do {
            guard try await loadAllowance() else { return }
            guard let offer = allowance?.purchases, !premium else { return }
            if !busy {
                // Paid while the backend did not answer: confirmed now, not offered for sale again.
                await confirm(await store.owned().filter { $0.unfinished && $0.account == offer.appAccountToken }, for: offer)
                guard !premium else { return }
            }
            if message == nil, pending == offer.appAccountToken { message = Self.waiting }
            plans = try await store.plans(offer.products).sorted { $0.period == .year && $1.period != .year }
            if plans.isEmpty { loadFailed = true; message = message ?? AppLanguage.text("The App Store is unavailable now. Try again later.") }
        } catch where error.isCancellation { }
        catch {
            loadFailed = true; message = error.interfaceText
            // The backend may have ended the session with this very answer.
            signedIn = await backend.signedIn()
        }
    }

    /// Brings the account up to date for the screens that only mention them; without an answer they say nothing new.
    func refresh() async { _ = try? await loadAllowance() }

    private func loadAllowance() async throws -> Bool {
        requests += 1; defer { requests -= 1 }
        signedIn = await backend.signedIn()
        allowance = signedIn ? try await backend.allowance() : nil
        offered = onSale
        return signedIn
    }

    /// The hours and the storage are an addition to the Premium page, asked for after `load` so the prices do not wait for them:
    /// without an answer their rows keep what they showed. An operator, who has no limits, is not asked.
    func loadUsage() async {
        guard signedIn, allowance != nil else { usage = nil; return }
        let session = session
        let value = try? await backend.usage()
        if session == self.session, let value { usage = value }
    }

    /// What was loaded belongs to the account that was open before.
    func forgetAccount() { session += 1; allowance = nil; offered = false; usage = nil; plans = []; message = nil; unconfirmed = false; pending = nil }

    private static var waiting: String { AppLanguage.text("The purchase is waiting for approval. Premium turns on after it is approved.") }
    private static var notConfirmed: String {
        AppLanguage.text("The purchase is paid but not confirmed yet. You will not be charged again: check it once more in a minute.")
    }

    /// At launch and after a change of account: reports purchases the backend may have missed, for example a renewal
    /// or a purchase interrupted by a lost connection. Silent, because the learner asked for nothing.
    func recover() async {
        listen()
        guard await backend.signedIn() else { return }
        let owned = await store.owned()
        guard !owned.isEmpty, let current = try? await backend.allowance(), let offer = current.purchases else { return }
        for purchase in owned where purchase.account == offer.appAccountToken && (purchase.unfinished || !current.premium) {
            try? await activate(purchase)
        }
    }

    func buy(_ plan: PremiumPlan) async {
        guard !busy, !premium, let offer = allowance?.purchases else { return }
        busy = true; message = nil; pending = nil; defer { busy = false }
        do {
            switch try await store.buy(plan.id, account: offer.appAccountToken) {
            case .purchased(let purchase): await confirm([purchase], for: offer)
            case .pending: pending = offer.appAccountToken; message = Self.waiting
            case .cancelled: break
            }
        } catch where error.isCancellation { }
        catch { message = error.interfaceText }
    }

    func restore() async {
        guard !busy, let offer = allowance?.purchases else { return }
        busy = true; message = nil; defer { busy = false }
        do {
            try await store.sync()
            await confirm(await store.owned(), for: offer)
            if !premium, message == nil { message = AppLanguage.text("No active Premium subscription was found for this Apple Account.") }
        } catch where error.isCancellation { }
        catch { message = error.interfaceText }
    }

    /// Repeats the confirmation of a paid purchase.
    func retry() async {
        guard !busy, let offer = allowance?.purchases else { return }
        busy = true; message = nil; defer { busy = false }
        await confirm(await store.owned(), for: offer)
    }

    private func confirm(_ purchases: [StorePurchase], for offer: LibraryAllowance.Offer) async {
        unconfirmed = false
        for purchase in purchases {
            do {
                guard purchase.account == offer.appAccountToken else { throw PurchaseProblem.otherAccount }
                try await activate(purchase)
            } catch let problem as PurchaseProblem { message = problem.localizedDescription }
            catch {
                unconfirmed = true
                message = Self.notConfirmed
            }
        }
        if premium { message = nil; unconfirmed = false }
    }

    private func activate(_ purchase: StorePurchase) async throws {
        let session = session
        let answer = try await backend.activate(purchase.signed)
        if session == self.session { allowance = answer; pending = nil }
        await purchase.finish()
    }

    private func listen() {
        guard listener == nil else { return }
        let updates = store.updates()
        listener = Task { [weak self] in
            // A purchase of another account, or one the backend refused now, stays unfinished and comes back later.
            for await purchase in updates { await self?.update(purchase) }
        }
    }

    private func update(_ purchase: StorePurchase) async {
        guard await backend.signedIn() else { return }
        // Without an answer now, the account is the one the page was loaded for.
        let known = allowance?.purchases?.appAccountToken
        guard let token = (try? await backend.allowance())?.purchases?.appAccountToken ?? known, token == purchase.account else { return }
        do { try await activate(purchase) }
        catch is PurchaseProblem { return }
        catch {
            if !premium, known == token { unconfirmed = true; message = Self.notConfirmed }
            return
        }
        if premium { message = nil; unconfirmed = false }
    }
}
