import Foundation
import StoreKit
import StoreKitTest
import XCTest
@testable import ForeignLanguageLearner

/// Buying Premium with a stub App Store and a stub backend.
@MainActor final class PremiumModelTests: XCTestCase {
    private let account = UUID()

    private final class Store: PurchaseStore, @unchecked Sendable {
        var outcome: Result<PurchaseOutcome, Error> = .success(.cancelled)
        var current: [StorePurchase] = []
        var syncError: Error?
        var unavailable = false
        private(set) var boughtFor: [UUID] = []
        private(set) var finished: [String] = []
        let stream = AsyncStream<StorePurchase>.makeStream()

        func purchase(_ signed: String, account: UUID?, unfinished: Bool = true) -> StorePurchase {
            StorePurchase(productID: PremiumProduct.monthly, account: account, signed: signed, unfinished: unfinished) { self.finished.append(signed) }
        }
        func plans(_ ids: [String]) async throws -> [PremiumPlan] {
            guard !unavailable else { return [] }
            return [PremiumPlan(id: PremiumProduct.monthly, period: .month, price: "$5.99"),
                    PremiumPlan(id: PremiumProduct.yearly, period: .year, price: "$39.99")].filter { ids.contains($0.id) }
        }
        func buy(_ id: String, account: UUID) async throws -> PurchaseOutcome { boughtFor.append(account); return try outcome.get() }
        func owned() async -> [StorePurchase] { current }
        func updates() -> AsyncStream<StorePurchase> { stream.stream }
        func sync() async throws { if let syncError { throw syncError } }
    }

    private final class Backend: @unchecked Sendable {
        var signedIn = true
        var premium = false
        var onSale = true
        var failure: Error?
        /// What a signed purchase gives, as the App Store reports it to the backend.
        var paid = true
        private(set) var activated: [String] = []
        let account: UUID
        init(_ account: UUID) { self.account = account }

        var allowance: LibraryAllowance {
            LibraryAllowance(premium: premium, premiumExpiresAt: premium ? 2_000_000_000 : nil,
                purchases: onSale ? .init(appAccountToken: account, products: [PremiumProduct.monthly, PremiumProduct.yearly]) : nil)
        }
        var client: PremiumBackend {
            PremiumBackend(signedIn: { self.signedIn }, allowance: { self.allowance }, activate: { signed in
                self.activated.append(signed)
                if let failure = self.failure { throw failure }
                self.premium = self.paid
                return self.allowance
            })
        }
        var gate: PersonalBookGate {
            PersonalBookGate(signedIn: { true }, allowance: { self.allowance })
        }
    }

    private func make() -> (Store, Backend, PremiumModel) {
        let store = Store(), backend = Backend(account)
        return (store, backend, PremiumModel(store: store, backend: backend.client))
    }

    /// LIVE-06: the page shows a row in place of the limits until the backend answers, not until the prices load.
    func testTheModelIsLoadingUntilTheBackendAnswers() async {
        let answers = AsyncStream<LibraryAllowance?>.makeStream()
        let model = PremiumModel(store: Store(), backend: PremiumBackend(
            signedIn: { true }, allowance: { for await answer in answers.stream { return answer }; throw URLError(.timedOut) },
            activate: { _ in throw URLError(.timedOut) }))
        XCTAssertFalse(model.loading)
        for failed in [false, true] {
            let load = Task { await model.load() }
            while !model.signedIn || !model.loading { await Task.yield() }
            XCTAssertNil(model.allowance)
            if failed { answers.continuation.finish() } else { answers.continuation.yield(Backend(account).allowance) }
            await load.value
            XCTAssertFalse(model.loading)
            XCTAssertEqual(model.allowance == nil, failed)
            XCTAssertEqual(model.loadFailed, failed)
        }
    }

