import Foundation
import Observation
import SwiftData
import Translation

@MainActor @Observable
final class DictionaryTranslationCoordinator {
    struct Job: Equatable {
        let id: UUID
        let text: String
        let source: String
        let target: String
        let revision: Int
        var allowsPreparation = true
    }

    var configuration: TranslationSession.Configuration?
    private(set) var currentJob: Job?
    private var queued: [UUID] = []
    private var recoveredIDs: Set<UUID> = []
    private var modelContext: ModelContext?
    private var attemptedPreparationPairs: Set<String> = []
    private let availability: Availability

    typealias Availability = @Sendable (_ source: String, _ target: String) async -> LanguageAvailability.Status

    init(availability: @escaping Availability = { source, target in
        await LanguageAvailability().status(from: Locale.Language(identifier: source), to: Locale.Language(identifier: target))
    }) {
        self.availability = availability
    }

    func enqueue(_ entry: DictionaryEntry, context: ModelContext) {
        modelContext = context
        guard !entry.hasTranslation, entry.translationStatus != .unsupported else { return }
        let activeIsCurrentRevision = currentJob?.id == entry.id && currentJob?.revision == entry.translationRevision
        if !activeIsCurrentRevision, !queued.contains(entry.id) { queued.append(entry.id) }
        startNext(context: context)
    }

    func retry(_ entry: DictionaryEntry, context: ModelContext) {
        recoveredIDs.remove(entry.id)
        attemptedPreparationPairs.remove("\(entry.sourceLanguageCode)>\(entry.targetLanguageCode)")
        entry.translationRevision += 1
        entry.translationErrorCode = nil
        entry.translationStatus = .pending
        try? context.save()
        enqueue(entry, context: context)
    }

    func force(_ entry: DictionaryEntry, context: ModelContext) throws {
        modelContext = context
        let previous = (entry.translationText, entry.translationOriginRaw, entry.translationStatusRaw,
                        entry.translationErrorCode, entry.translationUpdatedAt, entry.translationRevision)
        entry.translationText = nil
        entry.translationOrigin = nil
        entry.translationStatus = .translating
        entry.translationErrorCode = nil
        entry.translationUpdatedAt = nil
        entry.translationRevision += 1
        do {
            try context.save()
        } catch {
            (entry.translationText, entry.translationOriginRaw, entry.translationStatusRaw,
             entry.translationErrorCode, entry.translationUpdatedAt, entry.translationRevision) = previous
            throw error
        }

        recoveredIDs.remove(entry.id)
        attemptedPreparationPairs.remove("\(entry.sourceLanguageCode)>\(entry.targetLanguageCode)")
        queued.removeAll { $0 == entry.id }
        queued.insert(entry.id, at: 0)
        if let active = currentJob, active.id == entry.id { finish(active) }
        else { startNext(context: context) }
    }

    /// When a profile opens: entries of local books get their `localSourceItemID`, jobs cut off by the end of the
    /// process go back to `pending`, and this device is asked again about every phrase that only its last answer keeps
    /// without a translation. A `failed` one waits for its button.
    func recover(context: ModelContext) async {
        modelContext = context
        guard let entries = try? context.fetch(FetchDescriptor<DictionaryEntry>()) else { return }
        let localItemIDs = Set((try? context.fetch(FetchDescriptor<LearningItem>()).map(\.id)) ?? [])
        for entry in entries where entry.localSourceItemID == nil && localItemIDs.contains(entry.sourceItemID) {
            entry.localSourceItemID = entry.sourceItemID
        }
        for entry in entries where entry.translationStatus == .translating {
            entry.translationStatus = .pending
        }
        try? context.save()
        for entry in entries where Self.isWaiting(entry) {
            let status = await availability(entry.sourceLanguageCode, entry.targetLanguageCode)
            guard entry.modelContext != nil, Self.isWaiting(entry) else { continue }
            entry.translationErrorCode = status == .unsupported ? Self.unsupportedPair : nil
            switch status {
            case .installed: entry.translationStatus = .pending
            case .unsupported: entry.translationStatus = .unsupported
            default: entry.translationStatus = .needsDownload
            }
            try? context.save()
            guard status == .installed else { continue }
            recoveredIDs.insert(entry.id)
            enqueue(entry, context: context)
        }
    }

    private static func isWaiting(_ entry: DictionaryEntry) -> Bool {
        !entry.hasTranslation && [.pending, .needsDownload, .unsupported].contains(entry.translationStatus)
    }

    private static let unsupportedPair = "unsupportedLanguagePair"

    /// A pack of the pair arrived: every phrase of the pair still without a translation is retried, not only the one
    /// whose page started the download. What an entry says (`unsupported`, `failed`) dates from before the pack.
    func languagePackInstalled(source: String, target: String, context: ModelContext) {
        let pair = [SourceLanguage.canonical(source), SourceLanguage.canonical(target)]
        guard let entries = try? context.fetch(FetchDescriptor<DictionaryEntry>()) else { return }
        for entry in entries where !entry.hasTranslation && entry.translationStatus != .translating
            && [SourceLanguage.canonical(entry.sourceLanguageCode), SourceLanguage.canonical(entry.targetLanguageCode)] == pair {
            retry(entry, context: context)
        }
    }

    func cancel(_ id: UUID) { queued.removeAll { $0 == id } }

