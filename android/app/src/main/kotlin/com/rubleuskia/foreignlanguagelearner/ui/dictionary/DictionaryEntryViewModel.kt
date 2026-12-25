package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.audioSnapshot
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationStatus
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageAvailability
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageModelDownloads
import com.rubleuskia.foreignlanguagelearner.data.translation.ModelDownloadState
import com.rubleuskia.foreignlanguagelearner.data.translation.OnDeviceTranslator
import com.rubleuskia.foreignlanguagelearner.data.translation.wordRows
import com.rubleuskia.foreignlanguagelearner.di.TranslationServices
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackControllerFactory
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplainer
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplanations
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/** The phrase page (`DictionaryEntryPage.swift`) as the screen draws it. */
data class DictionaryEntryUiState(
    val entry: DictionaryEntryEntity? = null,
    val item: LearningItemEntity? = null,
    val loaded: Boolean = false,
    val translationDraft: String? = null,
    val senseDraft: String? = null,
    val noteDraft: String? = null,
    val contextStatus: ContextualTranslationStatus = ContextualTranslationStatus.Idle,
    val wordRows: List<ContextWordRow> = emptyList(),
    val explanations: WordExplanations = WordExplanations(),
    val selectionAudio: PhraseAudioSource? = null,
    val sentenceAudio: PhraseAudioSource? = null,
    val playing: PhraseAudioSource.Identity? = null,
    val isPlaying: Boolean = false,
    val availability: LanguageAvailability? = null,
    /** How "Translate again" goes while [entry] keeps its translation; `null` when nothing was asked for. */
    val replacement: TranslationStatus? = null,
    val download: ModelDownloadState = ModelDownloadState.Idle,
    val confirmDelete: Boolean = false,
    val confirmReplace: Boolean = false,
    val deleted: Boolean = false,
    val error: String? = null,
) {
    val hasTranslation: Boolean get() = entry?.hasTranslation == true
    val canOpenBook: Boolean get() = entry?.localSourceItemID != null && item != null

    /** What "Share" sends: the phrase and its translation, as `DictionaryEntryPage.shareText`. */
    val shareText: String
        get() = listOfNotNull(entry?.text, entry?.translationText?.takeIf { it.isNotEmpty() }).joinToString(" — ")
    val needsDownload: Boolean
        get() = entry?.translationStatus == TranslationStatus.NEEDS_DOWNLOAD || availability == LanguageAvailability.SUPPORTED
}