    /// A button that offers Premium has opened the page, and the page asks for the account again: the button stays meanwhile.
    func testPremiumStaysOfferedWhileThePageAsksAgain() async {
        let answers = AsyncStream<LibraryAllowance?>.makeStream()
        let model = PremiumModel(store: Store(), backend: PremiumBackend(
            signedIn: { true }, allowance: { for await answer in answers.stream { return answer }; throw URLError(.timedOut) },
            activate: { _ in throw URLError(.timedOut) }))
        XCTAssertFalse(model.offered)
        answers.continuation.yield(Backend(account).allowance)
        await model.refresh()
        XCTAssertTrue(model.offered)
        let load = Task { await model.load() }
        while !model.loading { await Task.yield() }
        XCTAssertNil(model.allowance)
        XCTAssertTrue(model.offered)
        answers.continuation.finish()
        await load.value
        XCTAssertTrue(model.offered, "No answer takes nothing back")
        model.forgetAccount()
        XCTAssertFalse(model.offered)
    }

    func testAGuestIsNotLoading() async {
        let backend = Backend(account); backend.signedIn = false
        let model = PremiumModel(store: Store(), backend: backend.client)
        await model.load()
        XCTAssertFalse(model.loading)
    }

    func testFreeAccountReachesTheLimitAndAPurchaseLiftsIt() async throws {
        let (store, backend, model) = make()
        let blocked = await backend.gate.obstacle(), unsynchronized = await backend.gate.obstacle(.synchronization)
        XCTAssertEqual(blocked, .personalBooks)
        XCTAssertEqual(unsynchronized, .premiumRequired)
        await model.load()
        XCTAssertFalse(model.premium)
        XCTAssertEqual(model.plans.map(\.period), [.year, .month])

        store.outcome = .success(.purchased(store.purchase("jws", account: account)))
        await model.buy(model.plans[0])
        XCTAssertTrue(model.premium)
        XCTAssertNil(model.message)
        XCTAssertEqual(store.boughtFor, [account])
        XCTAssertEqual(store.finished, ["jws"])
        let obstacle = await backend.gate.obstacle(), synchronized = await backend.gate.obstacle(.synchronization)
        XCTAssertNil(obstacle)
        XCTAssertNil(synchronized)
        try await backend.gate.claim()

        // An active subscription cannot be bought twice.
        await model.buy(PremiumPlan(id: PremiumProduct.monthly, period: .month, price: ""))
        XCTAssertEqual(store.boughtFor.count, 1)
    }

    func testPricesThatDidNotLoadCanBeAskedForAgain() async {
        let (store, backend, model) = make()
        store.unavailable = true
        await model.load()
        XCTAssertTrue(model.loadFailed)
        XCTAssertNotNil(model.message)
        store.unavailable = false
        await model.load()
        XCTAssertFalse(model.loadFailed)
        XCTAssertNil(model.message)
        XCTAssertEqual(model.plans.count, 2)
        // Not being on sale is not a failure.
        backend.onSale = false
        await model.load()
        XCTAssertFalse(model.loadFailed)
    }

    func testCancelledAndPendingPurchasesChangeNothing() async {
        let (store, backend, model) = make()
        await model.load()
        await model.buy(model.plans[0])
        XCTAssertNil(model.message)
        store.outcome = .success(.pending)
        await model.buy(model.plans[0])
        XCTAssertNotNil(model.message)
        store.outcome = .failure(PurchaseProblem.rejected)
        await model.buy(model.plans[0])
        XCTAssertEqual(model.message, PurchaseProblem.rejected.localizedDescription)
        XCTAssertFalse(model.premium || model.unconfirmed)
        XCTAssertEqual(backend.activated, [])
    }

    func testPaidPurchaseSurvivesAnOutage() async {
        let (store, backend, model) = make()
        await model.load()
        let purchase = store.purchase("jws", account: account)
        store.outcome = .success(.purchased(purchase)); store.current = [purchase]
        backend.failure = URLError(.notConnectedToInternet)
        await model.buy(model.plans[0])
        XCTAssertTrue(model.unconfirmed)
        XCTAssertFalse(model.premium)
        // Unfinished, so StoreKit keeps it for the next attempt.
        XCTAssertEqual(store.finished, [])
        backend.failure = nil
        await model.retry()
        XCTAssertTrue(model.premium)
        XCTAssertFalse(model.unconfirmed)
        XCTAssertEqual(store.finished, ["jws"])
    }

