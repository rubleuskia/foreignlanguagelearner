import Foundation
import XCTest
@testable import ForeignLanguageLearner

/// The rule that closes catalog books added with Premium once Premium has ended.
final class CatalogBookAccessTests: XCTestCase {
    private let day = 86_400, paidUntil = 2_000_000_000

    private func snapshot(premium: Bool = true, expires: Int? = 2_000_000_000, free: [String] = [], checked: Int = 1_999_000_000,
                          clock: Int? = nil) -> PremiumSnapshot {
        .init(premium: premium, premiumExpiresAt: expires, freeCatalogBooks: free, checkedAt: checked, clock: clock ?? checked)
    }
    private func state(_ id: String? = "lalka", _ snapshot: PremiumSnapshot?, now: Int) -> CatalogBookAccess {
        CatalogBookAccess.state(catalogID: id, snapshot: snapshot, now: now)
    }

    func testOwnBooksAndVideosAlwaysOpen() {
        XCTAssertEqual(state(nil, snapshot(premium: false, expires: nil), now: paidUntil + 400 * day), .open)
    }

    func testAGuestAndAnOperatorHaveNoSnapshotAndNothingIsClosed() {
        XCTAssertEqual(state("lalka", nil, now: paidUntil + 400 * day), .open)
    }

    func testABookWithAFreePlaceStaysOpenWithoutPremium() {
        let ended = snapshot(premium: false, expires: nil, free: ["antek", "lalka"])
        XCTAssertEqual(state("lalka", ended, now: paidUntil + 400 * day), .open)
        XCTAssertEqual(state("faraon", ended, now: paidUntil + 400 * day), .premiumEnded)
        // Long without a word from the backend, but the place is the person's for life.
        XCTAssertEqual(state("lalka", snapshot(free: ["lalka"]), now: paidUntil + 400 * day), .open)
    }

    func testABookAddedWithPremiumOpensWhilePremiumLasts() {
        XCTAssertEqual(state("lalka", snapshot(), now: paidUntil - 20 * day), .open)
        XCTAssertEqual(state("lalka", snapshot(), now: paidUntil), .open)
    }

    func testAfterTheStoredEndTheBookOpensForSevenMoreDays() {
        XCTAssertEqual(CatalogBookAccess.grace, 7 * day)
        XCTAssertEqual(state("lalka", snapshot(), now: paidUntil + 1), .open)
        XCTAssertEqual(state("lalka", snapshot(), now: paidUntil + 7 * day), .open)
    }

    func testPastTheSevenDaysTheBookWaitsForAnAnswerOfTheBackend() {
        XCTAssertEqual(state("lalka", snapshot(), now: paidUntil + 7 * day + 1), .needsCheck)
        XCTAssertEqual(state("lalka", snapshot(), now: paidUntil + 400 * day), .needsCheck)
    }

    func testPremiumThatTheBackendCalledEndedClosesTheBookAtOnce() {
        XCTAssertEqual(state("lalka", snapshot(premium: false, expires: nil), now: 1_999_000_001), .premiumEnded)
        // No grace after an answer that says so, whatever date came with it.
        XCTAssertEqual(state("lalka", snapshot(premium: false, expires: paidUntil), now: paidUntil - 20 * day), .premiumEnded)
    }

    func testAClockSetBackDoesNotReopenABook() {
        let seen = snapshot(clock: paidUntil + 8 * day)
        XCTAssertEqual(state("lalka", seen, now: paidUntil - 20 * day), .needsCheck)
        XCTAssertEqual(state("lalka", snapshot(clock: paidUntil + 7 * day), now: paidUntil - 20 * day), .open)
    }

    func testPremiumWithoutAnEndIsCountedFromTheAnswer() {
        let checked = 1_999_000_000, gift = snapshot(expires: nil, checked: checked)
        XCTAssertEqual(state("lalka", gift, now: checked + 7 * day), .open)
        XCTAssertEqual(state("lalka", gift, now: checked + 7 * day + 1), .needsCheck)
    }

