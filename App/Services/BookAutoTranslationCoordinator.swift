import Foundation
import Observation
import SwiftData

enum BookSentenceRanges {
    /// Punctuation is authoritative: linguistic sentence tokenizers can merge dialogue
    /// across ellipses, while subtitle/newline boundaries can split an actual sentence.
    static func ranges(in text: String) -> [NSRange] {
        let source = text as NSString
        var result: [NSRange] = []
        func append(from start: Int, to end: Int) {
            guard end > start else { return }
            let raw = NSRange(location: start, length: end - start)
            let piece = source.substring(with: raw) as NSString
            let first = piece.rangeOfCharacter(from: .whitespacesAndNewlines.inverted)
            let last = piece.rangeOfCharacter(from: .whitespacesAndNewlines.inverted, options: .backwards)
            if first.location != NSNotFound {
                result.append(NSRange(location: raw.location + first.location,
                                      length: NSMaxRange(last) - first.location))
            }
        }
        var start = 0, cursor = 0
        while cursor < source.length {
            guard isEnding(source.character(at: cursor)) else { cursor += 1; continue }
            var end = cursor + 1
            // Keep ?!, !..., ellipses and closing quotes with the preceding sentence.
            while end < source.length,
                  isEnding(source.character(at: end)) || isClosing(source.character(at: end)) { end += 1 }
            append(from: start, to: end)
            start = end; cursor = end
        }
        append(from: start, to: source.length)
        return result
    }

    /// The sentence that contains the start of `range`, or the first one it touches.
    static func sentence(containing range: NSRange, in ranges: [NSRange]) -> NSRange? {
        ranges.first { NSLocationInRange(range.location, $0) } ?? ranges.first { NSIntersectionRange($0, range).length > 0 }
    }

    private static func isEnding(_ value: unichar) -> Bool {
        [0x002E, 0x0021, 0x003F, 0x2026, 0x3002, 0xFF01, 0xFF1F, 0x061F, 0x0964, 0x0965].contains(value)
    }

    private static func isClosing(_ value: unichar) -> Bool {
        [0x0022, 0x0027, 0x0029, 0x005D, 0x007D, 0x00BB, 0x2019, 0x201D, 0x300D, 0x300F].contains(value)
    }
}

/// One serial worker per open reader. Page changes snapshot eligibility before any result
/// changes vocabulary; jobs retain their own source identity when audio advances pages.
/// The parallel-text mode is remembered per book (`ParallelTextSettings`); the options are device-wide.
@MainActor @Observable final class BookAutoTranslationCoordinator {
    private struct Source: Equatable {
        let itemID: UUID
        let scope: String
        let digest: String
        let language: String
    }
    private struct Environment {
        let item: LearningItem
        let text: String
        let source: Source
        let vocabulary: ReadingVocabularyStore
        let context: ModelContext
        let service: any ContextAnalysisServing
    }
    private struct Job {
        let id: String
        let environment: Environment
        let itemRevision: String
        let range: NSRange
        let text: String
        let words: Set<String>
        /// A visible sentence marks its new words learnt; a sentence translated ahead only fills the cache.
        let learns: Bool
        var cacheKey: String {
            SentenceTranslation.key(text: text, sourceLanguage: environment.source.language, targetLanguage: "ru")
        }
    }
    private struct Failure {
        let job: Job
        let message: String
    }

    private(set) var mode: ParallelTextMode = .off
    /// Translating right now: the mode translates and the reader shows pages.
    private(set) var enabled = false
    private(set) var options = ParallelTextSettings.Options()
    private(set) var translations: [TranslatedBookSentence] = []
    private(set) var retainedNewForms: Set<String> = []
    private(set) var revision = 0
    /// Changes when the visible page's translations are complete (or restored), so the pager lays the
    /// pages out once per page rather than once per sentence.
    private(set) var layoutRevision = 0
    var showBlockedPopup = false
    private var itemID: UUID?
    private var isOpen = false
    private var visibleRange: NSRange?
    private var lookaheadRanges: [NSRange] = []
    private var processedVisit = false
    private var queue: [Job] = []
    private var activeJob: Job?
    private var failures: [Failure] = []
    private var storageError: String?
    private var layoutDirty = false
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored var networkIsUnmetered: () -> Bool
    @ObservationIgnored private var environment: Environment?
    @ObservationIgnored private var sentenceRanges: [NSRange] = []
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var generation = UUID()

    init(defaults: UserDefaults = .standard, networkIsUnmetered: @escaping () -> Bool = { NetworkMeter.shared.isUnmetered }) {
        self.defaults = defaults
        self.networkIsUnmetered = networkIsUnmetered
    }

