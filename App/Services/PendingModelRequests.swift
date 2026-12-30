import CryptoKit
import Foundation

/// The idempotency keys of model requests whose outcome this device never learned: the app was closed, the request was cancelled
/// or the network failed after the backend had charged for it. The same request sent again carries the same key, so the backend
/// returns the first answer instead of charging twice. Only a digest of the request is stored, not its text.
struct PendingModelRequests: @unchecked Sendable {
    /// The backend keeps a request for 24 hours.
    static let lifetime: TimeInterval = 20 * 3600
    static let limit = 50
    private static let storageKey = "model-requests.pending"

    /// `UserDefaults` is safe to use from any thread. `nil` keeps nothing.
    private let defaults: UserDefaults?
    private let now: @Sendable () -> Date

    init(defaults: UserDefaults?, now: @escaping @Sendable () -> Date = { .now }) {
        self.defaults = defaults
        self.now = now
    }

    private struct Entry: Codable { let key: UUID; let date: Date }

    static func id(path: String, body: Data) -> String {
        SHA256.hash(data: Data(path.utf8) + [0] + body).map { String(format: "%02x", $0) }.joined()
    }

    func key(for id: String) -> UUID? { entries()[id]?.key }

    func remember(_ key: UUID, for id: String) {
        var entries = entries()
        entries[id] = Entry(key: key, date: now())
        for extra in entries.sorted(by: { $0.value.date > $1.value.date }).dropFirst(Self.limit) { entries[extra.key] = nil }
        save(entries)
    }

    func forget(_ id: String) {
        var entries = entries()
        guard entries.removeValue(forKey: id) != nil else { return }
        save(entries)
    }

    private func entries() -> [String: Entry] {
        guard let data = defaults?.data(forKey: Self.storageKey),
              let entries = try? JSONDecoder().decode([String: Entry].self, from: data) else { return [:] }
        let oldest = now().addingTimeInterval(-Self.lifetime)
        return entries.filter { $0.value.date > oldest }
    }

    private func save(_ entries: [String: Entry]) {
        defaults?.set(try? JSONEncoder().encode(entries), forKey: Self.storageKey)
    }
}
