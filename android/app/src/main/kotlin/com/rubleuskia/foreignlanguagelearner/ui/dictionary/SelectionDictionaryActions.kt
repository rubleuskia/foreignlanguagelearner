package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRows
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStoreException
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageAvailability
import com.rubleuskia.foreignlanguagelearner.data.translation.OnDeviceTranslator
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCache
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationStatus
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.di.TranslationServices
import com.rubleuskia.foreignlanguagelearner.ui.reader.DictionarySave
import com.rubleuskia.foreignlanguagelearner.ui.reader.ExplanationState
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderDictionaryActions
import com.rubleuskia.foreignlanguagelearner.ui.reader.SelectionExplanation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** The profile objects the actions work on, resolved per call because the active profile can change between screens. */
interface SelectionDictionaryServices {
    val store: DictionaryStore
    val selections: SelectionTranslationCache
}

class HiltSelectionDictionaryServices @Inject constructor(private val translation: TranslationServices) :
    SelectionDictionaryServices {
    override val store: DictionaryStore get() = translation.entry.dictionaryStore()
    override val selections: SelectionTranslationCache get() = translation.entry.selectionTranslations()
}

/**
 * The one [ReaderDictionaryActions] of the app, behind the book reader's and the YouTube reader's docks: "Add to
 * Dictionary" saves through the selection coordinator (the phrase is stored at once, the contextual result or the
 * on-device fallback fills it in), "Undo" removes that entry, the quick translation under the selection is the saved
 * one, else the on-device one, replaced by the contextual result, and "Explain" shows the coordinator's state.
 */
class SelectionDictionaryActions(
    private val services: SelectionDictionaryServices,
    private val translator: OnDeviceTranslator,
    override val wordExplanations: WordExplanationGateway,
    private val scope: CoroutineScope,
) : ReaderDictionaryActions {
    @Inject
    constructor(
        services: HiltSelectionDictionaryServices,
        translator: OnDeviceTranslator,
        wordExplanations: WordExplanationGateway,
    ) : this(services, translator, wordExplanations, CoroutineScope(SupervisorJob()))

    private var lastSave: SelectionTranslationCoordinator? = null

    override suspend fun isInDictionary(preview: SelectionTranslationPreview): Boolean =
        services.store.existing(preview.selectedText, preview.sourceLanguageCode) != null

    override suspend fun addFromSelection(preview: SelectionTranslationPreview): DictionarySave {
        val coordinator = services.selections.coordinator(preview)
        coordinator.saveToDictionary()
        coordinator.state.value.errorMessage?.let { throw DictionaryUnavailableException(it) }
        if (coordinator.savedEntryID == null) {
            throw DictionaryUnavailableException(
                ContextAnalysisError.PERSISTENCE.userMessage,
            )
        }
        lastSave = coordinator
        // A contextual request that is refused at once (cloud analysis off, no account) decides the toast's "Learn how".
        val settled = withTimeoutOrNull(QUICK_FAILURE_MILLIS) {
            coordinator.state.first { it.status !is SelectionTranslationStatus.Translating }
        } ?: coordinator.state.value
        return DictionarySave(needsSetup = settled.failureCode?.needsSetup == true)
    }

    override suspend fun undoLastAdd(): Boolean {
        val coordinator = lastSave ?: return false
        lastSave = null
        coordinator.undoSave()
        return true
    }

    override fun quickTranslation(preview: SelectionTranslationPreview): Flow<String?> = flow {
        val saved = services.store.existing(preview.selectedText, preview.sourceLanguageCode)?.translationText
        if (saved != null) {
            emit(saved)
            return@flow
        }
        val coordinator = services.selections.coordinator(preview)
        val onDevice = preview.cachedTranslation ?: onDeviceTranslation(preview)
        emitAll(
            coordinator.state.map { state ->
                state.selectedTranslation?.takeIf { state.status == SelectionTranslationStatus.Ready } ?: onDevice
            },
        )
    }

    override suspend fun explanation(preview: SelectionTranslationPreview): SelectionExplanation =
        CoordinatorExplanation(services.selections.coordinator(preview), preview, scope)

    override suspend fun saveAnswer(preview: SelectionTranslationPreview, question: String, answer: String) {
        val store = services.store
        val entry = store.existing(preview.selectedText, preview.sourceLanguageCode)
            ?: try {
                store.addFromSelection(preview)
            } catch (error: DictionaryStoreException) {
                throw DictionaryUnavailableException(error.error.userMessage)
            }
        val record = "Q: $question\nA: $answer"
        val note = listOfNotNull(entry.userNote?.takeIf { it.isNotBlank() }, record).joinToString("\n\n")
        store.saveInterpretation(entry.id, entry.selectedSenseText, note)
    }

    /** The on-device translation of the selection when its pack is installed; nothing otherwise. */
    private suspend fun onDeviceTranslation(preview: SelectionTranslationPreview): String? = runCatching {
        val source = preview.sourceLanguageCode
        val target = preview.targetLanguageCode
        if (translator.availability(source, target) != LanguageAvailability.INSTALLED) return null
        translator.translate(preview.selectedText, source, target)
    }.getOrNull()

    private companion object {
        const val QUICK_FAILURE_MILLIS = 250L
    }
}

/** A save the dictionary store refused; [message] is an English `userMessage`. */
class DictionaryUnavailableException(override val message: String) :
    IllegalStateException(
        message,
    ),
    LocalizableFailure {
    override val text: LocalizableMessage get() = LocalizableMessage(message)
}

/** `SelectionTranslationView` over the coordinator of one selection. */
private class CoordinatorExplanation(
    private val coordinator: SelectionTranslationCoordinator,
    private val preview: SelectionTranslationPreview,
    scope: CoroutineScope,
) : SelectionExplanation {
    private val base = ExplanationState(
        original = preview.selectedText,
        sourceTitle = preview.sourceTitle,
        cached = preview.cachedTranslation != null,
    )

    override val state: StateFlow<ExplanationState> = coordinator.state.map { it.toExplanation() }
        .stateIn(scope, SharingStarted.Eagerly, coordinator.state.value.toExplanation())

    override suspend fun start() {
        if (!base.cached) coordinator.start()
    }

    override suspend fun save() = coordinator.saveToDictionary()

    override suspend fun retry() = coordinator.retry()

    override suspend fun dismiss() = coordinator.dismiss()

    private fun SelectionTranslationCoordinator.State.toExplanation(): ExplanationState = base.copy(
        status = when (status) {
            SelectionTranslationStatus.Idle -> ExplanationState.Status.IDLE
            SelectionTranslationStatus.Preparing, SelectionTranslationStatus.Translating -> ExplanationState.Status.TRANSLATING
            SelectionTranslationStatus.Ready -> ExplanationState.Status.READY
            is SelectionTranslationStatus.Failed -> ExplanationState.Status.FAILED
        },
        translation = selectedTranslation,
        explanation = contextExplanation?.takeIf { it.isNotEmpty() },
        wordRows = contextExplanation?.let(::wordRows).orEmpty(),
        sourceSentence = sourceSentence,
        contextUnavailable = contextUnavailable,
        saved = savedEntryID != null,
        failureMessage = (status as? SelectionTranslationStatus.Failed)?.message,
        needsSetup = failureCode?.needsSetup == true,
        errorMessage = errorMessage,
    )

    private fun wordRows(explanation: String): List<ContextWordRow>? = ContextWordRows.build(
        explanation = explanation,
        selectedText = preview.selectedText,
        context = preview.context,
        sourceLanguage = preview.sourceLanguageCode,
        targetLanguage = preview.targetLanguageCode,
    )
}