    var pendingCount: Int {
        (queue + (activeJob.map { [$0] } ?? [])).filter { isVisible($0) }.count
    }
    var blocksManualTurn: Bool { enabled && pendingCount > 0 }
    var errorMessage: String? { storageError ?? failures.first(where: { isVisible($0.job) })?.message }

    func open(itemID: UUID) {
        guard !isOpen || self.itemID != itemID else { return }
        self.itemID = itemID; isOpen = true
        mode = ParallelTextSettings.mode(for: itemID, defaults: defaults)
        options = ParallelTextSettings.Options.current(defaults)
        enabled = false
    }

    func close() {
        cancelWork()
        isOpen = false; enabled = false; environment = nil; visibleRange = nil; lookaheadRanges = []
        retainedNewForms = []; processedVisit = false
    }

    /// The mode is saved for this book; translation starts at once when a page is visible.
    func setMode(_ value: ParallelTextMode) {
        guard value != mode else { return }
        mode = value
        if let itemID { ParallelTextSettings.setMode(value, for: itemID, defaults: defaults) }
        if value.translates, visibleRange != nil {
            enabled = true
            processedVisit = false
            processVisiblePage()
        } else if !value.translates {
            enabled = false
            cancelWork()
        }
        layoutRevision += 1
    }

    /// The options are device-wide: they are saved with the other reader preferences.
    func setOptions(_ value: ParallelTextSettings.Options) {
        guard value != options else { return }
        let broadened = (options.onlyNewWords && !value.onlyNewWords) || (!options.prefetch && value.prefetch)
        options = value
        defaults.set(value.onlyNewWords, forKey: ParallelTextSettings.onlyNewWordsKey)
        defaults.set(value.audioFirst, forKey: ParallelTextSettings.audioFirstKey)
        defaults.set(value.prefetch, forKey: ParallelTextSettings.prefetchKey)
        if broadened, enabled { processedVisit = false; processVisiblePage() }
    }

    /// Vertical scrolling has no pages: translation pauses until the reader shows pages again.
    func leavePages() {
        enabled = false
        cancelWork()
        retainedNewForms = []; visibleRange = nil; lookaheadRanges = []; processedVisit = false
        revision += 1
    }

    func pageVisible(_ range: NSRange, document: TranscriptDocument, item: LearningItem,
                     scope: String, vocabulary: ReadingVocabularyStore,
                     context: ModelContext, service: any ContextAnalysisServing, newVisit: Bool = true,
                     lookahead: [NSRange] = []) {
        open(itemID: item.id)
        let previous = environment
        let sameText = previous?.text == document.text
        let source = Source(itemID: item.id, scope: scope,
                            digest: sameText ? previous!.source.digest : SentenceTranslation.digest(document.text),
                            language: SourceLanguage.canonical(item.sourceLanguageCode))
        let changed = previous?.source != source
        environment = Environment(item: item, text: document.text, source: source,
                                  vocabulary: vocabulary, context: context, service: service)
        if changed {
            sentenceRanges = BookSentenceRanges.ranges(in: document.text)
            translations = []; failures = []; storageError = nil
            restoreTranslations()
        }
        if range.length == 0, !changed, visibleRange != nil { return }
        if range.length > 0 { enabled = mode.translates }
        lookaheadRanges = lookahead
        if changed || range != visibleRange {
            visibleRange = range; processedVisit = false
            if changed || newVisit { retainedNewForms = [] }
            revision += 1
        }
        processVisiblePage()
    }

    /// Vocabulary readiness can arrive after the initial layout.
    func refresh() { processVisiblePage() }

    func retainedForms(on range: NSRange) -> Set<String> {
        range == visibleRange ? retainedNewForms : []
    }

    func translation(at range: NSRange) -> TranslatedBookSentence? {
        translations.first { $0.range == range }
    }

    /// The sentence of the open document around `range`, for the dock's sentence actions.
    func sentence(containing range: NSRange) -> (range: NSRange, text: String)? {
        guard let environment, let sentence = BookSentenceRanges.sentence(containing: range, in: sentenceRanges) else { return nil }
        return (sentence, (environment.text as NSString).substring(with: sentence))
    }

    func retry() {
        if storageError != nil { storageError = nil; restoreTranslations() }
        guard enabled else { return }
        let retry = failures.filter { isVisible($0.job) }
        failures.removeAll { isVisible($0.job) }
        for failure in retry where !containsJob(failure.job.id) { queue.append(failure.job) }
        startWorker()
    }

    func requestManualTurn() -> Bool {
        guard blocksManualTurn else { return true }
        showBlockedPopup = true
        return false
    }

    private func isVisible(_ job: Job) -> Bool {
        guard let environment, let visibleRange else { return false }
        return job.environment.source == environment.source && NSIntersectionRange(job.range, visibleRange).length > 0
    }