    func testEachClosedStateHasItsTextOnThePremiumPage() {
        useInterfaceLanguage("en")
        XCTAssertNil(CatalogBookAccess.open.limit)
        XCTAssertEqual(CatalogBookAccess.premiumEnded.limit?.localizedDescription,
                       "This catalog book was added with Premium. Renew Premium to keep reading.")
        XCTAssertEqual(CatalogBookAccess.needsCheck.limit?.localizedDescription, "Connect to the internet to check your Premium.")
    }
}

/// The snapshot behind the rule: kept per profile, replaced by every answer of the backend, asked for again before a closed
/// book stays closed.
@MainActor final class CatalogBookLockTests: XCTestCase {
    private final class World: @unchecked Sendable {
        private let state = NSLock()
        private var values: (time: Int, session: String?, requests: Int) = (1_999_000_000, nil, 0)
        var time: Int { get { state.withLock { values.time } } set { state.withLock { values.time = newValue } } }
        /// The profile whose cloud session is open.
        var session: String? { get { state.withLock { values.session } } set { state.withLock { values.session = newValue } } }
        var requests: Int { state.withLock { values.requests } }
        func request() { state.withLock { values.requests += 1 } }
    }
    private enum Reply { case answer(LibraryAllowance?), failure, silence }

    private let day = 86_400, paidUntil = 2_000_000_000
    private let first = AccountProfile.account(.google, subject: "1", email: nil, name: nil).id
    private let second = AccountProfile.account(.apple, subject: "2", email: nil, name: nil).id
    private let world = World()
    private var reply = Reply.failure
    private var openProfile = ""
    private var base: URL!
    private var roots: ProfileStorage.Roots!

    override func setUp() async throws {
        openProfile = ProfileStorage.currentID
        base = FileManager.default.temporaryDirectory.appending(path: "CatalogBookLockTests-\(UUID().uuidString)")
        roots = .init(applicationSupport: base.appending(path: "Support"), caches: base.appending(path: "Caches"))
        try FileManager.default.createDirectory(at: roots.applicationSupport, withIntermediateDirectories: true)
        open(first)
    }

    override func tearDown() async throws {
        ProfileStorage.currentID = openProfile
        try? FileManager.default.removeItem(at: base)
    }

    /// The profile on screen, with its cloud session.
    private func open(_ profile: String) { ProfileStorage.currentID = profile; world.session = profile }

    private func allowance(premium: Bool, expires: Int? = nil, free: [String] = [], placesLeft: Int = 0) -> LibraryAllowance {
        .init(premium: premium, premiumExpiresAt: expires, catalogBooks: .init(limit: 3, used: 3 - placesLeft, remaining: placesLeft),
              personalBooks: .init(limit: 3, used: 0, remaining: 3), freeCatalogBooks: free)
    }

    /// A lock whose backend answers with `reply`, the way the service reports an answer.
    private func lock(_ store: PremiumSnapshotStore = .memory(), timeout: Duration = .seconds(5)) -> CatalogBookLock {
        final class Late: @unchecked Sendable { weak var lock: CatalogBookLock? }
        let late = Late(), world = world
        let lock = CatalogBookLock(store: store, whose: { world.session }, refresh: { [weak self] in
            world.request()
            let owner = await late.lock?.owner()
            switch self?.reply ?? .failure {
            case .answer(let value): await late.lock?.record(value, for: owner)
            case .failure: break
            case .silence: try? await Task.sleep(for: .seconds(30))
            }
        }, now: { world.time }, timeout: timeout)
        late.lock = lock
        return lock
    }

