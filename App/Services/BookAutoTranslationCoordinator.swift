import Foundation
import Observation
import SwiftData

/// One serial worker per open reader. Page changes snapshot eligibility before any result
/// changes vocabulary; jobs retain their own source identity when audio advances pages.
/// The parallel-text mode is remembered per book (`ParallelTextSettings`); the options are device-wide.
///
/// The sentences of a page that need a translation go to the service in one request (`PageTranslationRequest`), a longer page
/// in several; the translations are cached and shown per sentence. When the requests of the account run out, the worker sends
/// nothing more for this book until it is opened again or the account has requests left (`limitReached`).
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
        /// Not sent because the requests have run out: asked for again by itself when there are requests, never by "Retry".
        var limited = false
        var code: ContextAnalysisError?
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
    /// The sentences of the request that is on its way.
    private var activeJobs: [Job] = []
    private var failures: [Failure] = []
    /// The answer that stopped the requests of this book: the free requests, the month or the attempts of the day are used up.
    private var limit: ContextAnalysisError?
    private var storageError: String?
    private var layoutDirty = false
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored var networkIsUnmetered: () -> Bool
    @ObservationIgnored private var environment: Environment?
    @ObservationIgnored private var sentenceRanges: [NSRange] = []
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var generation = UUID()
    /// Asks the backend what the account may still use (`GET /v1/me`); `nil` without an answer.
    @ObservationIgnored private let account: @MainActor () async -> LibraryAllowance?
    /// The requests left by the answer that last let the worker go on. The same number again proves nothing new: the page was
    /// refused with it.
    @ObservationIgnored private var resumeFloor = 0
    /// The sentences the requests left pay for, by that answer: the next page request is no longer than this.
    @ObservationIgnored private var affordableSentences: Int?
    /// The sentences one request pays for, as the backend last gave the number; `nil` when it never did.
    @ObservationIgnored private let sentencesPerUnit: @MainActor () -> Int?

    init(defaults: UserDefaults = .standard, networkIsUnmetered: @escaping () -> Bool = { NetworkMeter.shared.isUnmetered },
         account: @escaping @MainActor () async -> LibraryAllowance? = {
             await PremiumModel.shared.refresh()
             return PremiumModel.shared.allowance
         },
         sentencesPerUnit: @escaping @MainActor () -> Int? = { PremiumModel.shared.limits?.pageSentencesPerRequest }) {
        self.defaults = defaults
        self.networkIsUnmetered = networkIsUnmetered
        self.account = account
        self.sentencesPerUnit = sentencesPerUnit
    }

    var pendingCount: Int {
        (queue + activeJobs).filter { isVisible($0) }.count
    }
    var blocksManualTurn: Bool { enabled && pendingCount > 0 }
    /// A failure that "Retry" may fix. A used-up limit is not one: see `limitReached`.
    var errorMessage: String? { storageError ?? failures.first(where: { !$0.limited && isVisible($0.job) })?.message }
    /// The reason of `errorMessage` when "Retry" cannot fix it: the learner has to sign in or to turn cloud analysis on.
    var setupError: ContextAnalysisError? {
        guard storageError == nil, let code = failures.first(where: { !$0.limited && isVisible($0.job) })?.code, code.needsSetup else { return nil }
        return code
    }
    /// The requests have run out and the visible page lacks translations because of it: the page shows one line in their place.
    var limitReached: ContextAnalysisError? {
        guard let limit, failures.contains(where: { $0.limited && isVisible($0.job) }) else { return nil }
        return limit
    }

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
        // The book opened again asks again.
        limit = nil; resumeFloor = 0; affordableSentences = nil
    }

    /// A fresh answer of `GET /v1/me`. After the requests ran out, it lets the worker go on when it shows requests left: a new
    /// month, a purchase, or the few that a whole page did not fit into. The attempts of a day are not in that answer.
    func accountAnswered(_ allowance: LibraryAllowance?) {
        guard let limit, limit != .dailyAttemptsReached, let requests = allowance?.modelRequests,
              requests.remaining > resumeFloor else { return }
        resumeFloor = requests.remaining
        affordableSentences = requests.remaining * max(1, allowance?.limits?.pageSentencesPerRequest ?? 1)
        self.limit = nil
        failures.removeAll(where: \.limited)
        revision += 1
        guard enabled else { return }
        processedVisit = false
        processVisiblePage()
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
            sentenceRanges = BookSentenceRanges.ranges(in: document)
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

    /// Puts a precise translation of a whole sentence in the place of the one the page has. The page is laid out again by
    /// `settleLayout` when the card is closed: a new layout drops the selection.
    func replaceTranslation(at range: NSRange, with translation: String) {
        guard let environment, let index = translations.firstIndex(where: { $0.range == range }),
              translations[index].translation != translation else { return }
        let sentence = translations[index]
        let key = SentenceTranslation.key(text: sentence.text, sourceLanguage: environment.source.language, targetLanguage: "ru")
        do {
            guard let kept = try cached(key, context: environment.context) else { return }
            kept.translation = translation
            kept.createdAt = .now
            try environment.context.save()
        } catch {
            environment.context.rollback()
            storageError = ContextAnalysisError.persistence.userMessage
            return
        }
        translations[index] = .init(range: range, text: sentence.text, translation: translation)
        revision += 1
        layoutDirty = true
    }

    func retry() {
        if storageError != nil { storageError = nil; restoreTranslations() }
        guard enabled else { return }
        let retry = failures.filter { !$0.limited && isVisible($0.job) }
        failures.removeAll { !$0.limited && isVisible($0.job) }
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

    private func containsJob(_ id: String) -> Bool { activeJobs.contains { $0.id == id } || queue.contains { $0.id == id } }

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
                if activeJobs.contains(where: { $0.id == job.id && $0.learns }) { continue }
                queue.append(job)
            }
            prioritizeVisible(environment: environment)
            if options.prefetch, limit == nil, networkIsUnmetered() { queuePrefetch(environment: environment, source: source) }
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
                let head = self.queue[0]
                if self.limit != nil {
                    // Nothing is sent any more; what is on the device is still shown.
                    self.queue.removeFirst()
                    self.finishWithoutRequest(head)
                } else if PageTranslationRequest.fits(BookText.inOneLine(head.text)) {
                    guard await self.translatePage(token: token) else { break }
                } else {
                    self.queue.removeFirst()
                    guard await self.translateAlone(head, token: token) else { break }
                }
                self.activeJobs = []
                self.settleLayout()
            }
            if self.generation == token { self.activeJobs = []; self.worker = nil; self.settleLayout() }
        }
    }

    /// With the requests used up: a visible sentence is shown from the cache or waits for requests, one translated ahead is dropped.
    private func finishWithoutRequest(_ job: Job) {
        guard job.learns, let limit else { return }
        do {
            guard let cached = try cached(job.cacheKey, context: job.environment.context) else {
                failures.append(Failure(job: job, message: limit.userMessage, limited: true))
                revision += 1
                return
            }
            try persist(job, translation: cached.translation)
        } catch { fail([job], error) }
    }

    /// The sentences at the head of the queue that belong to one page and fit one request. Those already translated on this
    /// device are shown at once and not sent. False when the work was cancelled meanwhile.
    private func translatePage(token: UUID) async -> Bool {
        let head = queue[0]
        let page = pageIndex(head)
        // The same sentence twice on a page is sent once.
        var slots: [(sentence: String, jobs: [Job])] = []
        var candidates: [Job] = []
        var index = 0
        while index < queue.count {
            let job = queue[index]
            guard job.environment.source == head.environment.source, job.learns == head.learns, pageIndex(job) == page,
                  PageTranslationRequest.fits(BookText.inOneLine(job.text)) else { index += 1; continue }
            queue.remove(at: index)
            do {
                if let cached = try cached(job.cacheKey, context: job.environment.context) {
                    try persist(job, translation: cached.translation)
                } else { candidates.append(job) }
            } catch { fail([job], error) }
        }
        candidates.sort { $0.range.location < $1.range.location }
        for job in candidates {
            if let slot = slots.firstIndex(where: { $0.jobs[0].cacheKey == job.cacheKey }) { slots[slot].jobs.append(job) }
            else { slots.append((BookText.inOneLine(job.text), [job])) }
        }
        let count = PageTranslationRequest.count(lengths: slots.map { $0.sentence.utf16.count },
            sentencesPerUnit: sentencesPerUnit(), most: affordableSentences ?? PageTranslationRequest.maximumSentences)
        // What does not fit this request waits for the next one, before everything else in the queue.
        queue.insert(contentsOf: slots.dropFirst(count).flatMap(\.jobs), at: 0)
        slots = Array(slots.prefix(count))
        guard !slots.isEmpty else { return true }
        let jobs = slots.flatMap(\.jobs)
        activeJobs = jobs
        do {
            let translations = try await head.environment.service.translatePage(.init(
                sentences: slots.map(\.sentence), sourceLanguage: head.environment.source.language))
            // Providers may ignore cancellation; check the generation before touching storage.
            guard generation == token, enabled, !Task.isCancelled else { return false }
            guard translations.count == slots.count else { throw ContextAnalysisError.invalidOutput }
            // The requests left were enough: the next refusal is news again.
            resumeFloor = 0; affordableSentences = nil
            for (slot, translation) in zip(slots, translations) {
                for job in slot.jobs {
                    do { try store(job, translation: translation.trimmingCharacters(in: .whitespacesAndNewlines)) }
                    catch { fail([job], error) }
                }
            }
        } catch {
            guard generation == token, enabled, !Task.isCancelled else { return false }
            fail(jobs, error)
        }
        return true
    }

    /// A sentence too long for a page request is refused as it was before pages. False when the work was cancelled meanwhile.
    private func translateAlone(_ job: Job, token: UUID) async -> Bool {
        activeJobs = [job]
        do {
            let translation: String
            if let cached = try cached(job.cacheKey, context: job.environment.context) { translation = cached.translation }
            else {
                let sentence = BookText.inOneLine(job.text)
                var request = try ContextAnalysisRequestBuilder.build(.init(
                    subject: .preview(UUID()), revision: 1, expectedSelectedText: sentence,
                    context: .init(text: sentence, selection: NSRange(location: 0, length: sentence.utf16.count)),
                    sourceLanguage: job.environment.source.language, targetLanguage: "ru", translationOnly: true))
                request.translationOnly = true
                let result = try await job.environment.service.analyze(request)
                translation = result.directTranslation.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            guard generation == token, enabled, !Task.isCancelled else { return false }
            try store(job, translation: translation)
        } catch {
            guard generation == token, enabled, !Task.isCancelled else { return false }
            fail([job], error)
        }
        return true
    }

    /// Checks that the book is still the one the sentence was read from, and keeps the translation.
    private func store(_ job: Job, translation: String) throws {
        guard job.environment.item.modelContext != nil,
              job.environment.item.resourceRevision == job.itemRevision,
              SourceLanguage.canonical(job.environment.item.sourceLanguageCode) == job.environment.source.language
        else { throw ContextAnalysisError.invalidContext }
        guard !translation.isEmpty, translation.utf16.count <= ContextAnalysisLimits.maximumSentenceTranslationUTF16
        else { throw ContextAnalysisError.invalidOutput }
        try persist(job, translation: translation)
    }

    /// A used-up limit stops the requests of the book and asks the backend once what is left. Any other failure is shown for
    /// the visible sentences; one translated ahead is simply asked for again when its page is visible.
    private func fail(_ jobs: [Job], _ error: any Error) {
        let code = error as? ContextAnalysisError
        let stops = code?.stopsAutomaticTranslation == true
        let message = code == .inputTooLarge ? "This sentence is too long for automatic translation."
            : code?.userMessage ?? ContextAnalysisError.persistence.userMessage
        for job in jobs where job.learns { failures.append(Failure(job: job, message: message, limited: stops, code: code)) }
        revision += 1
        guard stops, let code, limit == nil else { return }
        limit = code
        guard code != .dailyAttemptsReached else { return }
        Task { [weak self] in
            guard let self else { return }
            self.accountAnswered(await self.account())
        }
    }

    /// The page a sentence is translated for: the visible one, or the one ahead it starts on.
    private func pageIndex(_ job: Job) -> Int {
        job.learns ? -1 : lookaheadRanges.firstIndex { NSIntersectionRange($0, job.range).length > 0 } ?? lookaheadRanges.count
    }

    /// The pager lays the pages out again only once the visible page has nothing pending.
    func settleLayout() {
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
        worker?.cancel(); worker = nil; queue = []; activeJobs = []; failures = []
    }
}