    private func containsJob(_ id: String) -> Bool { activeJob?.id == id || queue.contains { $0.id == id } }

    private func processVisiblePage() {
        guard enabled, !processedVisit, let environment, let visibleRange,
              visibleRange.length > 0, environment.vocabulary.ready,
              NSMaxRange(visibleRange) <= environment.text.utf16.count else { return }
        processedVisit = true
        let source = environment.text as NSString
        let currentKnowledge = environment.vocabulary.forms(for: environment.source.language)
        let known = currentKnowledge.subtracting(retainedNewForms)
        do {
            retainedNewForms.formUnion(try VocabularyTokenizer.forms(in: source.substring(with: visibleRange)).subtracting(known))
            // Build the entire candidate set synchronously, before the worker can learn words.
            for range in sentenceRanges where NSIntersectionRange(range, visibleRange).length > 0 {
                let text = source.substring(with: range)
                if options.onlyNewWords {
                    let overlap = NSIntersectionRange(range, visibleRange)
                    guard !(try VocabularyTokenizer.forms(in: source.substring(with: overlap)).subtracting(known)).isEmpty else { continue }
                }
                let words = try VocabularyTokenizer.forms(in: text).subtracting(known)
                if options.onlyNewWords, words.isEmpty { continue }
                if words.isSubset(of: currentKnowledge), translations.contains(where: { $0.range == range }) { continue }
                let job = makeJob(range: range, text: text, words: words, learns: true, environment: environment)
                guard !failures.contains(where: { $0.job.id == job.id }) else { continue }
                if let index = queue.firstIndex(where: { $0.id == job.id }) {
                    // A sentence translated ahead is now visible: its words are learnt after all.
                    if !queue[index].learns { queue[index] = job }
                    continue
                }
                if let active = activeJob, active.id == job.id, active.learns { continue }
                queue.append(job)
            }
            prioritizeVisible(environment: environment)
            if options.prefetch, networkIsUnmetered() { queuePrefetch(environment: environment, source: source) }
            revision += 1
            startWorker()
        } catch { storageError = ContextAnalysisError.persistence.userMessage }
    }

    /// The visible page never waits for sentences translated ahead, and those for pages that are no longer
    /// next are not worth a request.
    private func prioritizeVisible(environment: Environment) {
        let ahead = queue.filter { job in
            !job.learns && job.environment.source == environment.source
                && lookaheadRanges.contains { NSIntersectionRange($0, job.range).length > 0 }
        }
        queue = queue.filter(\.learns) + ahead
    }

    /// Sentences of the next pages, after the visible ones. They never block a page turn, show no error
    /// and learn no words; a cached translation is reused when the page becomes visible.
    private func queuePrefetch(environment: Environment, source: NSString) {
        guard let visibleRange else { return }
        for ahead in lookaheadRanges {
            for range in sentenceRanges where NSIntersectionRange(range, ahead).length > 0
                && NSIntersectionRange(range, visibleRange).length == 0 {
                guard !translations.contains(where: { $0.range == range }) else { continue }
                let job = makeJob(range: range, text: source.substring(with: range), words: [], learns: false, environment: environment)
                guard !containsJob(job.id), !failures.contains(where: { $0.job.id == job.id }) else { continue }
                queue.append(job)
            }
        }
    }

    private func makeJob(range: NSRange, text: String, words: Set<String>, learns: Bool, environment: Environment) -> Job {
        let anchor = BookSentenceTranslation(itemID: environment.source.itemID, scope: environment.source.scope,
            documentDigest: environment.source.digest, range: range,
            translationKey: SentenceTranslation.key(text: text, sourceLanguage: environment.source.language, targetLanguage: "ru"))
        return Job(id: anchor.key, environment: environment, itemRevision: environment.item.resourceRevision,
                   range: range, text: text, words: words, learns: learns)
    }

