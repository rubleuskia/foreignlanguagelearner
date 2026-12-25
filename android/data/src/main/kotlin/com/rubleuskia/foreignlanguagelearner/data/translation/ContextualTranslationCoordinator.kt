package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisWords
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRows
import com.rubleuskia.foreignlanguagelearner.core.learning.ContextSentence
import com.rubleuskia.foreignlanguagelearner.core.learning.ContextSentenceExtractor
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID

sealed interface ContextualTranslationStatus {
    data object Idle : ContextualTranslationStatus

    data object TranslatingContext : ContextualTranslationStatus

    data class Failed(val message: String) : ContextualTranslationStatus {
        /** Whether signing in or enabling cloud analysis fixes the failure, rather than another attempt. */
        val needsSetup: Boolean
            get() = message == ContextAnalysisError.MISSING_CONFIGURATION.userMessage ||
                message == ContextAnalysisError.UNAUTHORIZED.userMessage

        /** Whether the free requests are used up. */
        val needsPremium: Boolean get() = message == ContextAnalysisError.TRIAL_EXHAUSTED.userMessage
    }
}

/** `ContextSentenceExtractor.sentence(for:)`: the saved sentence of an entry. */
fun DictionaryEntryEntity.contextSentence(): ContextSentence? {
    val text = contextText ?: return null
    val location = contextSelectionLocation ?: return null
    val length = contextSelectionLength ?: return null
    return ContextSentenceExtractor.sentence(text, Utf16Range(location, length))
}

/** `SelectionContext` of an entry, for the word breakdown rows. */
fun DictionaryEntryEntity.selectionContext(): SelectionContext? {
    val text = contextText ?: return null
    val location = contextSelectionLocation ?: return null
    val length = contextSelectionLength ?: return null
    return SelectionContext(text, Utf16Range(location, length))
}

/** The saved word breakdown as rows; empty when there is none or it does not divide into the words of the phrase. */
fun DictionaryEntryEntity.wordRows(): List<ContextWordRow> {
    val explanation = contextTranslationText ?: return emptyList()
    return ContextWordRows.build(
        explanation,
        text,
        selectionContext(),
        sourceLanguageCode,
        targetLanguageCode,
    ).orEmpty()
}

/**
 * The port of `ContextualTranslationCoordinator.swift`: "Translate in context" on the phrase page. One request at
 * a time per page; the entry's `contextAnalysisRevision` fences a late result against a newer request.
 */
class ContextualTranslationCoordinator(
    private val store: DictionaryStore,
    private val gateway: ContextAnalysisGateway,
    private val scope: CoroutineScope,
) {
    private data class Request(val entryID: UUID, val revision: Int)

    private val mutable = MutableStateFlow<ContextualTranslationStatus>(ContextualTranslationStatus.Idle)
    private val lock = Mutex()
    private var request: Request? = null
    private var task: Job? = null

    val status: StateFlow<ContextualTranslationStatus> = mutable.asStateFlow()

    /** True when the last failure is one that signing in or enabling cloud analysis fixes, not a transient error. */
    val needsSetup: Boolean
        get() = (mutable.value as? ContextualTranslationStatus.Failed)?.needsSetup == true

    suspend fun translateContext(entry: DictionaryEntryEntity, allowPhraseFallback: Boolean = false) = lock.withLock {
        val savedSentence = entry.contextSentence()
        val fallback = if (allowPhraseFallback) ContextSentence(entry.text, Utf16Range(0, entry.text.length)) else null
        val sentence = savedSentence ?: fallback
        if (sentence == null) {
            mutable.value = ContextualTranslationStatus.Failed(NO_SENTENCE_MESSAGE)
            return
        }
        val contextText = if (savedSentence == null) entry.text else entry.contextText ?: sentence.text
        val location = if (savedSentence == null) 0 else entry.contextSelectionLocation ?: 0
        val length = if (savedSentence == null) entry.text.length else entry.contextSelectionLength ?: 0
        task?.cancel()
        val bumped = store.update(entry.id) { it.copy(contextAnalysisRevision = it.contextAnalysisRevision + 1) } ?: return
        val snapshot = Request(entry.id, bumped.contextAnalysisRevision)
        val analysisRequest = try {
            ContextAnalysisRequestBuilder.build(
                ContextAnalysisRequestBuilder.Input(
                    subject = ContextAnalysisSubject.DictionaryEntry(entry.id),
                    revision = snapshot.revision,
                    expectedSelectedText = entry.text,
                    context = SelectionContext(contextText, Utf16Range(location, length)),
                    sourceLanguage = entry.sourceLanguageCode,
                    targetLanguage = entry.targetLanguageCode,
                ),
            )
        } catch (error: ContextAnalysisException) {
            mutable.value = ContextualTranslationStatus.Failed(error.error.userMessage)
            return
        }
        request = snapshot
        mutable.value = ContextualTranslationStatus.TranslatingContext
        task = scope.launch {
            try {
                val result = gateway.analyze(analysisRequest)
                completeContext(snapshot, result.directTranslation, result.contextExplanation)
            } catch (error: CancellationException) {
                cancel(snapshot)
                throw error
            } catch (error: ContextAnalysisException) {
                fail(snapshot, error.error.userMessage)
            }
        }
    }

    fun clearError() {
        if (mutable.value is ContextualTranslationStatus.Failed) mutable.value = ContextualTranslationStatus.Idle
    }

    fun cancelCurrentRequest() {
        task?.cancel()
        task = null
        request = null
        mutable.value = ContextualTranslationStatus.Idle
    }

    private suspend fun completeContext(request: Request, selected: String, explanation: String) = lock.withLock {
        val entry = currentEntry(request) ?: return
        val needsBreakdown = ContextAnalysisWords.wordsToExplain(entry.text, entry.sourceLanguageCode).isNotEmpty()
        val selectedTrimmed = SwiftText.trimWhitespaceAndNewlines(selected)
        val explanationTrimmed = SwiftText.trimWhitespaceAndNewlines(explanation)
        if (selectedTrimmed.isEmpty() || (needsBreakdown && explanationTrimmed.isEmpty())) {
            failLocked(request, ContextAnalysisError.INVALID_OUTPUT.userMessage)
            return
        }
        store.update(entry.id) {
            it.copy(
                contextSelectedTranslationText = selected,
                contextTranslationText = explanation,
                contextAnalysisUpdatedAt = Instant.now(),
            )
        }
        task = null
        mutable.value = ContextualTranslationStatus.Idle
        this.request = null
    }

    private suspend fun fail(request: Request, message: String) = lock.withLock { failLocked(request, message) }

    private fun failLocked(request: Request, message: String) {
        if (this.request?.revision != request.revision) return
        task = null
        mutable.value = ContextualTranslationStatus.Failed(message)
        this.request = null
    }

    private suspend fun cancel(request: Request) = lock.withLock {
        if (this.request?.revision != request.revision) return
        task = null
        mutable.value = ContextualTranslationStatus.Idle
        this.request = null
    }

    private suspend fun currentEntry(request: Request): DictionaryEntryEntity? {
        val entry = store.get(request.entryID) ?: return null
        return if (entry.contextAnalysisRevision == request.revision) entry else null
    }

    companion object {
        const val NO_SENTENCE_MESSAGE = "No surrounding sentence is available for this entry."
    }
}
