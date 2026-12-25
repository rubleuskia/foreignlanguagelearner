import Foundation
import Observation

/// The finished book of a synchronization on its way to the import screen. Belongs to the row that shows the request: when
/// its page is left, the download stops and nothing of the book stays behind.
@MainActor @Observable final class CloudResultDownload {
    /// A file in the temporary directory, deleted with the last reference to it.
    final class Archive: Identifiable, Sendable {
        let id = UUID()
        let url: URL
        init(url: URL) { self.url = url }
        deinit { try? FileManager.default.removeItem(at: url) }
    }

    private(set) var running = false
    private(set) var error: String?
    /// Arrived; the import screen shows it and gives it up when it closes.
    var archive: Archive?
    @ObservationIgnored private var task: Task<Void, Never>?

    func start(_ download: @escaping @Sendable () async throws -> URL) {
        guard !running else { return }
        running = true; error = nil
        task = Task { [weak self] in
            do {
                let archive = Archive(url: try await download())
                self?.archive = archive
            } catch where error.isCancellation { }
            catch { self?.error = error.interfaceText }
            self?.running = false
        }
    }

    deinit { task?.cancel() }
}