    private func startWorker() {
        guard worker == nil, !queue.isEmpty, enabled else { return }
        let token = generation
        worker = Task { [weak self] in
            guard let self else { return }
            while self.generation == token, self.enabled, !self.queue.isEmpty {
                let job = self.queue.removeFirst()
                self.activeJob = job
                do {
                    let cached = try self.cached(job.cacheKey, context: job.environment.context)
                    let translation: String
                    if let cached { translation = cached.translation }
                    else {
                        var request = try ContextAnalysisRequestBuilder.build(.init(
                            subject: .preview(UUID()), revision: 1, expectedSelectedText: job.text,
                            context: .init(text: job.text, selection: NSRange(location: 0, length: job.text.utf16.count)),
                            sourceLanguage: job.environment.source.language, targetLanguage: "ru", translationOnly: true))
                        request.translationOnly = true
                        let result = try await job.environment.service.analyze(request)
                        translation = result.directTranslation.trimmingCharacters(in: .whitespacesAndNewlines)
                    }
                    // Providers may ignore cancellation; check the generation before touching storage.
                    guard self.generation == token, self.enabled, !Task.isCancelled else { break }
                    guard job.environment.item.modelContext != nil,
                          job.environment.item.resourceRevision == job.itemRevision,
                          SourceLanguage.canonical(job.environment.item.sourceLanguageCode) == job.environment.source.language
                    else { throw ContextAnalysisError.invalidContext }
                    guard !translation.isEmpty, translation.utf16.count <= ContextAnalysisLimits.maximumSentenceTranslationUTF16
                    else { throw ContextAnalysisError.invalidOutput }
                    try self.persist(job, translation: translation)
                } catch {
                    guard self.generation == token, self.enabled, !Task.isCancelled else { break }
                    let message = (error as? ContextAnalysisError) == .inputTooLarge
                        ? "This sentence is too long for automatic translation."
                        : (error as? ContextAnalysisError)?.userMessage ?? ContextAnalysisError.persistence.userMessage
                    // A sentence that failed ahead of time is simply asked for again when its page is visible.
                    if job.learns { self.failures.append(Failure(job: job, message: message)) }
                }
                self.activeJob = nil
                self.settleLayout()
            }
            if self.generation == token { self.activeJob = nil; self.worker = nil; self.settleLayout() }
        }
    }

    /// The pager lays the pages out again only once the visible page has nothing pending.
    private func settleLayout() {
        guard layoutDirty, pendingCount == 0 else { return }
        layoutDirty = false
        layoutRevision += 1
    }

    private func persist(_ job: Job, translation: String) throws {
        let context = job.environment.context
        let key = job.cacheKey
        let existing = try cached(key, context: context)
        let anchorID = job.id
        let anchorExists = try context.fetchCount(FetchDescriptor<BookSentenceTranslation>(predicate: #Predicate { $0.key == anchorID })) > 0
        let insert = {
            if existing == nil {
                context.insert(SentenceTranslation(text: job.text, sourceLanguage: job.environment.source.language,
                                                   targetLanguage: "ru", translation: translation))
            }
            if !anchorExists {
                context.insert(BookSentenceTranslation(itemID: job.environment.source.itemID, scope: job.environment.source.scope,
                    documentDigest: job.environment.source.digest, range: job.range, translationKey: key))
            }
        }
        if job.learns {
            try job.environment.vocabulary.learnTranslated(job.words, language: job.environment.source.language, context: context, insertTranslation: insert)
        } else {
            insert()
            do { try context.save() } catch { context.rollback(); throw error }
        }
        if environment?.source == job.environment.source {
            translations.removeAll { $0.range == job.range }
            translations.append(.init(range: job.range, text: job.text, translation: translation))
            translations.sort { $0.range.location < $1.range.location }
            revision += 1
            layoutDirty = true
        }
    }

    private func cached(_ key: String, context: ModelContext) throws -> SentenceTranslation? {
        var descriptor = FetchDescriptor<SentenceTranslation>(predicate: #Predicate { $0.key == key })
        descriptor.fetchLimit = 1
        return try context.fetch(descriptor).first
    }

    private func restoreTranslations() {
        guard let environment else { return }
        let id = environment.source.itemID, scope = environment.source.scope, digest = environment.source.digest
        do {
            let anchors = try environment.context.fetch(FetchDescriptor<BookSentenceTranslation>(predicate: #Predicate {
                $0.itemID == id && $0.scope == scope && $0.documentDigest == digest
            }))
            let source = environment.text as NSString
            let validRanges = Set(sentenceRanges)
            translations = try anchors.compactMap { anchor in
                let range = NSRange(location: anchor.location, length: anchor.length)
                guard validRanges.contains(range), range.location >= 0, range.length > 0, NSMaxRange(range) <= source.length,
                      let cached = try cached(anchor.translationKey, context: environment.context),
                      cached.sourceLanguage == environment.source.language, cached.targetLanguage == "ru" else { return nil }
                let text = source.substring(with: range)
                guard SentenceTranslation.key(text: text, sourceLanguage: environment.source.language, targetLanguage: "ru") == cached.key else { return nil }
                return TranslatedBookSentence(range: range, text: text, translation: cached.translation)
            }.sorted { $0.range.location < $1.range.location }
            revision += 1
            layoutRevision += 1
            layoutDirty = false
        } catch { storageError = ContextAnalysisError.persistence.userMessage }
    }

    private func cancelWork() {
        generation = UUID()
        worker?.cancel(); worker = nil; queue = []; activeJob = nil; failures = []
    }
}
