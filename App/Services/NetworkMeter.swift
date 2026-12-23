import Foundation
import Network

/// Whether the current network path is unmetered (Wi‑Fi, wired), for work the reader only does for free.
final class NetworkMeter: Sendable {
    static let shared = NetworkMeter()

    private let monitor = NWPathMonitor()
    private let lock = NSLock()
    nonisolated(unsafe) private var current: NWPath?

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            lock.lock(); current = path; lock.unlock()
        }
        monitor.start(queue: DispatchQueue(label: "network-meter"))
    }

    /// `true` until the first path update, so a reader opened offline is not refused by a stale value.
    var isUnmetered: Bool {
        lock.lock(); defer { lock.unlock() }
        guard let current else { return true }
        return current.status == .satisfied && !current.isExpensive && !current.isConstrained
    }
}
