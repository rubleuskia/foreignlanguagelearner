package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.data.dictionary.PhraseAudioBoundaryRules
import com.rubleuskia.foreignlanguagelearner.data.dictionary.PhraseAudioBoundaryRules.Bounds
import com.rubleuskia.foreignlanguagelearner.data.dictionary.audioSnapshot
import com.rubleuskia.foreignlanguagelearner.di.TranslationServices
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackControllerFactory
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import com.rubleuskia.foreignlanguagelearner.ui.Route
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

/** `PhraseAudioBoundaryEditor` as the screen draws it. */
data class PhraseAudioEditorUiState(
    val loaded: Boolean = false,
    val title: String = "",
    val source: PhraseAudioSource? = null,
    val automatic: Bounds? = null,
    val bounds: Bounds? = null,
    val trackDuration: Double = 0.0,
    val zoomed: Boolean = true,
    val editingEnd: Boolean = false,
    /** "Earlier" is selected first, as in `PhraseAudioBoundaryEditor`. */
    val later: Boolean = false,
    /** One grid step, the editor's default shift on iOS. */
    val amountText: String = DEFAULT_SHIFT_TEXT,
    val resetRequested: Boolean = false,
    val isPreviewing: Boolean = false,
    val invalidAmount: Boolean = false,
    val saved: Boolean = false,
    val error: String? = null,
) {
    val window: ClosedFloatingPointRange<Double>
        get() = bounds?.let {
            if (zoomed) PhraseAudioBoundaryRules.window(it, trackDuration) else 0.0..trackDuration
        } ?: 0.0..1.0
    val isValid: Boolean get() = bounds?.let { PhraseAudioBoundaryRules.isValid(it, trackDuration) } == true
    val isManual: Boolean get() = bounds != null && bounds != automatic

    companion object {
        const val DEFAULT_SHIFT_TEXT = "0.1"
    }
}

@HiltViewModel
@Suppress("TooManyFunctions")
class PhraseAudioEditorViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val translation: TranslationServices,
    playbackFactory: PlaybackControllerFactory,
) : ViewModel() {
    private val route = handle.toRoute<Route.PhraseAudioEditor>()
    private val entryID = UUID.fromString(route.entryID)
    val mode: PhraseAudioMode = PhraseAudioMode.valueOf(route.mode)
    private val player: PhraseAudioPlayer = playbackFactory.phrasePlayer()
    private val controls = MutableStateFlow(PhraseAudioEditorUiState())

    val state: StateFlow<PhraseAudioEditorUiState> = combine(controls, player.state) { local, playback ->
        local.copy(isPreviewing = playback.isPlaying && playback.hasItem)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), PhraseAudioEditorUiState())

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val store = translation.entry.dictionaryStore()
        val entry = store.get(entryID) ?: return
        val items = PhraseAudioSourceResolver.snapshots(
            store.items().map { it.audioSnapshot() },
            entry.localSourceItemID,
            entry.sourceItemID,
        )
        val environment = translation.entry.phraseAudioEnvironment()
        val snapshot = entry.audioSnapshot()
        val (current, automatic) = withContext(Dispatchers.IO) {
            PhraseAudioSourceResolver.resolve(snapshot, items, environment, mode, includePadding = false) to
                PhraseAudioSourceResolver.resolve(snapshot, items, environment, mode, ignoreManualRange = true, includePadding = false)
        }
        val item = items.firstOrNull { it.id == (entry.localSourceItemID ?: entry.sourceItemID) }
        val duration = item?.tracks?.firstOrNull { it.id == entry.sourceTrackID }?.duration ?: item?.duration ?: 0.0
        controls.update {
            it.copy(
                loaded = true,
                title = entry.text,
                source = current ?: automatic,
                automatic = automatic?.identity?.range?.let { range -> Bounds(range.start, range.endInclusive) },
                bounds = (current ?: automatic)?.identity?.range?.let { range ->
                    Bounds(
                        range.start,
                        range.endInclusive,
                    )
                },
                trackDuration = duration,
            )
        }
    }

    fun setZoomed(value: Boolean) = controls.update { it.copy(zoomed = value) }

    fun setEditingEnd(value: Boolean) = controls.update { it.copy(editingEnd = value) }

    fun setLater(value: Boolean) = controls.update { it.copy(later = value) }

    fun setAmountText(value: String) = controls.update { it.copy(amountText = value, invalidAmount = false) }

    /** A slider handle moved: start or end on the 0.1 s grid, never crossing the other. */
    fun changeBoundary(value: Double, isEnd: Boolean) = controls.update { state ->
        val bounds = state.bounds ?: return@update state
        state.copy(
            bounds = PhraseAudioBoundaryRules.changedBoundary(bounds, value, isEnd, state.trackDuration),
            resetRequested = false,
        )
    }

    fun applyShift() = controls.update { state ->
        val bounds = state.bounds ?: return@update state
        val amount = PhraseAudioBoundaryRules.amount(state.amountText)
        if (amount == null) return@update state.copy(invalidAmount = true)
        val shifted = PhraseAudioBoundaryRules.shifted(bounds, amount, state.later, state.editingEnd)
        if (!PhraseAudioBoundaryRules.isValid(
                shifted,
                state.trackDuration,
            )
        ) {
            return@update state.copy(invalidAmount = true)
        }
        state.copy(bounds = shifted, resetRequested = false, invalidAmount = false)
    }

    fun resetToAutomatic() = controls.update { it.copy(bounds = it.automatic, resetRequested = true) }

    fun togglePreview() {
        val state = controls.value
        val source = state.source ?: return
        val bounds = state.bounds ?: return
        if (state.isPreviewing) {
            player.pause()
            return
        }
        player.play(source.copy(identity = source.identity.copy(range = bounds.range)), title = state.title)
    }

    fun save() {
        val state = controls.value
        val bounds = state.bounds ?: return
        if (!state.isValid) {
            controls.update { it.copy(invalidAmount = true) }
            return
        }
        viewModelScope.launch {
            val store = translation.entry.dictionaryStore()
            val manual = if (state.resetRequested || bounds == state.automatic) null else bounds
            val saved = store.saveManualAudioBounds(entryID, mode, manual)
            player.close()
            controls.update { if (saved == null) it.copy(error = SAVE_ERROR) else it.copy(saved = true) }
        }
    }

    fun clearError() = controls.update { it.copy(error = null) }

    override fun onCleared() = player.release()

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        const val SAVE_ERROR = "Could not save audio boundaries. Please try again."
    }
}
