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
        /// "Translate Again" for a phrase that has a translation: it stays until the new one is there.
        var replaces = false
    }

    var configuration: TranslationSession.Configuration?
    private(set) var currentJob: Job?
    /// How "Translate Again" goes for a phrase that has a translation. The entry itself stays `ready` with its old
    /// translation, so what the device answered (`needsDownload`, `failed`, `unsupported`) is only here, for its page.
    private(set) var replacements: [UUID: TranslationStatus] = [:]
    private var queued: [UUID] = []
    private var closed = false
    private var lastConfiguration: TranslationSession.Configuration?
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

    /// The profile closes: its store goes away while the device may still be answering, so nothing here touches it again.
    func close() {
        closed = true
        queued = []
        replacements = [:]
        currentJob = nil
        configuration = nil
        modelContext = nil
    }

    func enqueue(_ entry: DictionaryEntry, context: ModelContext) {
        guard !closed else { return }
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

    /// Translates the phrase before the ones that wait. A translation it has, automatic or the learner's own, is replaced
    /// only by a new one: the device may have no pack for the pair, and the old one would be lost for nothing.
    func force(_ entry: DictionaryEntry, context: ModelContext) throws {
        guard !closed else { return }
        modelContext = context
        let previous = (entry.translationStatusRaw, entry.translationErrorCode, entry.translationRevision)
        if !entry.hasTranslation {
            entry.translationStatus = .translating
            entry.translationErrorCode = nil
        }
        entry.translationRevision += 1
        do {
            try context.save()
        } catch {
            (entry.translationStatusRaw, entry.translationErrorCode, entry.translationRevision) = previous
            throw error
        }

        if entry.hasTranslation { replacements[entry.id] = .translating }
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
    ///
    /// The answers come first and the phrases are read again after them: the profile may close meanwhile, and a model of a
    /// closed store stops the app when it is read. Only what changed is written, in one go: every save reaches the queries
    /// of all screens, also of the ones of the profile closed just before, which the accessibility tree may still hold.
    func recover(context: ModelContext) async {
        guard !closed else { return }
        modelContext = context
        var answers: [LanguagePair: LanguageAvailability.Status] = [:]
        for pair in repairStoredEntries(context: context) {
            answers[pair] = await availability(pair.source, pair.target)
            guard !closed, !Task.isCancelled else { return }
        }
        guard !answers.isEmpty, let entries = try? context.fetch(FetchDescriptor<DictionaryEntry>()) else { return }
        var installed: [DictionaryEntry] = []
        for entry in entries where Self.isWaiting(entry) {
            guard let answer = answers[LanguagePair(entry)] else { continue }
            let status: TranslationStatus = switch answer {
            case .installed: .pending
            case .unsupported: .unsupported
            default: .needsDownload
            }
            let code = status == .unsupported ? Self.unsupportedPair : nil
            if entry.translationStatus != status { entry.translationStatus = status }
            if entry.translationErrorCode != code { entry.translationErrorCode = code }
            if answer == .installed { installed.append(entry) }
        }
        if context.hasChanges { try? context.save() }
        for entry in installed {
            recoveredIDs.insert(entry.id)
            enqueue(entry, context: context)
        }
    }

    private struct LanguagePair: Hashable {
        let source: String, target: String
        init(_ entry: DictionaryEntry) { source = entry.sourceLanguageCode; target = entry.targetLanguageCode }
    }

    /// The language pairs of the phrases that wait, once the entries are in order.
    private func repairStoredEntries(context: ModelContext) -> Set<LanguagePair> {
        guard let entries = try? context.fetch(FetchDescriptor<DictionaryEntry>()) else { return [] }
        let localItemIDs = Set((try? context.fetch(FetchDescriptor<LearningItem>()).map(\.id)) ?? [])
        for entry in entries where entry.localSourceItemID == nil && localItemIDs.contains(entry.sourceItemID) {
            entry.localSourceItemID = entry.sourceItemID
        }
        for entry in entries where entry.translationStatus == .translating {
            entry.translationStatus = .pending
        }
        if context.hasChanges { try? context.save() }
        return Set(entries.filter(Self.isWaiting).map(LanguagePair.init))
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

    func cancel(_ id: UUID) {
        queued.removeAll { $0 == id }
        replacements[id] = nil
    }

    /// The page that showed why there is no new translation is closed.
    func forgetFailedReplacement(_ id: UUID) {
        if currentJob?.id != id, !queued.contains(id) { replacements[id] = nil }
    }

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
        if job.replaces { replacements[job.id] = .unsupported; finish(job); return }
        entry.translationStatus = .unsupported
        entry.translationErrorCode = Self.unsupportedPair
        saveAndFinish(job)
    }

    private func markNeedsDownload(_ job: Job) -> Bool {
        guard let entry = currentEntry(for: job) else { finish(job); return false }
        if job.replaces { replacements[job.id] = .needsDownload; return true }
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
        guard let entry = currentEntry(for: job), job.replaces || !Self.isOwn(entry) else { finish(job); return false }
        if job.replaces { replacements[job.id] = .translating; return true }
        entry.translationStatus = .translating
        try? modelContext?.save()
        return true
    }

    private func complete(_ job: Job, translation: String) {
        guard let entry = currentEntry(for: job), job.replaces || !Self.isOwn(entry) else { finish(job); return }
        entry.translationText = translation
        entry.translationOrigin = .apple
        entry.translationUpdatedAt = .now
        entry.translationErrorCode = nil
        entry.translationStatus = .ready
        saveAndFinish(job)
    }

    private func cancel(_ job: Job) {
        guard let entry = currentEntry(for: job) else { finish(job); return }
        // The screen that ran the job is gone; the next one goes on with it.
        if job.replaces { queued.insert(job.id, at: 0); finish(job); return }
        entry.translationStatus = .pending
        saveAndFinish(job)
    }

    private func fail(_ job: Job, code: String, keepNeedsDownload: Bool) {
        guard let entry = currentEntry(for: job) else { finish(job); return }
        if job.replaces {
            if !keepNeedsDownload || replacements[job.id] != .needsDownload { replacements[job.id] = .failed }
            finish(job)
            return
        }
        if !keepNeedsDownload || entry.translationStatus != .needsDownload { entry.translationStatus = .failed }
        entry.translationErrorCode = code
        saveAndFinish(job)
    }

    /// Typed or brought by the learner: an automatic translation never replaces it unasked.
    private static func isOwn(_ entry: DictionaryEntry) -> Bool {
        entry.translationOrigin == .manual || entry.translationOrigin == .imported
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
            guard let entry = fetch(id, context: context) else { continue }
            let replaces = entry.hasTranslation && replacements[id] != nil
            guard replaces || (!entry.hasTranslation && entry.translationStatus != .unsupported) else { continue }
            let job = Job(id: id, text: entry.text, source: entry.sourceLanguageCode,
                          target: entry.targetLanguageCode, revision: entry.translationRevision,
                          allowsPreparation: !recoveredIDs.contains(id), replaces: replaces)
            currentJob = job
            // Made from the last one, not from `configuration`, which `finish` has just cleared: SwiftUI may never see that
            // `nil`, and to it an equal configuration is the same one, so the next phrase of the pair would wait forever.
            lastConfiguration = TranslationConfiguration.next(previous: lastConfiguration,
                                                              source: job.source, target: job.target)
            configuration = lastConfiguration
            return
        }
    }

    private func finish(_ job: Job) {
        guard currentJob == job else { return }
        currentJob = nil
        configuration = nil
        if replacements[job.id] == .translating, !queued.contains(job.id) { replacements[job.id] = nil }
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
