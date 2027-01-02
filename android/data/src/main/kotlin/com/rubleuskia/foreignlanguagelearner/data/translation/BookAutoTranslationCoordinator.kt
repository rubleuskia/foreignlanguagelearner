package com.rubleuskia.foreignlanguagelearner.data.translation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.room.withTransaction
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisLimits
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationLimits
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationRequest
import com.rubleuskia.foreignlanguagelearner.core.learning.BookSentenceRanges
import com.rubleuskia.foreignlanguagelearner.core.learning.BookText
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.BookSentenceTranslationEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.SentenceTranslationEntity
import com.rubleuskia.foreignlanguagelearner.data.db.sha256Hex
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** `TranslatedBookSentence`: a sentence of the page with its cached translation. */
data class TranslatedBookSentence(val range: Utf16Range, val text: String, val translation: String)

/** Whether the current network is unmetered (Wi‑Fi): "Translate ahead" waits for one. */
fun interface NetworkMeter {
    fun isUnmetered(): Boolean
}

/** [NetworkMeter] over `ConnectivityManager`: `NET_CAPABILITY_NOT_METERED` of the active network. */
class ConnectivityNetworkMeter(context: Context) : NetworkMeter {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    override fun isUnmetered(): Boolean {
        val network = manager?.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}

/**
 * How the sentences of a book reach the model: those of a page together, and alone a sentence that cannot go into a
 * page request.
 */
class BookTranslationGateways(val pages: PageTranslationGateway, val sentences: ContextAnalysisGateway)

/**
 * The port of `BookAutoTranslationCoordinator.swift`: one serial worker per open reader translating the visible
 * page's sentences, caching them in `sentence_translations` and anchoring them to the document in
 * `book_sentence_translations`. The sentences of a page that have no translation yet go to the model together
 * ([PageTranslationGateway], at most [PageTranslationLimits] a request, a longer page in several); the answer is kept
 * and shown sentence by sentence. A sentence too long for a page request is asked for alone through
 * [ContextAnalysisGateway], as every sentence was before.
 *
 * When the account has no requests left ([ContextAnalysisError.stopsAutomaticTranslation]) the queue of the book stops: nothing
 * more is asked until the book is opened again or a newer answer of the account backend ([allowance]) shows requests
 * left, and [State.limit] names the reason while the page on screen has sentences waiting.
 *
 * The worker runs while the book's parallel text mode
 * (`reader.parallel-text.<item UUID>`, `docs/PARALLEL_TEXT.md` §1) is not `off`; "Only sentences with new words"
 * decides whether a visible sentence without unknown words is a candidate, "Translate ahead" queues every
 * untranslated sentence of the next pages after the visible ones on an unmetered network (the filter is for the
 * page on screen, as in `queuePrefetch` on iOS). Page changes snapshot eligibility before any result
 * changes vocabulary; jobs keep their own source identity when audio advances pages. The pager asks
 * [requestManualTurn] before turning while jobs for the visible page are pending; prefetch jobs never block it,
 * never report failures and never learn words.
 */
@Suppress("TooManyFunctions")
class BookAutoTranslationCoordinator(
    private val database: ProfileDatabase,
    private val vocabulary: ReadingVocabularyStore,
    private val gateways: BookTranslationGateways,
    private val settings: DeviceSettings,
    private val network: NetworkMeter,
    private val scope: CoroutineScope,
    /** What the account backend last said about the open account; a profile without an account never emits. */
    allowance: Flow<PremiumSnapshot?> = emptyFlow(),
) {
    private data class Source(val itemID: UUID, val scope: String, val digest: String, val language: String)

    private class Environment(val item: LearningItemEntity, val text: String, val source: Source)

    private class PageJob(
        val id: String,
        val environment: Environment,
        val itemRevision: String,
        val range: Utf16Range,
        val text: String,
        val words: Set<String>,
        /** Queued for a page that is not on screen: cached only, no learning, no error strip. */
        val prefetch: Boolean,
        /** The page the sentence was queued for; the sentences of one page are asked for together. */
        val page: Utf16Range,
    ) {
        val cacheKey: String get() = SentenceTranslationEntity.key(text, environment.source.language, TARGET)

        /** The sentence as the model gets it: as it is read, not as the subtitles wrap it. */
        val line: String = BookText.inOneLine(text)

        /** Whether the sentence may be one of a page request. */
        val pageable: Boolean get() = PageTranslationLimits.accepts(line)

        fun sharesRequestWith(other: PageJob): Boolean =
            environment.source == other.environment.source && prefetch == other.prefetch && page == other.page
    }

    /** What the worker took from the queue at once; [cached] holds the translations already known, by job id. */
    private class Batch(val jobs: List<PageJob>, val cached: Map<String, String>) {
        val asked: List<PageJob> get() = jobs.filter { it.id !in cached }
    }

    private class Failure(val job: PageJob, val message: String)

    /** Why nothing more is asked for this book, and the answer of the backend known at that time. */
    private class Stop(val error: ContextAnalysisError, val checkedAt: Long?)

    private data class Options(val onlyNewWords: Boolean = true, val prefetch: Boolean = false)

    data class State(
        val mode: ParallelTextMode = ParallelTextMode.OFF,
        val translations: List<TranslatedBookSentence> = emptyList(),
        val retainedNewForms: Set<String> = emptySet(),
        val revision: Int = 0,
        val pendingCount: Int = 0,
        val errorMessage: String? = null,
        /**
         * Set while the account has no requests left and the page on screen has sentences waiting for a translation: a
         * used-up trial, month or day. No attempt helps, so the strip shows the reason without "Retry".
         */
        val limit: ContextAnalysisError? = null,
        val showBlockedPopup: Boolean = false,
        /** Bumped once the visible page's jobs are all done (or the cache was restored), so the pager repaginates once per page. */
        val layoutRevision: Int = 0,
    ) {
        val enabled: Boolean get() = mode.translates
        val blocksManualTurn: Boolean get() = enabled && pendingCount > 0
    }

    private val mutable = MutableStateFlow(State())
    private val lock = Mutex()
    private val sentences get() = database.sentenceTranslations()
    private var itemID: UUID? = null
    private var isOpen = false
    private var visibleRange: Utf16Range? = null
    private var lookaheadRanges: List<Utf16Range> = emptyList()
    private var processedVisit = false
    private var options = Options()
    private val queue = ArrayDeque<PageJob>()
    private var active: List<PageJob> = emptyList()
    private val failures = ArrayList<Failure>()
    private var stopped: Stop? = null

    /** Sentences of the page on screen wait for a translation that [stopped] keeps from being asked for. */
    private var waiting = false

    /** `checkedAt` of the last answer of the account backend seen here. */
    private var allowanceCheckedAt: Long? = null
    private var storageError: String? = null
    private var environment: Environment? = null
    private var sentenceRanges: List<Utf16Range> = emptyList()
    private var worker: Job? = null
    private var generation = UUID.randomUUID()
    private var layoutDirty = false

    val state: StateFlow<State> = mutable.asStateFlow()
    val mode: ParallelTextMode get() = mutable.value.mode
    val enabled: Boolean get() = mutable.value.enabled
    val translations: List<TranslatedBookSentence> get() = mutable.value.translations
    val retainedNewForms: Set<String> get() = mutable.value.retainedNewForms
    val pendingCount: Int get() = mutable.value.pendingCount
    val blocksManualTurn: Boolean get() = mutable.value.blocksManualTurn

    init {
        scope.launch { allowance.collect { allowanceChanged(it) } }
    }

    suspend fun open(itemID: UUID) = lock.withLock { openLocked(itemID) }

    suspend fun close() = lock.withLock {
        cancelWork()
        stopped = null
        isOpen = false
        environment = null
        visibleRange = null
        lookaheadRanges = emptyList()
        processedVisit = false
        mutable.update { it.copy(mode = ParallelTextMode.OFF, retainedNewForms = emptySet()) }
        publish()
    }

    /** The "Parallel text" mode of the open book, remembered for it across launches. */
    suspend fun setMode(mode: ParallelTextMode) = lock.withLock {
        val id = itemID
        if (id != null) settings.setParallelTextMode(id, mode)
        loadOptions()
        mutable.update { it.copy(mode = mode) }
        if (mode.translates) {
            processedVisit = false
            processVisiblePage()
        } else {
            cancelWork()
        }
        publish()
    }

    suspend fun leavePages() = lock.withLock {
        cancelWork()
        visibleRange = null
        lookaheadRanges = emptyList()
        processedVisit = false
        mutable.update { it.copy(retainedNewForms = emptySet(), revision = it.revision + 1) }
        publish()
    }

    /**
     * The reader shows [range] of [document]; [newVisit] is false when audio moved the page. [lookahead] holds the
     * ranges of the pages after the visible one, the ones "Translate ahead" prefetches.
     */
    @Suppress("LongParameterList")
    suspend fun pageVisible(
        range: Utf16Range,
        document: TranscriptDocument,
        item: LearningItemEntity,
        scope: String,
        newVisit: Boolean = true,
        lookahead: List<Utf16Range> = emptyList(),
    ) = lock.withLock {
        openLocked(item.id)
        loadOptions()
        val previous = environment
        val sameText = previous?.text == document.text
        val source = Source(
            itemID = item.id,
            scope = scope,
            digest = if (sameText) previous.source.digest else SentenceTranslationEntity.digest(document.text),
            language = SourceLanguage.canonical(item.sourceLanguageCode),
        )
        val changed = previous?.source != source
        environment = Environment(item, document.text, source)
        if (changed) {
            sentenceRanges = BookSentenceRanges.ranges(document)
            failures.clear()
            storageError = null
            mutable.update { it.copy(translations = emptyList()) }
            restoreTranslations()
        }
        if (range.length == 0 && !changed && visibleRange != null) return
        lookaheadRanges = lookahead
        if (changed || range != visibleRange) {
            visibleRange = range
            processedVisit = false
            waiting = false
            dropStalePrefetch()
            mutable.update {
                it.copy(
                    retainedNewForms = if (changed || newVisit) emptySet() else it.retainedNewForms,
                    revision = it.revision + 1,
                )
            }
        }
        processVisiblePage()
        publish()
    }

    /** Vocabulary readiness and the options can arrive after the initial layout. */
    suspend fun refresh() = lock.withLock {
        loadOptions()
        processVisiblePage()
        publish()
    }

    fun retainedForms(range: Utf16Range): Set<String> = if (range == visibleRange) retainedNewForms else emptySet()

    fun translation(range: Utf16Range): TranslatedBookSentence? = translations.firstOrNull { it.range == range }

    suspend fun retry() = lock.withLock {
        if (storageError != null) {
            storageError = null
            restoreTranslations()
        }
        if (!enabled) return publish()
        val retried = failures.filter { isVisible(it.job) }
        failures.removeAll { isVisible(it.job) }
        for (failure in retried) if (!containsJob(failure.job.id)) queue.addLast(failure.job)
        startWorker()
        publish()
    }

    /** True when the page may turn; otherwise the "wait for the translation" popup is requested. */
    suspend fun requestManualTurn(): Boolean = lock.withLock {
        if (!blocksManualTurn) return true
        mutable.update { it.copy(showBlockedPopup = true) }
        false
    }

    fun dismissBlockedPopup() = mutable.update { it.copy(showBlockedPopup = false) }

    private suspend fun openLocked(itemID: UUID) {
        if (isOpen && this.itemID == itemID) return
        this.itemID = itemID
        isOpen = true
        // Opening the book is the learner's way to try again after the requests ran out.
        stopped = null
        waiting = false
        val mode = settings.parallelTextMode(itemID).first()
        loadOptions()
        mutable.update { it.copy(mode = mode) }
    }

    /** Re-reads the device-wide options; "Only sentences with new words" switched off makes the page a fresh visit. */
    private suspend fun loadOptions() {
        val reader = settings.reader.first()
        val loaded = Options(onlyNewWords = reader.parallelTextOnlyNewWords, prefetch = reader.parallelTextPrefetch)
        if (loaded != options) {
            if (loaded.prefetch != options.prefetch || !loaded.onlyNewWords) processedVisit = false
            options = loaded
        }
    }

    private fun isVisible(job: PageJob): Boolean {
        val current = environment ?: return false
        val visible = visibleRange ?: return false
        return job.environment.source == current.source && job.range.intersects(visible)
    }

    private fun containsJob(id: String): Boolean = active.any { it.id == id } || queue.any { it.id == id }

    /**
     * A newer answer of the account backend than the one known when the queue stopped, with requests left, starts it
     * again: Premium was bought, a new month began, or the answer simply shows that there is something to spend.
     */
    private suspend fun allowanceChanged(snapshot: PremiumSnapshot?) = lock.withLock {
        allowanceCheckedAt = snapshot?.checkedAt
        val stop = stopped ?: return
        val remaining = snapshot?.modelRequests?.remaining ?: return
        if (snapshot.checkedAt == stop.checkedAt || remaining <= 0) return
        stopped = null
        waiting = false
        processedVisit = false
        processVisiblePage()
        publish()
    }

    private fun publish() {
        val previous = mutable.value.pendingCount
        val pending = (queue + active).count { isVisible(it) }
        val error = storageError ?: failures.firstOrNull { isVisible(it.job) }?.message
        val idle = queue.isEmpty() && active.isEmpty()
        val settled = layoutDirty && pending == 0 && (previous > 0 || idle)
        if (settled) layoutDirty = false
        mutable.update {
            it.copy(
                pendingCount = pending,
                errorMessage = error,
                limit = stopped?.error?.takeIf { waiting },
                layoutRevision = if (settled) it.layoutRevision + 1 else it.layoutRevision,
            )
        }
    }

    private fun processVisiblePage() {
        val current = environment ?: return
        val visible = visibleRange ?: return
        if (!enabled || processedVisit || visible.length == 0 || !vocabulary.ready || visible.end > current.text.length) return
        processedVisit = true
        val currentKnowledge = vocabulary.forms(current.source.language)
        val known = currentKnowledge - retainedNewForms
        val retained = retainedNewForms + (VocabularyTokenizer.forms(visible.substring(current.text)) - known)
        mutable.update { it.copy(retainedNewForms = retained) }
        // Build the entire candidate set synchronously, before the worker can learn words.
        val candidates = sentenceRanges.filter { it.intersects(visible) }
            .mapNotNull { candidate(it, current, visible, known, currentKnowledge, prefetch = false) }
        val ahead = if (options.prefetch && network.isUnmetered()) {
            lookaheadRanges.flatMap { page ->
                sentenceRanges.filter { it.intersects(page) && !it.intersects(visible) }
                    .mapNotNull { candidate(it, current, page, known, currentKnowledge, prefetch = true) }
            }.distinctBy { it.id }
        } else {
            emptyList()
        }
        if (stopped != null) {
            // Nothing is asked for; the strip says why the sentences of this page stay without a translation.
            waiting = candidates.isNotEmpty()
        } else {
            enqueue(candidates, ahead)
        }
        mutable.update { it.copy(revision = it.revision + 1) }
        startWorker()
    }

    /** Visible jobs go before every prefetch job; a prefetch job that became visible is upgraded in place. */
    private fun enqueue(visible: List<PageJob>, ahead: List<PageJob>) {
        val fresh = visible.filter { job ->
            failures.none { it.job.id == job.id } && active.none { it.id == job.id }
        }
        val upgraded = fresh.associateBy { it.id }
        val kept = queue.map { upgraded[it.id] ?: it }
        val existing = kept.map { it.id }.toHashSet()
        val added = fresh.filter { it.id !in existing }
        val aheadAdded = ahead.filter { it.id !in existing && !containsJob(it.id) && added.none { job -> job.id == it.id } }
        queue.clear()
        queue.addAll(kept.filter { !it.prefetch })
        queue.addAll(added)
        queue.addAll(kept.filter { it.prefetch })
        queue.addAll(aheadAdded)
    }

    /** Queued prefetch jobs for pages that are neither visible nor ahead any more are not worth a request. */
    private fun dropStalePrefetch() {
        val visible = visibleRange ?: return
        val wanted = listOf(visible) + lookaheadRanges
        queue.removeAll { it.prefetch && wanted.none { page -> it.range.intersects(page) } }
    }

    /**
     * A sentence of [window] that is still worth a request: on the visible page with "Only sentences with new
     * words" one whose part in the window has unknown words, otherwise any sentence without a translation yet; a
     * page ahead takes every sentence without a translation.
     */
    @Suppress("LongParameterList")
    private fun candidate(
        range: Utf16Range,
        current: Environment,
        window: Utf16Range,
        known: Set<String>,
        currentKnowledge: Set<String>,
        prefetch: Boolean,
    ): PageJob? {
        val text = range.substring(current.text)
        val words = VocabularyTokenizer.forms(text) - known
        val translated = translations.any { it.range == range }
        if (translated && (prefetch || currentKnowledge.containsAll(words))) return null
        if (options.onlyNewWords && !prefetch) {
            val overlap = range.intersection(window)
            if ((VocabularyTokenizer.forms(overlap.substring(current.text)) - known).isEmpty()) return null
            if (words.isEmpty()) return null
        }
        val translationKey = SentenceTranslationEntity.key(text, current.source.language, TARGET)
        val id = BookSentenceTranslationEntity.key(
            current.source.itemID,
            current.source.scope,
            current.source.digest,
            range.location,
            range.length,
            translationKey,
        )
        return PageJob(id, current, current.item.resourceRevision, range, text, words, prefetch, window)
    }

    private fun startWorker() {
        if (worker != null || queue.isEmpty() || !enabled || stopped != null) return
        val token = generation
        worker = scope.launch {
            while (true) {
                val batch = lock.withLock {
                    if (generation != token || !enabled || stopped != null) return@withLock null
                    takeBatch()?.also {
                        active = it.jobs
                        publish()
                    }
                } ?: break
                perform(batch, token)
                lock.withLock {
                    if (generation == token) {
                        active = emptyList()
                        publish()
                    }
                }
            }
            lock.withLock {
                if (generation == token) {
                    active = emptyList()
                    worker = null
                    publish()
                }
            }
        }
    }

    /**
     * The next sentences of the queue that go to the model in one request: those of the same page from the head of the
     * queue on, as many as a page request takes. A sentence with a cached translation costs nothing and comes along; a
     * sentence that cannot go into a page request is taken alone.
     */
    private suspend fun takeBatch(): Batch? {
        val head = queue.firstOrNull() ?: return null
        val jobs = ArrayList<PageJob>()
        val cached = HashMap<String, String>()
        var asked = 0
        var units = 0
        var alone = false
        for (job in queue) {
            if (alone || !job.sharesRequestWith(head)) break
            val known = sentences.get(job.cacheKey)?.translation
            if (known != null) {
                cached[job.id] = known
            } else {
                alone = !job.pageable && asked == 0
                if (!alone && !fits(job, asked, units)) break
                asked += 1
                units += job.line.length
            }
            jobs += job
        }
        repeat(jobs.size) { queue.removeFirst() }
        return Batch(jobs, cached)
    }

    /** Whether one more sentence goes into the page request that has [asked] sentences of [units] UTF-16 units. */
    private fun fits(job: PageJob, asked: Int, units: Int): Boolean = job.pageable &&
        asked < PageTranslationLimits.MAXIMUM_SENTENCES &&
        units + job.line.length <= PageTranslationLimits.MAXIMUM_TEXT_UTF16

    private suspend fun perform(batch: Batch, token: UUID) {
        for (job in batch.jobs) batch.cached[job.id]?.let { store(job, it, token) }
        val asked = batch.asked
        if (asked.isEmpty()) return
        val alone = asked.singleOrNull()?.takeIf { !it.pageable }
        try {
            val translations = if (alone != null) listOf(translate(alone)) else translatePage(asked)
            for ((job, translation) in asked.zip(translations)) store(job, translation, token)
        } catch (error: CancellationException) {
            throw error
        } catch (error: ContextAnalysisException) {
            if (error.error.stopsAutomaticTranslation) {
                halt(error.error, asked, token)
            } else {
                val tooLong = alone != null && error.error == ContextAnalysisError.INPUT_TOO_LARGE
                for (job in asked) fail(job, token, error.error.userMessage(sentenceTooLong = tooLong))
            }
        }
    }

    /** Keeps the translation of one sentence; what is wrong with it fails that sentence only. */
    private suspend fun store(job: PageJob, translation: String, token: UUID) {
        try {
            // Providers may ignore cancellation; check the generation before touching storage.
            lock.withLock {
                if (generation != token || !enabled) return
                val item = database.learningItems().get(job.environment.item.id)
                if (item == null || item.resourceRevision != job.itemRevision ||
                    SourceLanguage.canonical(item.sourceLanguageCode) != job.environment.source.language
                ) {
                    throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
                }
                if (translation.isEmpty() || translation.length > ContextAnalysisLimits.MAXIMUM_SENTENCE_TRANSLATION_UTF16) {
                    throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
                }
                persist(job, translation)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: ContextAnalysisException) {
            fail(job, token, error.error.userMessage)
        } catch (error: ReadingVocabularyException) {
            fail(job, token, error.error.message)
        }
    }

    /**
     * The account has no requests left: every further request would be refused the same way, so what waits in the
     * queue is dropped and nothing is asked until [stopped] is cleared. Pages translated ahead stop silently.
     */
    private suspend fun halt(error: ContextAnalysisError, refused: List<PageJob>, token: UUID) = lock.withLock {
        if (generation != token || !enabled) return
        stopped = Stop(error, allowanceCheckedAt)
        if ((refused + queue).any { isVisible(it) }) waiting = true
        queue.clear()
        publish()
    }

    private fun ContextAnalysisError.userMessage(sentenceTooLong: Boolean): String =
        if (sentenceTooLong) SENTENCE_TOO_LONG_MESSAGE else userMessage

    private suspend fun fail(job: PageJob, token: UUID, message: String) = lock.withLock {
        if (generation != token || !enabled) return
        // A prefetched sentence that failed is simply asked for again when its page is visible.
        if (!job.prefetch || isVisible(job)) failures.add(Failure(job, message))
        publish()
    }

    private suspend fun translatePage(jobs: List<PageJob>): List<String> {
        val request = PageTranslationRequest(jobs.map { it.line }, jobs.first().environment.source.language, TARGET)
        val translations = gateways.pages.translate(request)
        if (translations.size != jobs.size) throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
        return translations.map(SwiftText::trimWhitespaceAndNewlines)
    }

    private suspend fun translate(job: PageJob): String {
        val sentence = job.line
        val request = ContextAnalysisRequestBuilder.build(
            ContextAnalysisRequestBuilder.Input(
                subject = ContextAnalysisSubject.Preview(UUID.randomUUID()),
                revision = 1,
                expectedSelectedText = sentence,
                context = SelectionContext(sentence, Utf16Range(0, sentence.length)),
                sourceLanguage = job.environment.source.language,
                targetLanguage = TARGET,
                translationOnly = true,
            ),
        ).copy(translationOnly = true)
        return SwiftText.trimWhitespaceAndNewlines(gateways.sentences.analyze(request).directTranslation)
    }

    /** The translation and its anchor; a sentence on screen also learns its new words, a prefetched one does not. */
    private suspend fun persist(job: PageJob, translation: String) {
        val source = job.environment.source
        val key = job.cacheKey
        val existing = sentences.get(key)
        val anchorExists = sentences.countBookSentence(job.id) > 0
        val write: suspend () -> Unit = {
            if (existing == null) {
                sentences.upsert(
                    SentenceTranslationEntity(
                        key = key,
                        sourceText = job.text,
                        sourceLanguage = source.language,
                        targetLanguage = TARGET,
                        translation = translation,
                    ),
                )
            }
            if (!anchorExists) {
                sentences.upsertBookSentence(
                    BookSentenceTranslationEntity(
                        key = job.id,
                        itemID = source.itemID,
                        scope = source.scope,
                        documentDigest = source.digest,
                        location = job.range.location,
                        length = job.range.length,
                        translationKey = key,
                    ),
                )
            }
        }
        if (job.prefetch && !isVisible(job)) {
            database.withTransaction { write() }
        } else {
            vocabulary.learnTranslated(job.words, source.language, write)
        }
        if (environment?.source == source) {
            layoutDirty = true
            mutable.update { state ->
                val kept = state.translations.filter { it.range != job.range } +
                    TranslatedBookSentence(job.range, job.text, translation)
                state.copy(translations = kept.sortedBy { it.range.location }, revision = state.revision + 1)
            }
        }
    }

    private suspend fun restoreTranslations() {
        val current = environment ?: return
        val source = current.source
        val anchors = sentences.bookSentences(source.itemID, source.scope, source.digest)
        val valid = sentenceRanges.toSet()
        val restored = anchors.mapNotNull { anchor ->
            val range = Utf16Range(anchor.location, anchor.length)
            if (range !in valid || !range.isValidIn(current.text) || range.length <= 0) return@mapNotNull null
            val cached = sentences.get(anchor.translationKey) ?: return@mapNotNull null
            if (cached.sourceLanguage != source.language || cached.targetLanguage != TARGET) return@mapNotNull null
            val text = range.substring(current.text)
            if (SentenceTranslationEntity.key(text, source.language, TARGET) != cached.key) return@mapNotNull null
            TranslatedBookSentence(range, text, cached.translation)
        }.sortedBy { it.range.location }
        layoutDirty = false
        mutable.update {
            it.copy(translations = restored, revision = it.revision + 1, layoutRevision = it.layoutRevision + 1)
        }
    }

    private fun cancelWork() {
        generation = UUID.randomUUID()
        worker?.cancel()
        worker = null
        queue.clear()
        active = emptyList()
        failures.clear()
        waiting = false
    }

    companion object {
        const val TARGET = "ru"
        const val SENTENCE_TOO_LONG_MESSAGE = "This sentence is too long for automatic translation."

        /** `SentenceTranslation.digest`. */
        fun SentenceTranslationEntity.Companion.digest(text: String): String = sha256Hex(text)
    }
}