    /// The page forgot a paid purchase when it was closed and opened again, and offered the plans once more.
    func testOpeningThePageAgainConfirmsAPaidPurchase() async {
        let (store, backend, model) = make()
        store.current = [store.purchase("foreign", account: UUID()), store.purchase("jws", account: account)]
        backend.failure = URLError(.notConnectedToInternet)
        await model.load()
        XCTAssertTrue(model.unconfirmed)
        XCTAssertNotNil(model.message)
        XCTAssertEqual(store.finished, [])
        backend.failure = nil
        await model.load()
        XCTAssertTrue(model.premium)
        XCTAssertFalse(model.unconfirmed)
        XCTAssertNil(model.message)
        XCTAssertEqual(store.finished, ["jws"])
        XCTAssertFalse(backend.activated.contains("foreign"))
    }

    func testAPurchaseWaitingForApprovalIsRememberedForItsAccount() async {
        let (store, _, model) = make()
        await model.load()
        store.outcome = .success(.pending)
        await model.buy(model.plans[0])
        let waiting = model.message
        XCTAssertNotNil(waiting)
        await model.load()
        XCTAssertEqual(model.message, waiting)
        XCTAssertEqual(model.plans.count, 2)
        model.forgetAccount()
        await model.load()
        XCTAssertNil(model.message)
    }