    func testEachAccountKeepsItsOwnSnapshotOnTheDeviceAndAGuestHasNone() async {
        let store = PremiumSnapshotStore.files(roots: roots), lock = lock(store)
        await lock.record(allowance(premium: false, free: ["antek"]), for: first)
        world.time += 60
        open(second)
        await lock.record(allowance(premium: true, expires: paidUntil), for: second)

        // Another launch reads them from the profiles' own directories.
        let next = self.lock(store)
        XCTAssertEqual(next.snapshot(of: first), .init(premium: false, premiumExpiresAt: nil, freeCatalogBooks: ["antek"],
                                                       checkedAt: 1_999_000_000, clock: 1_999_000_000))
        XCTAssertEqual(next.snapshot(of: second), .init(premium: true, premiumExpiresAt: paidUntil, freeCatalogBooks: [],
                                                        checkedAt: 1_999_000_060, clock: 1_999_000_060))
        XCTAssertNil(next.snapshot(of: AccountProfile.guest.id))
        XCTAssertEqual(next.state(of: "lalka"), .open, "The second account has Premium")
        open(first)
        XCTAssertEqual(next.state(of: "lalka"), .premiumEnded)
        XCTAssertEqual(next.state(of: "antek"), .open)
        for profile in [first, second] {
            let file = ProfileStorage.url(.premium, profile: profile, roots: roots)
            XCTAssertEqual(file.deletingLastPathComponent().lastPathComponent, profile)
            XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: ProfileStorage.url(.premium, profile: "guest", roots: roots).path))
    }

    func testAnAnswerWithoutLibraryRemovesTheSnapshotOfAnOperator() async {
        let store = PremiumSnapshotStore.files(roots: roots), lock = lock(store)
        await lock.record(allowance(premium: false), for: first)
        open(second)
        await lock.record(allowance(premium: false), for: second)
        XCTAssertEqual(lock.state(of: "lalka"), .premiumEnded)

        await lock.record(nil, for: second)

        XCTAssertNil(lock.snapshot(of: second))
        XCTAssertEqual(lock.state(of: "lalka"), .open)
        XCTAssertNil(self.lock(store).snapshot(of: second))
        XCTAssertFalse(FileManager.default.fileExists(atPath: ProfileStorage.url(.premium, profile: second, roots: roots).path))
        XCTAssertNotNil(self.lock(store).snapshot(of: first), "The other account keeps its own")
    }

    func testAnAnswerThatArrivesAfterTheAccountChangedIsNotKept() async {
        let lock = lock()
        let asked = await lock.owner()
        XCTAssertEqual(asked, first)
        // The learner signed in to another account while the request was on its way.
        world.session = second
        await lock.record(allowance(premium: false), for: asked)
        XCTAssertNil(lock.snapshot(of: first))
        XCTAssertNil(lock.snapshot(of: second))
        // A guest, or an account whose cloud session has ended, asks for nothing and keeps nothing.
        world.session = nil
        let nobody = await lock.owner()
        await lock.record(allowance(premium: false), for: nobody)
        XCTAssertNil(lock.snapshot(of: first))
    }

    func testAClosedBookOpensWhenTheBackendAnswersThatPremiumIsBack() async {
        let lock = lock()
        await lock.record(allowance(premium: false), for: first)
        XCTAssertEqual(lock.state(of: "lalka"), .premiumEnded)
        reply = .answer(allowance(premium: true, expires: paidUntil))

        let state = await lock.admit("lalka")

        XCTAssertEqual(state, .open)
        XCTAssertEqual(world.requests, 1)
        XCTAssertEqual(lock.snapshot()?.premiumExpiresAt, paidUntil)
    }

    func testABookWaitingForACheckOpensOrClosesByTheAnswer() async {
        for (answer, expected) in [(allowance(premium: true, expires: paidUntil + 400 * day), CatalogBookAccess.open),
                                   (allowance(premium: false), .premiumEnded),
                                   (allowance(premium: false, free: ["lalka"]), .open)] {
            world.time = paidUntil - day
            let lock = lock()
            await lock.record(allowance(premium: true, expires: paidUntil), for: first)
            world.time = paidUntil + 30 * day
            XCTAssertEqual(lock.state(of: "lalka"), .needsCheck)
            reply = .answer(answer)
            let state = await lock.admit("lalka")
            XCTAssertEqual(state, expected)
        }
    }

    func testWithoutAnAnswerTheStoredDecisionStands() async {
        let ended = lock()
        await ended.record(allowance(premium: false), for: first)
        reply = .failure
        let closed = await ended.admit("lalka")
        XCTAssertEqual(closed, .premiumEnded)
        XCTAssertEqual(world.requests, 1, "The backend was asked first")

        world.time = paidUntil - day
        let lapsed = lock()
        await lapsed.record(allowance(premium: true, expires: paidUntil), for: first)
        world.time = paidUntil + 8 * day
        let waiting = await lapsed.admit("lalka")
        XCTAssertEqual(waiting, .needsCheck)
        XCTAssertEqual(world.requests, 2)
    }

    func testABackendThatDoesNotAnswerInTimeDoesNotHoldTheLearner() async {
        let lock = lock(timeout: .milliseconds(100))
        await lock.record(allowance(premium: false), for: first)
        reply = .silence
        let started = ContinuousClock.now
        let state = await lock.admit("lalka")
        XCTAssertEqual(state, .premiumEnded)
        XCTAssertLessThan(ContinuousClock.now - started, .seconds(10))
    }

    func testAnOpenBookAnOwnBookAndAnEndedSessionAskNothing() async {
        let lock = lock()
        await lock.record(allowance(premium: false, free: ["antek"]), for: first)
        reply = .answer(allowance(premium: true, expires: paidUntil))
        let free = await lock.admit("antek"), own = await lock.admit(nil)
        XCTAssertEqual([free, own], [.open, .open])
        // Signed in on the device, but the cloud session has ended: there is nobody to ask.
        world.session = nil
        let closed = await lock.admit("lalka")
        XCTAssertEqual(closed, .premiumEnded)
        XCTAssertEqual(world.requests, 0)
    }

    func testOpeningABookMovesTheClockOnAndSettingItBackDoesNotReopenTheBook() async {
        let store = PremiumSnapshotStore.memory()
        world.time = paidUntil - day
        let lock = lock(store)
        await lock.record(allowance(premium: true, expires: paidUntil), for: first)
        world.time = paidUntil + 8 * day
        reply = .failure
        let late = await lock.admit("lalka")
        XCTAssertEqual(late, .needsCheck)
        XCTAssertEqual(store.load(first)?.clock, paidUntil + 8 * day, "The time the device showed is kept")

        world.time = paidUntil - day
        let back = await lock.admit("lalka")
        XCTAssertEqual(back, .needsCheck)
        XCTAssertEqual(self.lock(store).state(of: "lalka"), .needsCheck, "Also after the app starts again")
        XCTAssertEqual(store.load(first)?.clock, paidUntil + 8 * day)

        // An answer of the backend is the newest truth and starts the clock again.
        reply = .answer(allowance(premium: true, expires: paidUntil))
        let renewed = await lock.admit("lalka")
        XCTAssertEqual(renewed, .open)
        XCTAssertEqual(store.load(first)?.clock, paidUntil - day)
    }

    func testComingToTheFrontMovesTheClockAndAsksAtMostOnceInTenMinutes() async {
        let store = PremiumSnapshotStore.memory(), lock = lock(store)
        reply = .answer(allowance(premium: true, expires: paidUntil))
        await lock.appBecameActive()
        XCTAssertEqual(world.requests, 1, "An account without a snapshot gets one")
        XCTAssertEqual(lock.snapshot()?.premium, true)

        world.time += 9 * 60
        await lock.appBecameActive()
        XCTAssertEqual(world.requests, 1)
        XCTAssertEqual(store.load(first)?.clock, 1_999_000_000 + 9 * 60)

        world.time += 60
        await lock.appBecameActive()
        XCTAssertEqual(world.requests, 2)

        // A guest asks nothing.
        world.session = nil; ProfileStorage.currentID = AccountProfile.guest.id
        world.time += 3600
        await lock.appBecameActive()
        XCTAssertEqual(world.requests, 2)
        XCTAssertNil(lock.snapshot())
    }

    /// A book added to a free place must not look closed until the app comes to the front the next time.
    func testABookThatHasJustTakenAPlaceIsAskedAboutAtOnce() async {
        let lock = lock()
        reply = .answer(allowance(premium: false, placesLeft: 3))
        await lock.appBecameActive()
        XCTAssertEqual(lock.state(of: "lalka"), .premiumEnded)

        reply = .answer(allowance(premium: false, free: ["lalka"], placesLeft: 2))
        world.time += 60
        await lock.placeTaken()
        XCTAssertEqual(world.requests, 2, "The pause between requests does not hold this one")
        XCTAssertEqual(lock.state(of: "lalka"), .open)

        world.session = nil; ProfileStorage.currentID = AccountProfile.guest.id
        await lock.placeTaken()
        XCTAssertEqual(world.requests, 2, "A guest asks nothing")
    }
}