private data class EntryControls(
    val translationDraft: String? = null,
    val senseDraft: String? = null,
    val noteDraft: String? = null,
    val selectionAudio: PhraseAudioSource? = null,
    val sentenceAudio: PhraseAudioSource? = null,
    val availability: LanguageAvailability? = null,
    val confirmDelete: Boolean = false,
    val confirmReplace: Boolean = false,
    val deleted: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
@Suppress("TooManyFunctions")
class DictionaryEntryViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val translation: TranslationServices,
    private val translator: OnDeviceTranslator,
    playbackFactory: PlaybackControllerFactory,
) : ViewModel() {
    val entryID: UUID = UUID.fromString(handle.toRoute<Route.DictionaryEntry>().entryID)
    private val store: DictionaryStore get() = translation.entry.dictionaryStore()
    private val contextual get() = translation.entry.contextualTranslation()
    private val downloads: LanguageModelDownloads get() = translation.entry.modelDownloads()
    private val player: PhraseAudioPlayer = playbackFactory.phrasePlayer()
    private val controls = MutableStateFlow(EntryControls())

    /** The words of the context breakdown, each with its explanation. */
    val words = WordExplainer(viewModelScope) { translation.entry.wordExplanations() }
    private var resolvedFor: Pair<DictionaryEntryEntity, LearningItemEntity?>? = null

    val state: StateFlow<DictionaryEntryUiState> = combine(
        controls,
        store.observe(entryID),
        store.observeItems(),
        combine(contextual.status, words.state) { status, explanations -> status to explanations },
        combine(
            player.openedIdentity,
            player.state,
            combine(downloads.state, translation.entry.dictionaryTranslation().replacements, ::Pair),
        ) { opened, playback, progress -> Triple(opened, playback, progress) },
    ) { local, entry, items, (contextStatus, explanations), playback ->
        val item = entry?.let { current -> items.firstOrNull { it.id == (current.localSourceItemID ?: current.sourceItemID) } }
        if (entry != null) resolveAudio(entry, item, items)
        val (opened, playbackState, progress) = playback
        val (download, replacements) = progress
        DictionaryEntryUiState(
            entry = entry,
            item = item,
            loaded = true,
            translationDraft = local.translationDraft,
            senseDraft = local.senseDraft,
            noteDraft = local.noteDraft,
            contextStatus = contextStatus,
            wordRows = entry?.wordRows().orEmpty(),
            explanations = explanations,
            selectionAudio = local.selectionAudio,
            sentenceAudio = local.sentenceAudio,
            playing = opened,
            isPlaying = playbackState.isPlaying,
            availability = local.availability,
            replacement = replacements[entryID],
            download = entry?.let { download[LanguageModelDownloads.pairKey(it.sourceLanguageCode, it.targetLanguageCode)] }
                ?: ModelDownloadState.Idle,
            confirmDelete = local.confirmDelete,
            confirmReplace = local.confirmReplace,
            deleted = local.deleted,
            error = local.error,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), DictionaryEntryUiState())

    init {
        translation.entry.dictionaryTranslation().forgetFailedReplacement(entryID)
        viewModelScope.launch {
            val entry = store.get(entryID) ?: return@launch
            val availability = runCatching {
                translator.availability(
                    entry.sourceLanguageCode,
                    entry.targetLanguageCode,
                )
            }.getOrNull()
            controls.update { it.copy(availability = availability) }
        }
    }

    // Translation

    fun editTranslation() = controls.update { it.copy(translationDraft = state.value.entry?.translationText.orEmpty()) }

    fun setTranslationDraft(value: String) = controls.update { it.copy(translationDraft = value) }

    fun cancelTranslationEdit() = controls.update { it.copy(translationDraft = null) }

    fun saveTranslation() {
        val draft = controls.value.translationDraft ?: return
        viewModelScope.launch {
            if (draft.isNotBlank()) {
                translation.entry.dictionaryTranslation().cancel(entryID)
                store.saveTranslation(entryID, draft)
            }
            controls.update { it.copy(translationDraft = null) }
        }
    }

    /** "Translate now": retries a failed or waiting entry; a missing pack goes to the download state. */
    fun translateNow() {
        val entry = state.value.entry ?: return
        viewModelScope.launch {
            if (state.value.needsDownload) return@launch
            translation.entry.dictionaryTranslation().retry(entry)
        }
    }

    fun requestReplaceTranslation() = controls.update { it.copy(confirmReplace = true) }

    fun cancelReplace() = controls.update { it.copy(confirmReplace = false) }

    /** "Translate again": queues the entry first; its translation stays until the new one is there. */
    fun confirmReplace() {
        val entry = state.value.entry ?: return
        controls.update { it.copy(confirmReplace = false) }
        viewModelScope.launch { translation.entry.dictionaryTranslation().force(entry) }
    }

    /** "Download the language": once the pack is there, every entry of the pair waiting for it is translated. */
    fun downloadLanguage(allowCellular: Boolean) {
        val entry = state.value.entry ?: return
        downloads.clearFailure(entry.sourceLanguageCode, entry.targetLanguageCode)
        downloads.download(entry.sourceLanguageCode, entry.targetLanguageCode, allowCellular) {
            controls.update { it.copy(availability = LanguageAvailability.INSTALLED) }
            translation.entry.dictionaryTranslation().languagePackInstalled(
                entry.sourceLanguageCode,
                entry.targetLanguageCode,
            )
        }
    }

    // Context

    fun translateContext() {
        val entry = state.value.entry ?: return
        viewModelScope.launch { contextual.translateContext(entry, allowPhraseFallback = true) }
    }

    fun clearContextError() = contextual.clearError()

    fun useContextTranslation() {
        val text = state.value.entry?.contextSelectedTranslationText ?: return
        viewModelScope.launch { store.saveTranslation(entryID, text) }
    }

    // Interpretation

    fun setSenseDraft(value: String) = controls.update { it.copy(senseDraft = value) }

    fun setNoteDraft(value: String) = controls.update { it.copy(noteDraft = value) }

    fun saveInterpretation() {
        val entry = state.value.entry ?: return
        val sense = controls.value.senseDraft ?: entry.selectedSenseText
        val note = controls.value.noteDraft ?: entry.userNote
        viewModelScope.launch {
            store.saveInterpretation(entryID, sense, note)
            controls.update { it.copy(senseDraft = null, noteDraft = null) }
        }
    }

    // Level

    fun setLevel(level: Int) {
        viewModelScope.launch { store.setLevel(entryID, level) }
    }

    fun markLearnt() = setLevel(LearningLevel.LEARNT)

    fun startAgain() = setLevel(LearningLevel.NEW)

    // Audio

    fun togglePlayback(source: PhraseAudioSource) {
        val entry = state.value.entry ?: return
        player.play(source, title = entry.text)
    }

    // Deletion

    fun requestDelete() = controls.update { it.copy(confirmDelete = true) }

    fun cancelDelete() = controls.update { it.copy(confirmDelete = false) }

    fun confirmDelete() {
        controls.update { it.copy(confirmDelete = false) }
        viewModelScope.launch {
            player.close()
            store.delete(entryID)
            controls.update { it.copy(deleted = true) }
        }
    }

    fun clearError() = controls.update { it.copy(error = null) }

    override fun onCleared() = player.release()

    /** Resolves both clips off the main thread when the entry or its book changed. */
    private suspend fun resolveAudio(
        entry: DictionaryEntryEntity,
        item: LearningItemEntity?,
        items: List<LearningItemEntity>,
    ) {
        val key = entry to item
        if (resolvedFor == key) return
        resolvedFor = key
        val environment = translation.entry.phraseAudioEnvironment()
        val snapshots = PhraseAudioSourceResolver.snapshots(
            items.map { it.audioSnapshot() },
            entry.localSourceItemID,
            entry.sourceItemID,
        )
        val resolved = withContext(Dispatchers.IO) {
            val snapshot = entry.audioSnapshot()
            PhraseAudioSourceResolver.resolve(snapshot, snapshots, environment, PhraseAudioMode.SELECTION) to
                PhraseAudioSourceResolver.resolve(snapshot, snapshots, environment, PhraseAudioMode.SENTENCE)
        }
        controls.update { it.copy(selectionAudio = resolved.first, sentenceAudio = resolved.second) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
