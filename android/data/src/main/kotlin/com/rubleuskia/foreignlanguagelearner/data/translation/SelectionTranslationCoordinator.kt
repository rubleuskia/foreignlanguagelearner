package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequestBuilder
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisSubject
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisWords
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.ContextSentenceExtractor
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStoreException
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
import java.time.Instant
import java.util.UUID

sealed interface SelectionTranslationStatus {
    data object Idle : SelectionTranslationStatus

    data object Preparing : SelectionTranslationStatus

    data object Translating : SelectionTranslationStatus

    data object Ready : SelectionTranslationStatus

    data class Failed(val message: String) : SelectionTranslationStatus
}

/**
 * The port of `SelectionTranslationCoordinator.swift`: the selection dock's contextual translation and its
 * "Add to Dictionary". Saving never waits for the translation: the phrase is stored at once, a contextual result
 * (already there, in flight, or requested now) fills it in later, and on-device translation is the fallback when
 * contextual translation is not configured or fails. Undo removes the saved entry and a late result is ignored.
 */
class SelectionTranslationCoordinator(
    val preview: SelectionTranslationPreview,
    private val store: DictionaryStore,
    private val gateway: ContextAnalysisGateway,
    private val translator: DictionaryTranslationCoordinator?,
    private val onDevice: OnDeviceTranslator?,
    private val scope: CoroutineScope,
) {
    data class RequestSnapshot(val token: UUID, val previewID: UUID, val request: ContextAnalysisRequest)

    data class State(
        val status: SelectionTranslationStatus = SelectionTranslationStatus.Idle,
        val selectedTranslation: String? = null,
        val contextExplanation: String? = null,
        val sourceSentence: String? = null,
        val contextUnavailable: Boolean = false,
        val activeToken: UUID? = null,
        val savedEntryID: UUID? = null,
        /** Why contextual translation failed, so the UI can offer the right fix. */
        val failureCode: ContextAnalysisError? = null,
        /** Persistence errors only; translation failures are shown inline by [status]. */
        val errorMessage: String? = null,
    )

    private val mutable = MutableStateFlow(State())
    private val lock = Mutex()
    private var request: RequestSnapshot? = null
    private var task: Job? = null
    private var revision = 0

    val state: StateFlow<State> = mutable.asStateFlow()
    val savedEntryID: UUID? get() = mutable.value.savedEntryID

    init {
        preview.cachedTranslation?.let { translation ->
            mutable.update {
                it.copy(
                    selectedTranslation = translation,
                    contextExplanation = "",
                    sourceSentence = preview.selectedText,
                    status = SelectionTranslationStatus.Ready,
                )
            }
        }
    }

    fun currentRequest(): RequestSnapshot? = request

    /** Stores the phrase now and lets the contextual result, the on-device fallback or nothing fill it in. */
    suspend fun saveToDictionary() = lock.withLock {
        if (mutable.value.savedEntryID != null) return
        mutable.update { it.copy(errorMessage = null) }
        val entry = try {
            val saved = store.addFromSelection(preview)
            if (mutable.value.status == SelectionTranslationStatus.Ready) store.update(saved.id, ::applying) ?: saved else saved
        } catch (error: DictionaryStoreException) {
            mutable.update { it.copy(errorMessage = error.error.userMessage) }
            return
        }
        mutable.update { it.copy(savedEntryID = entry.id) }
        when (mutable.value.status) {
            SelectionTranslationStatus.Ready, SelectionTranslationStatus.Preparing,
            SelectionTranslationStatus.Translating,
            -> Unit
            is SelectionTranslationStatus.Failed -> translateOnDevice()
            SelectionTranslationStatus.Idle -> begin()
        }
    }

    /** Removes the entry saved by this coordinator (toast "Undo"). */
    suspend fun undoSave() = lock.withLock {
        val id = mutable.value.savedEntryID ?: return
        mutable.update { it.copy(savedEntryID = null) }
        translator?.cancel(id)
        store.delete(id)
    }

    suspend fun start() = lock.withLock {
        if (request == null && mutable.value.status == SelectionTranslationStatus.Idle) begin()
    }

    suspend fun retry() = lock.withLock {
        invalidateRequest(resetStatus = true)
        mutable.update { it.copy(failureCode = null, selectedTranslation = null, contextExplanation = null) }
        begin()
    }

    /** Closing the sheet abandons an unsaved request; one that will fill a saved entry keeps running. */
    suspend fun dismiss() = lock.withLock {
        mutable.update { it.copy(errorMessage = null) }
        if (mutable.value.savedEntryID != null) return
        invalidateRequest(resetStatus = mutable.value.status != SelectionTranslationStatus.Ready)
    }

    suspend fun acceptResult(token: UUID, previewID: UUID, result: ContextualPhraseResult) = lock.withLock {
        if (!matches(token, previewID)) return
        val direct = SwiftText.trimWhitespaceAndNewlines(result.directTranslation)
        val explanation = SwiftText.trimWhitespaceAndNewlines(result.contextExplanation)
        val needsBreakdown = ContextAnalysisWords.wordsToExplain(
            preview.selectedText,
            preview.sourceLanguageCode,
        ).isNotEmpty()
        if (direct.isEmpty() || (needsBreakdown && explanation.isEmpty())) {
            failLocked(ContextAnalysisError.INVALID_OUTPUT.userMessage, ContextAnalysisError.INVALID_OUTPUT)
            return
        }
        task = null
        request = null
        mutable.update {
            it.copy(
                selectedTranslation = direct,
                contextExplanation = explanation,
                status = SelectionTranslationStatus.Ready,
                activeToken = null,
                failureCode = null,
            )
        }
        fillSavedEntry()
    }

    suspend fun fail(token: UUID, previewID: UUID, message: String, code: ContextAnalysisError = ContextAnalysisError.INVALID_OUTPUT) =
        lock.withLock {
            if (!matches(token, previewID)) return
            failLocked(message, code)
        }

    private suspend fun failLocked(message: String, code: ContextAnalysisError) {
        task = null
        request = null
        mutable.update { it.copy(activeToken = null) }
        reportFailure(message, code)
    }

    private fun matches(token: UUID, previewID: UUID): Boolean =
        request?.token == token && request?.previewID == previewID && preview.id == previewID

    private fun applying(entry: DictionaryEntryEntity): DictionaryEntryEntity {
        val translation = mutable.value.selectedTranslation ?: return entry
        val explanation = mutable.value.contextExplanation ?: return entry
        val now = Instant.now()
        return entry.copy(
            translationText = translation,
            translationOriginRaw = TranslationOrigin.OPEN_AI.rawValue,
            translationStatusRaw = TranslationStatus.READY.rawValue,
            translationErrorCode = null,
            translationUpdatedAt = now,
            contextSelectedTranslationText = translation,
            contextTranslationText = explanation,
            contextAnalysisUpdatedAt = now,
        )
    }

    /** Fills the saved entry with the contextual result unless the user removed it or typed a translation. */
    private suspend fun fillSavedEntry() {
        val id = mutable.value.savedEntryID ?: return
        val entry = store.get(id) ?: return
        if (entry.translationOrigin == TranslationOrigin.MANUAL || entry.translationOrigin == TranslationOrigin.IMPORTED) return
        translator?.cancel(id)
        store.update(id, ::applying)
    }

    /** Queues on-device translation when its pack is installed; otherwise records why, as the Dictionary shows it. */
    private fun translateOnDevice() {
        val id = mutable.value.savedEntryID ?: return
        scope.launch {
            val availability = onDevice?.let {
                runCatching { it.availability(preview.sourceLanguageCode, preview.targetLanguageCode) }.getOrNull()
            }
            lock.withLock {
                if (mutable.value.savedEntryID != id) return@launch
                val entry = store.get(id) ?: return@launch
                if (entry.hasTranslation) return@launch
                if (availability == LanguageAvailability.INSTALLED && translator != null) {
                    translator.enqueue(entry)
                } else {
                    val status = if (availability == LanguageAvailability.UNSUPPORTED) {
                        TranslationStatus.UNSUPPORTED
                    } else {
                        TranslationStatus.NEEDS_DOWNLOAD
                    }
                    store.update(id) { it.copy(translationStatusRaw = status.rawValue) }
                }
            }
        }
    }

    private fun reportFailure(message: String, code: ContextAnalysisError) {
        mutable.update { it.copy(status = SelectionTranslationStatus.Failed(message), failureCode = code) }
        if (mutable.value.savedEntryID != null) translateOnDevice()
    }

    private fun begin() {
        mutable.update { it.copy(failureCode = null) }
        val context = preview.context
        if (context == null) {
            mutable.update { it.copy(contextUnavailable = true) }
            reportFailure(ContextAnalysisError.INVALID_CONTEXT.userMessage, ContextAnalysisError.INVALID_CONTEXT)
            return
        }
        val sentence = ContextSentenceExtractor.sentence(context.text, context.selection)
        mutable.update { it.copy(sourceSentence = sentence?.text, contextUnavailable = false) }
        revision += 1
        val analysisRequest = try {
            ContextAnalysisRequestBuilder.build(
                ContextAnalysisRequestBuilder.Input(
                    subject = ContextAnalysisSubject.Preview(preview.id),
                    revision = revision,
                    expectedSelectedText = preview.selectedText,
                    context = context,
                    sourceLanguage = preview.sourceLanguageCode,
                    targetLanguage = preview.targetLanguageCode,
                ),
            )
        } catch (error: ContextAnalysisException) {
            reportFailure(error.error.userMessage, error.error)
            return
        }
        val snapshot = RequestSnapshot(analysisRequest.requestID, preview.id, analysisRequest)
        request = snapshot
        mutable.update { it.copy(activeToken = snapshot.token, status = SelectionTranslationStatus.Translating) }
        task = scope.launch {
            try {
                val result = gateway.analyze(analysisRequest)
                acceptResult(snapshot.token, snapshot.previewID, result)
            } catch (error: CancellationException) {
                cancel(snapshot.token, snapshot.previewID)
                throw error
            } catch (error: ContextAnalysisException) {
                if (error.error == ContextAnalysisError.CANCELLED) {
                    cancel(snapshot.token, snapshot.previewID)
                } else {
                    fail(snapshot.token, snapshot.previewID, error.error.userMessage, error.error)
                }
            }
        }
    }

    private suspend fun cancel(token: UUID, previewID: UUID) = lock.withLock {
        if (request?.token != token || request?.previewID != previewID) return
        task = null
        request = null
        mutable.update { it.copy(activeToken = null, status = SelectionTranslationStatus.Idle) }
        if (mutable.value.savedEntryID != null) translateOnDevice()
    }

    private fun invalidateRequest(resetStatus: Boolean) {
        task?.cancel()
        task = null
        request = null
        mutable.update {
            it.copy(activeToken = null, status = if (resetStatus) SelectionTranslationStatus.Idle else it.status)
        }
    }
}

/**
 * Retains the last selection of a reader, including context and audio identity. Reopening its popup reuses a
 * successful result; another selection never inherits it.
 */
class SelectionTranslationCache(private val factory: (SelectionTranslationPreview) -> SelectionTranslationCoordinator) {
    private var last: SelectionTranslationCoordinator? = null

    suspend fun coordinator(preview: SelectionTranslationPreview): SelectionTranslationCoordinator {
        last?.let { previous ->
            if (previous.preview.sameSelection(preview)) return previous
            previous.dismiss()
        }
        return factory(preview).also { last = it }
    }

    private fun SelectionTranslationPreview.sameSelection(other: SelectionTranslationPreview): Boolean =
        selectedText == other.selectedText && cachedTranslation == other.cachedTranslation && context == other.context &&
            sourceItemID == other.sourceItemID && sourceLanguageCode == other.sourceLanguageCode &&
            targetLanguageCode == other.targetLanguageCode && sourceTrackID == other.sourceTrackID &&
            audioRange == other.audioRange && segmentIndex == other.segmentIndex
}