/// "Keep this book for free" on the Premium page.
@MainActor final class KeepCatalogBookTests: XCTestCase {
    private struct NoStore: PurchaseStore {
        func plans(_ ids: [String]) async throws -> [PremiumPlan] { [] }
        func buy(_ id: String, account: UUID) async throws -> PurchaseOutcome { .cancelled }
        func owned() async -> [StorePurchase] { [] }
        func updates() -> AsyncStream<StorePurchase> { AsyncStream { $0.finish() } }
        func sync() async throws { }
    }
    private final class Backend: @unchecked Sendable {
        private let state = NSLock()
        private var values: (kept: [String], requests: [String], failure: (any Error)?) = ([], [], nil)
        var kept: [String] { state.withLock { values.kept } }
        var requests: [String] { state.withLock { values.requests } }
        var failure: (any Error)? { get { state.withLock { values.failure } } set { state.withLock { values.failure = newValue } } }
        var allowance: LibraryAllowance {
            let kept = kept
            return .init(premium: false, premiumExpiresAt: nil, catalogBooks: .init(limit: 3, used: 1 + kept.count, remaining: 2 - kept.count),
                         personalBooks: .init(limit: 3, used: 0, remaining: 3), freeCatalogBooks: ["antek"] + kept)
        }
        func keep(_ id: String) throws {
            try state.withLock {
                values.requests.append(id)
                if let failure = values.failure { throw failure }
                if !values.kept.contains(id) { values.kept.append(id) }
            }
        }
    }

