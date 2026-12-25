import Foundation
import SwiftData

/// Reads of the open profile's store off the main actor: the backup, the statistics, the known words.
/// Each one keeps the store's files open, so a profile switch ends them before it touches those files.
@MainActor
enum ProfileStoreReads {
    private struct Work {
        let cancel: () -> Void
        let finished: () async -> Void
    }
    private static var running: [UUID: Work] = [:]

    /// Runs `read` on a context of its own. Cancelling the caller cancels the read, and a caller cancelled when the read
    /// had already ended gets no answer either: its screens and maybe its store are gone.
    static func run<Value: Sendable>(_ container: ModelContainer, priority: TaskPriority? = nil,
                                     _ read: @escaping @Sendable (ModelContext) throws -> Value) async throws -> Value {
        let task = Task.detached(priority: priority) {
            let context = ModelContext(container)
            context.autosaveEnabled = false
            return try read(context)
        }
        let id = UUID()
        running[id] = Work(cancel: { task.cancel() }, finished: { _ = await task.result })
        defer { running[id] = nil }
        let value = try await withTaskCancellationHandler(operation: { try await task.value }, onCancel: { task.cancel() })
        try Task.checkCancellation()
        return value
    }

    /// Cancels every running read and returns when all of them have ended.
    static func cancelAll() async {
        let works = Array(running.values)
        works.forEach { $0.cancel() }
        for work in works { await work.finished() }
    }
}
