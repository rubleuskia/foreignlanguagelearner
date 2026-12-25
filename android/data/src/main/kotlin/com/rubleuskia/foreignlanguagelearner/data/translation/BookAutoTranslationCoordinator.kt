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
import com.rubleuskia.foreignlanguagelearner.core.learning.BookSentenceRanges
import com.rubleuskia.foreignlanguagelearner.core.learning.BookText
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * The port of `BookAutoTranslationCoordinator.swift`: one serial worker per open reader translating the visible
 * page's sentences through [ContextAnalysisGateway], caching them in `sentence_translations` and anchoring them to
 * the document in `book_sentence_translations`. The worker runs while the book's parallel text mode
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
    private val gateway: ContextAnalysisGateway,
    private val settings: DeviceSettings,
    private val network: NetworkMeter,
    private val scope: CoroutineScope,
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
    ) {
        val cacheKey: String get() = SentenceTranslationEntity.key(text, environment.source.language, TARGET)
    }

    private class Failure(val job: PageJob, val message: String)

    private data class Options(val onlyNewWords: Boolean = true, val prefetch: Boolean = false)

    data class State(
        val mode: ParallelTextMode = ParallelTextMode.OFF,
        val translations: List<TranslatedBookSentence> = emptyList(),
        val retainedNewForms: Set<String> = emptySet(),
        val revision: Int = 0,
        val pendingCount: Int = 0,
        val errorMessage: String? = null,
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
    private var activeJob: PageJob? = null
    private val failures = ArrayList<Failure>()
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

    suspend fun open(itemID: UUID) = lock.withLock { openLocked(itemID) }

    suspend fun close() = lock.withLock {
        cancelWork()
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

    private fun containsJob(id: String): Boolean = activeJob?.id == id || queue.any { it.id == id }

    private fun publish() {
        val previous = mutable.value.pendingCount
        val pending = (queue + listOfNotNull(activeJob)).count { isVisible(it) }
        val error = storageError ?: failures.firstOrNull { isVisible(it.job) }?.message
        val idle = queue.isEmpty() && activeJob == null
        val settled = layoutDirty && pending == 0 && (previous > 0 || idle)
        if (settled) layoutDirty = false
        mutable.update {
            it.copy(
                pendingCount = pending,
                errorMessage = error,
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
        enqueue(candidates, ahead)
        mutable.update { it.copy(revision = it.revision + 1) }
        startWorker()
    }

    /** Visible jobs go before every prefetch job; a prefetch job that became visible is upgraded in place. */
    private fun enqueue(visible: List<PageJob>, ahead: List<PageJob>) {
        val fresh = visible.filter { failures.none { failure -> failure.job.id == it.id } && activeJob?.id != it.id }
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
        return PageJob(id, current, current.item.resourceRevision, range, text, words, prefetch)
    }

    private fun startWorker() {
        if (worker != null || queue.isEmpty() || !enabled) return
        val token = generation
        worker = scope.launch {
            while (true) {
                val job = lock.withLock {
                    if (generation != token || !enabled || queue.isEmpty()) return@withLock null
                    queue.removeFirst().also {
                        activeJob = it
                        publish()
                    }
                } ?: break
                perform(job, token)
                lock.withLock {
                    if (generation == token) {
                        activeJob = null
                        publish()
                    }
                }
            }
            lock.withLock {
                if (generation == token) {
                    activeJob = null
                    worker = null
                    publish()
                }
            }
        }
    }

    private suspend fun perform(job: PageJob, token: UUID) {
        try {
            val translation = sentences.get(job.cacheKey)?.translation ?: translate(job)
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
            fail(
                job,
                token,
                error.error.userMessage(sentenceTooLong = error.error == ContextAnalysisError.INPUT_TOO_LARGE),
            )
        } catch (error: ReadingVocabularyException) {
            fail(job, token, error.error.message)
        }
    }

    private fun ContextAnalysisError.userMessage(sentenceTooLong: Boolean): String =
        if (sentenceTooLong) SENTENCE_TOO_LONG_MESSAGE else userMessage

    private suspend fun fail(job: PageJob, token: UUID, message: String) = lock.withLock {
        if (generation != token || !enabled) return
        // A prefetched sentence that failed is simply asked for again when its page is visible.
        if (!job.prefetch || isVisible(job)) failures.add(Failure(job, message))
        publish()
    }

    private suspend fun translate(job: PageJob): String {
        val sentence = BookText.inOneLine(job.text)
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
        return SwiftText.trimWhitespaceAndNewlines(gateway.analyze(request).directTranslation)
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
        activeJob = null
        failures.clear()
    }

    companion object {
        const val TARGET = "ru"
        const val SENTENCE_TOO_LONG_MESSAGE = "This sentence is too long for automatic translation."

        /** `SentenceTranslation.digest`. */
        fun SentenceTranslationEntity.Companion.digest(text: String): String = sha256Hex(text)
    }
}
