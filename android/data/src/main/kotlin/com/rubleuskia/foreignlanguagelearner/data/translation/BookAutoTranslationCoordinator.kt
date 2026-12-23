package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisLimits
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.learning.BookSentenceRanges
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
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** `TranslatedBookSentence`: a sentence of the page with its cached translation. */
data class TranslatedBookSentence(val range: Utf16Range, val text: String, val translation: String)

/** Books whose auto-translation the reader switched on this process (`BookAutoTranslationSession`). */
class BookAutoTranslationSession {
    private val enabledBooks = HashSet<UUID>()

    fun isEnabled(itemID: UUID): Boolean = itemID in enabledBooks

    fun setEnabled(itemID: UUID, value: Boolean) {
        if (value) enabledBooks.add(itemID) else enabledBooks.remove(itemID)
    }
}

/**
 * The port of `BookAutoTranslationCoordinator.swift`: one serial worker per open reader translating the visible
 * page's sentences with unknown words through [ContextAnalysisGateway], caching them in `sentence_translations`
 * and anchoring them to the document in `book_sentence_translations`. Page changes snapshot eligibility before any
 * result changes vocabulary; jobs keep their own source identity when audio advances pages. The pager asks
 * [requestManualTurn] before turning while jobs for the visible page are pending.
 */
@Suppress("TooManyFunctions")
class BookAutoTranslationCoordinator(
    private val database: ProfileDatabase,
    private val vocabulary: ReadingVocabularyStore,
    private val gateway: ContextAnalysisGateway,
    private val session: BookAutoTranslationSession,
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
    ) {
        val cacheKey: String get() = SentenceTranslationEntity.key(text, environment.source.language, TARGET)
    }

    private class Failure(val job: PageJob, val message: String)

    data class State(
        val enabled: Boolean = false,
        val translations: List<TranslatedBookSentence> = emptyList(),
        val retainedNewForms: Set<String> = emptySet(),
        val revision: Int = 0,
        val pendingCount: Int = 0,
        val errorMessage: String? = null,
        val showBlockedPopup: Boolean = false,
    ) {
        val blocksManualTurn: Boolean get() = enabled && pendingCount > 0
    }

    private val mutable = MutableStateFlow(State())
    private val lock = Mutex()
    private val sentences get() = database.sentenceTranslations()
    private var itemID: UUID? = null
    private var isOpen = false
    private var visibleRange: Utf16Range? = null
    private var processedVisit = false
    private val queue = ArrayDeque<PageJob>()
    private var activeJob: PageJob? = null
    private val failures = ArrayList<Failure>()
    private var storageError: String? = null
    private var environment: Environment? = null
    private var sentenceRanges: List<Utf16Range> = emptyList()
    private var worker: Job? = null
    private var generation = UUID.randomUUID()

    val state: StateFlow<State> = mutable.asStateFlow()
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
        processedVisit = false
        mutable.update { it.copy(enabled = false, retainedNewForms = emptySet()) }
        publish()
    }

    suspend fun setEnabled(value: Boolean) = lock.withLock { setEnabledLocked(value) }

    suspend fun leavePages() = lock.withLock {
        setEnabledLocked(false)
        visibleRange = null
        processedVisit = false
        mutable.update { it.copy(retainedNewForms = emptySet(), revision = it.revision + 1) }
        publish()
    }

    /** The reader shows [range] of [document]; [newVisit] is false when audio moved the page. */
    suspend fun pageVisible(
        range: Utf16Range,
        document: TranscriptDocument,
        item: LearningItemEntity,
        scope: String,
        newVisit: Boolean = true,
    ) = lock.withLock {
        openLocked(item.id)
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
            sentenceRanges = BookSentenceRanges.ranges(document.text)
            failures.clear()
            storageError = null
            mutable.update { it.copy(translations = emptyList()) }
            restoreTranslations()
        }
        if (range.length == 0 && !changed && visibleRange != null) return
        if (changed || range != visibleRange) {
            visibleRange = range
            processedVisit = false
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

    /** Vocabulary readiness can arrive after the initial layout. */
    suspend fun refresh() = lock.withLock {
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

    private fun openLocked(itemID: UUID) {
        if (isOpen && this.itemID == itemID) return
        this.itemID = itemID
        isOpen = true
        mutable.update { it.copy(enabled = session.isEnabled(itemID)) }
    }

    private fun setEnabledLocked(value: Boolean) {
        mutable.update { it.copy(enabled = value) }
        itemID?.let { session.setEnabled(it, value) }
        if (value) {
            processedVisit = false
            processVisiblePage()
        } else {
            cancelWork()
        }
        publish()
    }

    private fun isVisible(job: PageJob): Boolean {
        val current = environment ?: return false
        val visible = visibleRange ?: return false
        return job.environment.source == current.source && job.range.intersects(visible)
    }

    private fun containsJob(id: String): Boolean = activeJob?.id == id || queue.any { it.id == id }

    private fun publish() {
        val pending = (queue + listOfNotNull(activeJob)).count { isVisible(it) }
        val error = storageError ?: failures.firstOrNull { isVisible(it.job) }?.message
        mutable.update { it.copy(pendingCount = pending, errorMessage = error) }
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
            .mapNotNull { candidate(it, current, visible, known, currentKnowledge) }
        for (job in candidates) if (!containsJob(job.id) && failures.none { it.job.id == job.id }) queue.addLast(job)
        mutable.update { it.copy(revision = it.revision + 1) }
        startWorker()
    }

    /** A sentence of the page that still has unknown words in its visible part, or null. */
    private fun candidate(
        range: Utf16Range,
        current: Environment,
        visible: Utf16Range,
        known: Set<String>,
        currentKnowledge: Set<String>,
    ): PageJob? {
        val text = range.substring(current.text)
        val overlap = range.intersection(visible)
        if ((VocabularyTokenizer.forms(overlap.substring(current.text)) - known).isEmpty()) return null
        val words = VocabularyTokenizer.forms(text) - known
        if (words.isEmpty()) return null
        if (currentKnowledge.containsAll(words) && translations.any { it.range == range }) return null
        val translationKey = SentenceTranslationEntity.key(text, current.source.language, TARGET)
        val id = BookSentenceTranslationEntity.key(
            current.source.itemID,
            current.source.scope,
            current.source.digest,
            range.location,
            range.length,
            translationKey,
        )
        return PageJob(id, current, current.item.resourceRevision, range, text, words)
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
        failures.add(Failure(job, message))
        publish()
    }

    private suspend fun translate(job: PageJob): String {
        val request = ContextAnalysisRequestBuilder.build(
            ContextAnalysisRequestBuilder.Input(
                subject = ContextAnalysisSubject.Preview(UUID.randomUUID()),
                revision = 1,
                expectedSelectedText = job.text,
                context = SelectionContext(job.text, Utf16Range(0, job.text.length)),
                sourceLanguage = job.environment.source.language,
                targetLanguage = TARGET,
                translationOnly = true,
            ),
        ).copy(translationOnly = true)
        return SwiftText.trimWhitespaceAndNewlines(gateway.analyze(request).directTranslation)
    }

    private suspend fun persist(job: PageJob, translation: String) {
        val source = job.environment.source
        val key = job.cacheKey
        val existing = sentences.get(key)
        val anchorExists = sentences.countBookSentence(job.id) > 0
        vocabulary.learnTranslated(job.words, source.language) {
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
        if (environment?.source == source) {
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
        mutable.update { it.copy(translations = restored, revision = it.revision + 1) }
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