    nonisolated func perform(session: TranslationSession) async {
        guard let job = await activeJob() else { return }
        do {
            let status = await availability(job.source, job.target)
            switch status {
            case .unsupported:
                await markUnsupported(job)
                return
            case .supported:
                guard await markNeedsDownload(job) else { return }
                guard job.allowsPreparation else { await finish(job); return }
                guard await beginPreparation(job) else { return }
                try await session.prepareTranslation()
            case .installed:
                break
            @unknown default:
                await fail(job, code: "unknownLanguageAvailability", keepNeedsDownload: false)
                return
            }
            guard await markTranslating(job) else { return }
            if status == .supported { await packInstalled(for: job) }
            let response = try await session.translate(job.text)
            let translated = response.targetText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !translated.isEmpty else { throw TranslationWorkerError.emptyResult }
            await complete(job, translation: translated)
        } catch is CancellationError {
            await cancel(job)
        } catch {
            await fail(job, code: String(describing: error), keepNeedsDownload: true)
        }
    }

    private func packInstalled(for job: Job) {
        guard let modelContext else { return }
        languagePackInstalled(source: job.source, target: job.target, context: modelContext)
    }

    private func activeJob() -> Job? {
        guard let job = currentJob else { return nil }
        guard let context = modelContext,
              let entry = fetch(job.id, context: context), entry.translationRevision == job.revision else {
            finish(job)
            return nil
        }
        return job
    }

    private func markUnsupported(_ job: Job) {
        guard let entry = currentEntry(for: job) else { finish(job); return }
        entry.translationStatus = .unsupported
        entry.translationErrorCode = Self.unsupportedPair
        saveAndFinish(job)
    }

    private func markNeedsDownload(_ job: Job) -> Bool {
        guard let entry = currentEntry(for: job) else { finish(job); return false }
        entry.translationStatus = .needsDownload
        try? modelContext?.save()
        return true
    }

    private func beginPreparation(_ job: Job) -> Bool {
        let pair = "\(job.source)>\(job.target)"
        guard attemptedPreparationPairs.insert(pair).inserted else {
            finish(job)
            return false
        }
        return true
    }

    private func markTranslating(_ job: Job) -> Bool {
        guard let entry = currentEntry(for: job), entry.translationOrigin != .manual,
              entry.translationOrigin != .imported else { finish(job); return false }
        entry.translationStatus = .translating
        try? modelContext?.save()
        return true
    }

    private func complete(_ job: Job, translation: String) {
        guard let entry = currentEntry(for: job), entry.translationOrigin != .manual,
              entry.translationOrigin != .imported else { finish(job); return }
        entry.translationText = translation
        entry.translationOrigin = .apple
        entry.translationUpdatedAt = .now
        entry.translationErrorCode = nil
        entry.translationStatus = .ready
        saveAndFinish(job)
    }

    private func cancel(_ job: Job) {
        guard let entry = currentEntry(for: job) else { finish(job); return }
        entry.translationStatus = .pending
        saveAndFinish(job)
    }

    private func fail(_ job: Job, code: String, keepNeedsDownload: Bool) {
        guard let entry = currentEntry(for: job) else { finish(job); return }
        if !keepNeedsDownload || entry.translationStatus != .needsDownload { entry.translationStatus = .failed }
        entry.translationErrorCode = code
        saveAndFinish(job)
    }

    private func currentEntry(for job: Job) -> DictionaryEntry? {
        guard currentJob == job, let context = modelContext,
              let entry = fetch(job.id, context: context), entry.translationRevision == job.revision else { return nil }
        return entry
    }

    private func saveAndFinish(_ job: Job) {
        try? modelContext?.save()
        finish(job)
    }

    private func startNext(context: ModelContext) {
        guard currentJob == nil else { return }
        while !queued.isEmpty {
            let id = queued.removeFirst()
            guard let entry = fetch(id, context: context), !entry.hasTranslation,
                  entry.translationStatus != .unsupported else { continue }
            let job = Job(id: id, text: entry.text, source: entry.sourceLanguageCode,
                          target: entry.targetLanguageCode, revision: entry.translationRevision,
                          allowsPreparation: !recoveredIDs.contains(id))
            currentJob = job
            configuration = TranslationConfiguration.next(previous: configuration,
                                                          source: job.source, target: job.target)
            return
        }
    }

    private func finish(_ job: Job) {
        guard currentJob == job else { return }
        currentJob = nil
        configuration = nil
        Task { @MainActor in
            await Task.yield()
            if let context = self.modelContext { self.startNext(context: context) }
        }
    }

    private func fetch(_ id: UUID, context: ModelContext) -> DictionaryEntry? {
        var descriptor = FetchDescriptor<DictionaryEntry>(predicate: #Predicate { $0.id == id })
        descriptor.fetchLimit = 1
        return try? context.fetch(descriptor).first
    }
}

enum TranslationConfiguration {
    static func next(previous: TranslationSession.Configuration?, source: String,
                     target: String) -> TranslationSession.Configuration {
        let sourceLanguage = Locale.Language(identifier: source)
        let targetLanguage = Locale.Language(identifier: target)
        if var previous, previous.source == sourceLanguage, previous.target == targetLanguage {
            previous.invalidate()
            return previous
        }
        if #available(iOS 26.4, *) {
            return TranslationSession.Configuration(source: sourceLanguage, target: targetLanguage,
                                                    preferredStrategy: .highFidelity)
        }
        return TranslationSession.Configuration(source: sourceLanguage, target: targetLanguage)
    }
}


private enum TranslationWorkerError: Error { case emptyResult }
