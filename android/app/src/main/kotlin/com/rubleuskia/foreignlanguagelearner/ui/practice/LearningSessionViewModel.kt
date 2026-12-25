package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningCooldown
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewState
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.core.learning.isReviewEligible
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.activity.ActiveSourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.audioSnapshot
import com.rubleuskia.foreignlanguagelearner.data.dictionary.learningEntry
import com.rubleuskia.foreignlanguagelearner.data.learning.LaunchOutcome
import com.rubleuskia.foreignlanguagelearner.data.learning.LearningLaunch
import com.rubleuskia.foreignlanguagelearner.data.learning.LearningSessionStore
import com.rubleuskia.foreignlanguagelearner.data.learning.NextReview
import com.rubleuskia.foreignlanguagelearner.data.learning.PracticeSettings
import com.rubleuskia.foreignlanguagelearner.data.learning.RoundSetup
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationStatus
import com.rubleuskia.foreignlanguagelearner.data.translation.wordRows
import com.rubleuskia.foreignlanguagelearner.di.PracticeServices
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackControllerFactory
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplainer
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplanations
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import kotlin.math.roundToInt

/** The dictionary rows the state is built from: the entries of the language and the books of the profile. */
private data class ProfileRows(val entries: List<DictionaryEntryEntity>, val items: List<LearningItemEntity>)

/** The user-driven part of the session; everything else is derived from the stored entries. */
private data class SessionControls(
    val phase: LearningPhase = LearningPhase.Loading,
    val setup: RoundSetup? = null,
    val revealed: Boolean = false,
    val pendingUndo: PendingUndo? = null,
    val swipeHintPresentationID: UUID? = null,
    val audioMode: PhraseAudioMode = PhraseAudioMode.SELECTION,
    val selectionAudio: PhraseAudioSource? = null,
    val sentenceAudio: PhraseAudioSource? = null,
    val translationDraft: String? = null,
    val expandedContextID: UUID? = null,
    val confirmLeave: Boolean = false,
    val error: LocalizableMessage? = null,
)

/**
 * The practice session (`LearningSessionView.swift`): the start sheet, the preview of new phrases, the recall
 * cards, the undo window and the summary. The round logic lives in `core`; the writes go through the
 * [LearningSessionStore]; this class keeps the presentation state and the phrase player.
 */