    private let profile = AccountProfile.account(.google, subject: "keep", email: nil, name: nil).id
    private var openProfile = ""

    override func setUp() async throws { openProfile = ProfileStorage.currentID; ProfileStorage.currentID = profile }
    override func tearDown() async throws { ProfileStorage.currentID = openProfile }

    /// The model with a backend whose every answer reaches the lock, as the service's do.
    private func model(_ backend: Backend, _ lock: CatalogBookLock) -> PremiumModel {
        PremiumModel(store: NoStore(), backend: PremiumBackend(signedIn: { true }, allowance: {
            let value = backend.allowance
            await lock.record(value, for: await lock.owner())
            return value
        }, activate: { _ in backend.allowance }, keep: { try backend.keep($0) }))
    }

    func testKeepingABookTakesAFreePlaceAndTheBookOpens() async {
        let profile = profile, backend = Backend()
        let lock = CatalogBookLock(store: .memory(), whose: { profile }, refresh: { })
        let model = model(backend, lock)
        await model.load()
        XCTAssertEqual(lock.state(of: "lalka"), .premiumEnded)
        XCTAssertEqual(model.allowance?.catalogBooks.remaining, 2)

        let kept = await model.keep("lalka")

        XCTAssertTrue(kept)
        XCTAssertEqual(backend.requests, ["lalka"], "The request that adds a catalog book, and nothing is downloaded")
        XCTAssertEqual(model.allowance?.catalogBooks.remaining, 1)
        XCTAssertNil(model.message)
        XCTAssertEqual(lock.state(of: "lalka"), .open)
        XCTAssertEqual(lock.state(of: "faraon"), .premiumEnded, "Only the book that took the place")
        XCTAssertFalse(model.busy)
    }

    func testARefusedPlaceIsExplainedAndTheBookStaysClosed() async {
        useInterfaceLanguage("en")
        let profile = profile, backend = Backend()
        let lock = CatalogBookLock(store: .memory(), whose: { profile }, refresh: { })
        let model = model(backend, lock)
        await model.load()
        for (failure, text) in [(LibraryLimit.catalogBooks as any Error, "You have added all your free catalog books. Deleting a book does not free a place."),
                                (URLError(.notConnectedToInternet), URLError(.notConnectedToInternet).interfaceText)] {
            backend.failure = failure
            let kept = await model.keep("lalka")
            XCTAssertFalse(kept)
            XCTAssertEqual(model.message, text)
            XCTAssertEqual(lock.state(of: "lalka"), .premiumEnded)
            XCTAssertFalse(model.busy)
        }
    }
}
