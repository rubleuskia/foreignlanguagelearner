import Foundation
import Observation

/// Closes the catalog books that came with Premium once Premium has ended, also without a connection. It keeps what the
/// backend last said (`PremiumSnapshot`) for the open profile, takes every new answer, and decides when a book is opened
/// (`BookReadingView`). The rule itself is `CatalogBookAccess.state`.
@MainActor @Observable
final class CatalogBookLock {
    static let shared: CatalogBookLock = {
        #if DEBUG
        // The stub backend answers for whoever is on screen, and nothing of it stays on the device.
        if PremiumUIFixture.enabled { return CatalogBookLock(store: .memory(), whose: { ProfileStorage.currentID }) }
        #endif
        return CatalogBookLock()
    }()

    /// Between two requests made only because the app came to the front.
    static let pause = 10 * 60

    private let store: PremiumSnapshotStore
    private let whose: @Sendable () async -> String?
    private let refresh: @MainActor @Sendable () async -> Void
    private let now: @Sendable () -> Int
    private let timeout: Duration
    /// Redraws the screens that show a lock.
    private var revision = 0
    /// The snapshot of one profile at a time: another profile reads its own from the store.
    @ObservationIgnored private var held: (profile: String, snapshot: PremiumSnapshot?)?
    @ObservationIgnored private var asked: [String: Int] = [:]

    /// - Parameters:
    ///   - whose: the profile the backend answers for now; `nil` for a guest and while the account changes.
    ///   - refresh: asks the backend for the allowance; its answer comes back through `record`.
    ///   - timeout: how long the opening of a closed book waits for that answer.
    init(store: PremiumSnapshotStore = .files(), whose: @escaping @Sendable () async -> String? = CatalogBookLock.sessionProfile,
         refresh: @escaping @MainActor @Sendable () async -> Void = { await PremiumModel.shared.refresh() },
         now: @escaping @Sendable () -> Int = { Int(Date().timeIntervalSince1970) }, timeout: Duration = .seconds(5)) {
        self.store = store; self.whose = whose; self.refresh = refresh; self.now = now; self.timeout = timeout
    }

    /// The open profile, when the cloud session on this device belongs to it. During a sign-in the session is already the new
    /// account's while the previous profile is still on screen: then nobody owns the answer, and it is not kept.
    static let sessionProfile: @Sendable () async -> String? = {
        guard let subject = ((try? await AccountSession.shared.credentialsSnapshot()) ?? nil)?.subject else { return nil }
        let profile = ProfileStorage.currentID
        let owns = SignInProvider.allCases.contains { AccountProfile.account($0, subject: subject, email: nil, name: nil).id == profile }
        return owns ? profile : nil
    }

    /// Asked before a request for the allowance; the answer goes to `record` with it.
    func owner() async -> String? { await whose() }

    func snapshot(of profile: String = ProfileStorage.currentID) -> PremiumSnapshot? {
        _ = revision
        if let held, held.profile == profile { return held.snapshot }
        let value = store.load(profile)
        held = (profile, value)
        return value
    }

    /// For the library: whether the book would open now. Opening it goes through `admit`.
    func state(of catalogID: String?) -> CatalogBookAccess {
        CatalogBookAccess.state(catalogID: catalogID, snapshot: snapshot(), now: now())
    }

    /// Every `library` answer of the backend passes here (`GET /v1/me`, a purchase): it replaces the snapshot of the profile
    /// that asked. An operator has no `library`, and so no snapshot. `owner` is `owner()` from before the request; an answer
    /// that arrives after the account has changed belongs to nobody.
    func record(_ allowance: LibraryAllowance?, for owner: String?) async {
        guard let owner, await whose() == owner else { return }
        let time = now()
        set(allowance.map { PremiumSnapshot($0, at: time) }, profile: owner)
        asked[owner] = time
    }

    /// When the app comes to the front: the clock moves on, and a signed-in account asks about its Premium again, at most
    /// once in `pause`.
    func appBecameActive() async {
        let profile = ProfileStorage.currentID
        advanceClock(of: profile)
        guard await whose() == profile else { return }
        let time = now()
        if let last = asked[profile], (0..<Self.pause).contains(time - last) { return }
        asked[profile] = time
        await refresh()
    }

    /// A catalog book has just taken a place (`POST /v1/catalog/books/{id}/import`), so the next answer names it among the
    /// free ones. Without that answer the new book would look closed in the library until the app comes to the front again.
    func placeTaken() async {
        let profile = ProfileStorage.currentID
        guard await whose() == profile else { return }
        asked[profile] = now()
        await refresh()
    }

    /// Decides whether a book opens now. A book that would stay closed asks the backend first, for at most `timeout`:
    /// Premium may have been renewed, or the place may have become free. Without an answer the stored decision stands.
    func admit(_ catalogID: String?) async -> CatalogBookAccess {
        guard catalogID != nil else { return .open }
        let profile = ProfileStorage.currentID
        advanceClock(of: profile)
        let stored = state(of: catalogID)
        guard stored != .open, await whose() == profile else { return stored }
        asked[profile] = now()
        await answer(within: timeout)
        return ProfileStorage.currentID == profile ? state(of: catalogID) : stored
    }

    private func advanceClock(of profile: String) {
        let time = now()
        guard var value = snapshot(of: profile), time > value.clock else { return }
        value.clock = time
        set(value, profile: profile)
    }

    private func set(_ value: PremiumSnapshot?, profile: String) {
        store.save(value, profile)
        held = (profile, value)
        revision += 1
    }

    /// A request that outlives the wait still ends by itself, and its answer is kept.
    private func answer(within timeout: Duration) async {
        let (answers, signal) = AsyncStream<Void>.makeStream()
        let refresh = refresh
        Task { await refresh(); signal.yield() }
        let timer = Task { try? await Task.sleep(for: timeout); signal.yield() }
        for await _ in answers { break }
        timer.cancel()
    }
}