@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class LearningSessionViewModel(
    private val services: PracticeServices,
    private val audio: PracticeAudio,
    private val launch: LearningLaunch?,
    private val now: () -> Instant = Instant::now,
) : ViewModel() {
    @Inject
    constructor(
        handle: SavedStateHandle,
        services: PracticeServices,
        playbackFactory: PlaybackControllerFactory,
    ) : this(
        services,
        playbackFactory.practiceAudio(),
        if (handle.toRoute<Route.Practice>().resume) LearningLaunch.Resume else null,
    )

    private val store: LearningSessionStore get() = services.entry.learningSessions()
    private val practiceSettings: PracticeSettings get() = services.entry.practiceSettings()
    private val contextual get() = services.entry.contextualTranslation()
    private val controls = MutableStateFlow(SessionControls())

    /** The words of the card's breakdown, each with its explanation. */
    val words = WordExplainer(viewModelScope) { services.entry.wordExplanations() }
    private val language = MutableStateFlow<String?>(null)
    private var startedAt: Instant = now()
    private var undoTimer: Job? = null
    private var resolvedFor: Pair<PhraseAudioSourceResolver.EntrySnapshot, List<LearningItemEntity>>? = null
    private val skipped = HashSet<UUID>()
    private var committed: CommittedAnswer? = null

    /** The answer the card on the screen got; [recording] once it is being written. */
    private class CommittedAnswer(val entry: DictionaryEntryEntity, val round: LearningRoundState, val right: Boolean) {
        var recording = false
    }

    /** The contextual translation being made, and the explanations of the words of the saved one. */
    private data class CardContext(val status: ContextualTranslationStatus, val words: WordExplanations)

    val state: StateFlow<LearningSessionUiState> = language.filter { it != null }.flatMapLatest { code ->
        combine(
            controls,
            store.observeEntries(code!!),
            services.entry.dictionaryStore().observeItems(),
            audio.playback,
            combine(contextual.status, words.state) { status, explanations -> CardContext(status, explanations) },
        ) { local, entries, items, playback, context ->
            build(code, local, ProfileRows(entries, items), playback, context)
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        LearningSessionUiState(ActiveSourceLanguage.DEFAULT),
    )

    init {
        viewModelScope.launch {
            val code = ActiveSourceLanguage.current(services.entry.settings())
            language.value = code
            if (launch != null) open(launch) else refreshStart(LearningPhase.Start())
        }
        // A phrase that is gone or lost its translation is skipped, as the `ProgressView().task` of iOS does.
        viewModelScope.launch {
            state.filter { it.presentationID != null && it.current?.isEligible != true }
                .distinctUntilChangedBy { it.presentationID }
                .collect { skipCurrent(it) }
        }
    }

    private suspend fun build(
        code: String,
        local: SessionControls,
        rows: ProfileRows,
        playback: PracticePlayback,
        context: CardContext,
    ): LearningSessionUiState {
        val (entries, items) = rows
        val currentID = (local.phase as? LearningPhase.Preview)?.preview?.currentID
            ?: (local.phase as? LearningPhase.Round)?.round?.currentID
        val current = currentID?.let { id -> entries.firstOrNull { it.id == id } }
        if (current != null) resolveAudio(current, items)
        val presentationID = (local.phase as? LearningPhase.Preview)?.preview?.currentPresentationID
            ?: (local.phase as? LearningPhase.Round)?.round?.currentPresentationID
        val round = (local.phase as? LearningPhase.Round)?.round
        return LearningSessionUiState(
            language = code,
            phase = local.phase,
            current = current,
            revealed = local.revealed,
            pendingUndo = local.pendingUndo,
            showsSwipeHint = round != null && local.revealed &&
                (UiTestFixtures.isUiTesting || local.swipeHintPresentationID == round.currentPresentationID),
            audio = CardAudio(local.selectionAudio, local.sentenceAudio, local.audioMode),
            playback = playback,
            contextStatus = context.status,
            wordRows = current?.wordRows().orEmpty(),
            words = context.words,
            translationDraft = local.translationDraft,
            contextExpanded = presentationID != null && local.expandedContextID == presentationID,
            confirmLeave = local.confirmLeave,
            completion = (local.phase as? LearningPhase.Complete)?.let { completion(it, entries) },
            error = local.error,
        )
    }

    private fun completion(phase: LearningPhase.Complete, entries: List<DictionaryEntryEntity>): CompletionSummary {
        val round = phase.round
        val levels = round.initialLevels.orEmpty()
        val resultIDs = round.selectedIDs.toSet() + levels.keys
        val results = entries.filter { it.id in resultIDs }
        val missed = round.wrongAttemptsByEntry.orEmpty().filter { it.value > 0 }.keys
        val again = results.filter { it.id in missed || it.learningLevel < (levels[it.id] ?: it.learningLevel) }
        val againIDs = again.map { it.id }.toSet()
        return CompletionSummary(
            firstTry = round.completedIDs.count { it !in missed },
            total = round.totalSelectedCount,
            hadSkips = round.skippedIDs.isNotEmpty(),
            minutes = phase.minutes,
            nextReview = phase.nextReview,
            again = again.map { CompletionRow(it, levels[it.id]) },
            progressed = results.filter { it.id !in againIDs }.map { CompletionRow(it, levels[it.id]) },
            canStartMore = phase.nextReview is NextReview.ReadyNow,
        )
    }

    // Start sheet

    fun setSelection(selection: LearningRoundSelection) {
        val start = controls.value.phase as? LearningPhase.Start ?: return
        viewModelScope.launch { refreshStart(start.copy(selection = selection)) }
    }

    fun setIncludeResting(include: Boolean) {
        val start = controls.value.phase as? LearningPhase.Start ?: return
        viewModelScope.launch { refreshStart(start.copy(includeResting = include)) }
    }

    private suspend fun refreshStart(start: LearningPhase.Start) {
        val code = language.value ?: return
        val summary = store.summary(code, start.selection, start.includeResting)
        controls.update { it.copy(phase = start.copy(summary = summary)) }
    }

    fun start() {
        val start = controls.value.phase as? LearningPhase.Start ?: return
        viewModelScope.launch { open(LearningLaunch.New(start.selection, start.includeResting)) }
    }

    fun resume() {
        viewModelScope.launch { open(LearningLaunch.Resume) }
    }

    /** "5 more phrases" on the summary: a new round of five from the same pool rules. */
    fun startMore() {
        viewModelScope.launch { open(LearningLaunch.New(LearningRoundSelection.FIVE, includeResting = false)) }
    }

    private suspend fun open(launch: LearningLaunch) {
        val code = language.value ?: return
        closeAudio()
        undoTimer?.cancel()
        controls.update { it.copy(phase = LearningPhase.Loading, pendingUndo = null, revealed = false) }
        startedAt = now()
        val outcome = try {
            store.launch(code, launch)
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            controls.update { it.copy(phase = LearningPhase.Start(), error = error.localizableMessage) }
            return
        }
        when (outcome) {
            is LaunchOutcome.Resumed -> controls.update {
                it.copy(
                    phase = LearningPhase.Round(outcome.round, continued = true),
                    setup = null,
                )
            }
            is LaunchOutcome.Started -> {
                controls.update { it.copy(setup = outcome.setup) }
                advancePreview(outcome.setup.preview)
            }
            is LaunchOutcome.Empty -> controls.update { it.copy(phase = LearningPhase.Empty(outcome.recoveryMessage)) }
        }
    }

    // Preview

    fun previewAction(action: LearningPreviewAction) {
        val current = state.value.current ?: return
        val preview = state.value.preview ?: return
        closeAudio()
        viewModelScope.launch {
            try {
                val advanced = store.applyPreview(current, preview, preview.currentPresentationID, action) ?: return@launch
                advancePreview(advanced)
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                controls.update { it.copy(error = error.localizableMessage) }
            }
        }
    }

    private suspend fun advancePreview(preview: LearningPreviewState) {
        contextual.cancelCurrentRequest()
        val setup = controls.value.setup
        if (preview.isComplete && setup != null) {
            val round = setup.round(preview)
            if (round.selectedIDs.isEmpty()) {
                complete(round)
            } else {
                controls.update {
                    it.copy(phase = LearningPhase.Round(round), revealed = false)
                }
            }
        } else {
            controls.update { it.copy(phase = LearningPhase.Preview(preview), revealed = false) }
        }
    }

    // Round

    fun reveal() = setRevealed(true)

    fun toggleRevealed() = setRevealed(!controls.value.revealed)

    private fun setRevealed(revealed: Boolean) {
        if (committed != null) return
        controls.update { it.copy(revealed = revealed) }
        val round = controls.value.phase as? LearningPhase.Round ?: return
        if (!revealed || controls.value.swipeHintPresentationID == round.round.currentPresentationID) return
        viewModelScope.launch {
            if (practiceSettings.swipeHintShownCount.first() >= PracticeSettings.SWIPE_HINT_LIMIT) return@launch
            practiceSettings.recordSwipeHintShown()
            controls.update { it.copy(swipeHintPresentationID = round.round.currentPresentationID) }
        }
    }

    /** An answer button: decided and recorded at once. */
    fun answer(right: Boolean) {
        if (commitAnswer(right)) recordAnswer()
    }

    /**
     * The first answer to the card on the screen decides it, and `false` refuses any later one: a swiped card is
     * still flying away when a button can be pressed. [recordAnswer] writes it once the card has left.
     */
    fun commitAnswer(right: Boolean): Boolean {
        val shown = state.value
        val current = shown.current ?: return false
        val round = shown.round ?: return false
        val live = (controls.value.phase as? LearningPhase.Round)?.round
        val answerable = committed == null && controls.value.revealed &&
            live?.currentPresentationID == round.currentPresentationID
        if (!answerable) return false
        committed = CommittedAnswer(current, round, right)
        closeAudio()
        return true
    }

    fun recordAnswer() {
        val answer = committed ?: return
        if (answer.recording) return
        answer.recording = true
        viewModelScope.launch {
            try {
                val outcome = store.answer(answer.entry, answer.round, answer.round.currentPresentationID, answer.right)
                    ?: return@launch
                val wait = LearningCooldown.remainingTime(
                    outcome.entry.learningEntry(),
                    now(),
                    store.preferences(),
                )?.takeIf { it > 0 }
                val pending = PendingUndo(outcome.undo, answer.right, wait)
                val answered = outcome.round
                val phase = if (answered.isComplete) completed(answered) else LearningPhase.Round(answered)
                // One update: observers must never see the undo of an answer next to the round before it, and the
                // last card must not come back for a second answer while the summary is prepared.
                controls.update { it.copy(phase = phase, pendingUndo = pending, revealed = false) }
                scheduleUndoExpiry(pending)
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                controls.update { it.copy(error = error.localizableMessage) }
            } finally {
                // The next card is up, or the card of a failed save may be answered again.
                committed = null
            }
        }
    }

    private fun scheduleUndoExpiry(pending: PendingUndo) {
        undoTimer?.cancel()
        undoTimer = viewModelScope.launch {
            delay(maxOf(0, Duration.between(now(), pending.undo.expiresAt).toMillis()))
            controls.update { if (it.pendingUndo?.id == pending.id) it.copy(pendingUndo = null) else it }
        }
    }

    fun undo() {
        val pending = controls.value.pendingUndo ?: return
        if (committed?.recording == true) return
        // A card still flying away stays in the restored round and will be asked again.
        committed = null
        val round = when (val phase = controls.value.phase) {
            is LearningPhase.Round -> phase.round
            is LearningPhase.Complete -> phase.round
            else -> null
        } ?: return
        viewModelScope.launch {
            try {
                val restored = store.undo(pending.undo, round)
                if (restored == null) {
                    controls.update { it.copy(pendingUndo = null) }
                    return@launch
                }
                closeAudio()
                contextual.cancelCurrentRequest()
                undoTimer?.cancel()
                controls.update { it.copy(phase = LearningPhase.Round(restored), revealed = true, pendingUndo = null) }
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                controls.update { it.copy(error = error.localizableMessage) }
            }
        }
    }

    private suspend fun skipCurrent(state: LearningSessionUiState) {
        val presentationID = state.presentationID ?: return
        if (!skipped.add(presentationID)) return
        closeAudio()
        when (val phase = state.phase) {
            is LearningPhase.Preview -> phase.preview.currentID?.let { id ->
                phase.preview.advance(id, presentationID, learn = false)?.let { advancePreview(it) }
            }
            is LearningPhase.Round -> phase.round.currentID?.let { id ->
                val updated = store.skip(phase.round, id, presentationID) ?: return
                undoTimer?.cancel()
                controls.update { it.copy(pendingUndo = null, revealed = false) }
                if (updated.isComplete) {
                    complete(
                        updated,
                    )
                } else {
                    controls.update { it.copy(phase = LearningPhase.Round(updated)) }
                }
            }
            else -> Unit
        }
    }

    private suspend fun complete(round: LearningRoundState) {
        val phase = completed(round)
        controls.update { it.copy(phase = phase, revealed = false) }
    }

    private suspend fun completed(round: LearningRoundState): LearningPhase.Complete {
        val minutes = maxOf(1, (Duration.between(startedAt, now()).seconds / SECONDS_PER_MINUTE).roundToInt())
        return LearningPhase.Complete(round, minutes, store.nextReview(language.value ?: ActiveSourceLanguage.DEFAULT))
    }

    // Translation

    fun editTranslation() {
        if (controls.value.selectionAudio != null || controls.value.sentenceAudio != null) closeAudio()
        controls.update { it.copy(translationDraft = state.value.current?.translationText.orEmpty()) }
    }

    fun setTranslationDraft(value: String) = controls.update { it.copy(translationDraft = value) }

    fun cancelTranslationEdit() = controls.update { it.copy(translationDraft = null) }

    fun saveTranslation() {
        val draft = controls.value.translationDraft ?: return
        val current = state.value.current ?: return
        viewModelScope.launch {
            try {
                if (draft.isNotBlank()) store.saveTranslation(current.id, draft)
                controls.update { it.copy(translationDraft = null) }
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                controls.update { it.copy(error = error.localizableMessage) }
            }
        }
    }

    fun translateContext() {
        val current = state.value.current ?: return
        viewModelScope.launch { contextual.translateContext(current, allowPhraseFallback = true) }
    }

    fun useContextTranslation() {
        val current = state.value.current ?: return
        val text = current.contextSelectedTranslationText ?: return
        viewModelScope.launch { store.saveTranslation(current.id, text) }
    }

    fun expandContext() = controls.update { it.copy(expandedContextID = state.value.presentationID) }

    // Audio

    fun toggleAudio() {
        val source = state.value.audio.source ?: return
        val current = state.value.current ?: return
        audio.play(source, current.text, PHRASE_AUDIO)
    }

    fun setAudioMode(mode: PhraseAudioMode) {
        if (mode == controls.value.audioMode) return
        closeAudio()
        controls.update { it.copy(audioMode = mode) }
    }

    /** The boundary editor opens over the card: the card's clip stops first, as `stopPlayback` does on iOS. */
    fun stopAudio() = closeAudio()

    private fun closeAudio() = audio.close()

    /** Resolves both clips when the card or its audio changes, so edited boundaries show on return from the editor. */
    private suspend fun resolveAudio(entry: DictionaryEntryEntity, items: List<LearningItemEntity>) {
        val key = entry.audioSnapshot() to items
        if (resolvedFor == key) return
        resolvedFor = key
        val environment = services.entry.phraseAudioEnvironment()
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

    // Leaving

    fun requestLeave() = controls.update { it.copy(confirmLeave = true) }

    fun cancelLeave() = controls.update { it.copy(confirmLeave = false) }

    fun clearError() = controls.update { it.copy(error = null) }

    override fun onCleared() {
        contextual.cancelCurrentRequest()
        audio.release()
    }

    private val DictionaryEntryEntity.isEligible: Boolean get() = learningEntry().isReviewEligible

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val SECONDS_PER_MINUTE = 60.0
        const val PHRASE_AUDIO = "Phrase audio"
    }
}