    func testAnApprovalWhileTheBackendIsAwayIsShown() async throws {
        let (store, backend, model) = make()
        await model.load()
        await model.recover()
        backend.failure = URLError(.notConnectedToInternet)
        store.stream.continuation.yield(store.purchase("approved", account: account))
        for _ in 0..<200 where !model.unconfirmed { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(model.unconfirmed)
        XCTAssertEqual(store.finished, [])
    }

    func testAnAnswerForThePreviousAccountIsNotKept() async {
        let answers = AsyncStream<LibraryAllowance>.makeStream(), backend = Backend(account), store = Store()
        let model = PremiumModel(store: store, backend: PremiumBackend(signedIn: { true }, allowance: { backend.allowance },
            activate: { _ in for await answer in answers.stream { return answer }; throw URLError(.timedOut) }))
        await model.load()
        store.outcome = .success(.purchased(store.purchase("jws", account: account)))
        let purchase = Task { await model.buy(model.plans[0]) }
        while store.boughtFor.isEmpty { await Task.yield() }
        for _ in 0..<20 { await Task.yield() }
        model.forgetAccount()
        backend.premium = true
        answers.continuation.yield(backend.allowance)
        await purchase.value
        XCTAssertFalse(model.premium)
        XCTAssertEqual(store.finished, ["jws"])
    }

    func testLaunchReportsMissedPurchasesOfThisAccountOnly() async {
        let (store, backend, model) = make()
        store.current = [store.purchase("foreign", account: UUID()), store.purchase("old", account: account, unfinished: false)]
        backend.signedIn = false
        await model.recover()
        XCTAssertEqual(backend.activated, [])
        backend.signedIn = true
        await model.recover()
        XCTAssertEqual(backend.activated, ["old"])
        XCTAssertTrue(model.premium)
        // Nothing to repeat while the backend already knows it.
        await model.recover()
        XCTAssertEqual(backend.activated, ["old"])
        store.current = [store.purchase("renewal", account: account)]
        await model.recover()
        XCTAssertEqual(backend.activated, ["old", "renewal"])
    }

    func testARefundReportedWhileTheAppRunsEndsPremium() async throws {
        let (store, backend, model) = make()
        backend.premium = true
        await model.load()
        await model.recover()
        XCTAssertTrue(model.premium)
        backend.paid = false
        store.stream.continuation.yield(store.purchase("refunded", account: account))
        for _ in 0..<200 where store.finished.isEmpty { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertFalse(model.premium)
        XCTAssertEqual(store.finished, ["refunded"])
    }

    func testRestoreFindsThePurchaseOrSaysWhyNot() async {
        let (store, backend, model) = make()
        await model.load()
        await model.restore()
        XCTAssertNotNil(model.message)
        store.current = [store.purchase("foreign", account: UUID())]
        await model.restore()
        XCTAssertEqual(model.message, PurchaseProblem.otherAccount.localizedDescription)
        XCTAssertEqual(backend.activated, [])
        store.syncError = CancellationError()
        await model.restore()
        XCTAssertNil(model.message)
        store.syncError = nil
        store.current.append(store.purchase("mine", account: account))
        await model.restore()
        XCTAssertTrue(model.premium)
        XCTAssertNil(model.message)
    }

    func testNothingIsSoldUntilTheBackendOffersIt() async {
        let (store, backend, model) = make()
        backend.onSale = false
        await model.load()
        XCTAssertFalse(model.onSale)
        XCTAssertEqual(model.plans, [])
        await model.buy(PremiumPlan(id: PremiumProduct.monthly, period: .month, price: ""))
        XCTAssertEqual(store.boughtFor, [])
    }

    /// Every number of a plan the screens show is the backend's: of this launch, else of the last answer kept on the device.
    /// A guest who was never online has none, and the screens then name none.
    func testTheNumbersOfThePlansComeFromTheBackendOrItsLastAnswer() async {
        let answered = PlanLimits(trialRequests: 150, premiumRequests: 6000, questionsPerDay: 40, pageSentencesPerRequest: 4,
                                  alignmentHours: 25, alignmentsPerDay: 12, storageGigabytes: 15, downloadGigabytesPerDay: 6)
        let kept = PlanLimits(trialRequests: 100, premiumRequests: 5000, questionsPerDay: 30, pageSentencesPerRequest: 3,
                              alignmentHours: 20, alignmentsPerDay: 10, storageGigabytes: 10, downloadGigabytesPerDay: 5)
        var stored: PlanLimits?
        let backend = PremiumBackend(signedIn: { true }, allowance: {
            LibraryAllowance(premium: false, premiumExpiresAt: nil, limits: answered)
        }, activate: { _ in throw URLError(.badServerResponse) })
        let model = PremiumModel(store: Store(), backend: backend, storedLimits: { stored })
        XCTAssertNil(model.limits, "Never online: no numbers")
        stored = kept
        XCTAssertEqual(model.limits, kept, "Without a connection the last answer stands")
        await model.load()
        XCTAssertEqual(model.limits, answered)
        model.forgetAccount()
        XCTAssertEqual(model.limits, kept)
    }

    func testWhatIsUsedOfTheHoursAndTheStorageIsAskedForASignedInAccount() async {
        let usage = AlignmentUsage(audioSeconds: .init(limit: 72_000, used: 3_600), jobsToday: .init(limit: 10, used: 1),
                                   storageBytes: .init(limit: 10_000_000_000, used: 500_000_000), hoursResetAt: 2_000_000_000)
        let world = Backend(account)
        final class Answers: @unchecked Sendable { var value: AlignmentUsage?; var asked = 0 }
        let answers = Answers()
        var backend = world.client
        backend.usage = { answers.asked += 1; guard let value = answers.value else { throw URLError(.timedOut) }; return value }
        let model = PremiumModel(store: Store(), backend: backend, storedLimits: { nil })
        await model.loadUsage()
        XCTAssertEqual(answers.asked, 0, "Nothing is asked before the account has answered")
        await model.load()
        await model.loadUsage()
        XCTAssertNil(model.usage, "Without an answer the page shows no rows")
        answers.value = usage
        await model.loadUsage()
        XCTAssertEqual(model.usage, usage)
        answers.value = nil
        await model.loadUsage()
        XCTAssertEqual(model.usage, usage, "A failed answer keeps what was shown")
        model.forgetAccount()
        XCTAssertNil(model.usage, "It belonged to the account that was open before")

        world.signedIn = false
        await model.load()
        let asked = answers.asked
        await model.loadUsage()
        XCTAssertEqual(answers.asked, asked, "A guest has nothing in the cloud")
    }
}

/// The real StoreKit client against Apple's local StoreKit testing: no App Store, no account and no money.
@MainActor final class StoreKitPurchaseStoreTests: XCTestCase {
    private var session: SKTestSession!

    override func setUp() async throws {
        // Apple's bug: the iOS 26.5 simulator refuses local configurations ("is not installed for development").
        // https://developer.apple.com/forums/thread/826364
        // On a developer's Mac the products then come back empty. On a GitHub runner they load, the test session fails with
        // SKInternalErrorDomain 3 and a purchase never returns: each test ran into its three-minute allowance and the job into its
        // timeout. So the version alone decides, before anything is asked of StoreKit.
        let system = ProcessInfo.processInfo.operatingSystemVersion
        if system.majorVersion == 26, system.minorVersion == 5 {
            throw XCTSkip("Local StoreKit testing does not work on the iOS 26.5 simulator")
        }
        session = try SKTestSession(contentsOf: XCTUnwrap(Bundle(for: Self.self).url(forResource: "Premium", withExtension: "storekit")))
        session.resetToDefaultState()
        session.disableDialogs = true
        session.clearTransactions()
    }
    override func tearDown() async throws { session?.clearTransactions() }

    /// Apple's bug: on the iOS 27.3 simulator the first process after the simulator was created or erased gets no certificate of the
    /// local App Store ("Failed to fetch Xcode Test certificates: invalidApp"), so StoreKit itself calls every purchase unverified.
    /// Waiting does not help, the next run does. Only that case is skipped: a verified purchase the client refuses still fails.
    private func buy(_ id: String, account: UUID) async throws -> PurchaseOutcome {
        do { return try await StoreKitPurchaseStore().buy(id, account: account) }
        catch PurchaseProblem.rejected {
            if case .unverified = await Transaction.latest(for: id) {
                throw XCTSkip("The simulator has no certificate for local purchases yet; run the test again")
            }
            throw PurchaseProblem.rejected
        }
    }

    func testBuysTheMonthlyPlanForTheAccountOnce() async throws {
        let store = StoreKitPurchaseStore()
        let plans = try await store.plans(Array(PremiumProduct.all))
        XCTAssertEqual(Set(plans.map(\.id)), PremiumProduct.all)
        let yearly = try XCTUnwrap(plans.first { $0.period == .year })
        XCTAssertNotNil(yearly.monthlyPrice)
        let monthly = try XCTUnwrap(plans.first { $0.period == .month })
        XCTAssertNil(monthly.monthlyPrice)
        let before = await store.owned()
        XCTAssertTrue(before.isEmpty)

        let account = UUID()
        guard case .purchased(let purchase) = try await buy(monthly.id, account: account) else { return XCTFail("expected a purchase") }
        XCTAssertEqual(purchase.account, account)
        XCTAssertEqual(purchase.signed.split(separator: ".").count, 3)
        let unfinished = await store.owned()
        XCTAssertEqual(unfinished.map(\.unfinished), [true])
        await purchase.finish()
        let owned = await store.owned()
        XCTAssertEqual(owned.map(\.unfinished), [false])
    }

    func testAskToBuyIsPending() async throws {
        session.askToBuyEnabled = true
        guard case .pending = try await buy(PremiumProduct.monthly, account: UUID()) else { return XCTFail("expected a pending purchase") }
    }

    func testAnExpiredSubscriptionIsNotOwned() async throws {
        let store = StoreKitPurchaseStore()
        guard case .purchased(let purchase) = try await buy(PremiumProduct.monthly, account: UUID()) else { return XCTFail("expected a purchase") }
        await purchase.finish()
        try session.expireSubscription(productIdentifier: PremiumProduct.monthly)
        // After `clearTransactions` the local App Store numbers purchases from 0 again and sometimes ignores `finish()`, so an
        // unfinished one may be left; what must go is the current subscription.
        func current() async -> [StorePurchase] { await store.owned().filter { !$0.unfinished } }
        var owned = await current()
        for _ in 0..<50 where !owned.isEmpty { try await Task.sleep(for: .milliseconds(100)); owned = await current() }
        XCTAssertTrue(owned.isEmpty)
    }
}
