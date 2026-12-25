package com.rubleuskia.foreignlanguagelearner.ui.practice

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningAnswerUndo
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewState
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.learning.NextReview
import com.rubleuskia.foreignlanguagelearner.data.learning.RoundStartSummary
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationStatus
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplanations
import java.util.UUID

/** Where the practice screen is: the start sheet, the preview of new phrases, the round, its summary, or nothing to do. */
sealed interface LearningPhase {
    data object Loading : LearningPhase

    /** `RoundStartSheet`: the size picker, the resting switch and the unfinished round, if any. */
    data class Start(
        val selection: LearningRoundSelection = LearningRoundSelection.TEN,
        val includeResting: Boolean = false,
        val summary: RoundStartSummary? = null,
    ) : LearningPhase

    data class Preview(val preview: LearningPreviewState) : LearningPhase

    /** [continued] until the first change of a round opened from its checkpoint, which is stored whatever it holds. */
    data class Round(val round: LearningRoundState, val continued: Boolean = false) : LearningPhase

    /** The round is over; [minutes] and [nextReview] were taken when it completed, the rows follow the entries. */
    data class Complete(val round: LearningRoundState, val minutes: Int, val nextReview: NextReview) : LearningPhase

    /** `emptyView`; [recoveryMessage] is the checkpoint notice (an English key) or null for the default text. */
    data class Empty(val recoveryMessage: String?) : LearningPhase
}

/** The last answer while it can be undone, with what the status line says about it. */
data class PendingUndo(
    val undo: LearningAnswerUndo,
    val right: Boolean,
    /** Seconds until the phrase comes back, when it is not ready now. */
    val waitSeconds: Double?,
) {
    val id: UUID get() = undo.id
    val previousLevel: Int get() = undo.previousLevel
    val savedLevel: Int get() = undo.savedLevel
}

/** A phrase on the completion screen with the level it had when the round started. */
data class CompletionRow(val entry: DictionaryEntryEntity, val previousLevel: Int?)

/** The result in one sentence, when to come back, then what to return to and what moved up (`completionView`). */
data class CompletionSummary(
    val firstTry: Int,
    val total: Int,
    val hadSkips: Boolean,
    val minutes: Int,
    val nextReview: NextReview,
    val again: List<CompletionRow>,
    val progressed: List<CompletionRow>,
    val canStartMore: Boolean,
) {
    val isPreviewOnly: Boolean get() = total == 0
}

/** The two clips of the current card and the fragment the user chose. */
data class CardAudio(
    val selection: PhraseAudioSource? = null,
    val sentence: PhraseAudioSource? = null,
    val mode: PhraseAudioMode = PhraseAudioMode.SELECTION,
) {
    /** `phraseAudio(for:)`: the selection unless the entry has a sentence clip and the user chose it. */
    val source: PhraseAudioSource?
        get() = if (mode == PhraseAudioMode.SENTENCE && sentence != null) sentence else selection
    val hasSentence: Boolean get() = sentence != null

    /** The clip the boundary editor opens on: the one [source] plays. */
    val editingMode: PhraseAudioMode
        get() = if (mode == PhraseAudioMode.SENTENCE && sentence != null) PhraseAudioMode.SENTENCE else PhraseAudioMode.SELECTION
}

/** Everything `LearningSessionView` draws; the view model computes it, the screen only renders. */
data class LearningSessionUiState(
    val language: String,
    val phase: LearningPhase = LearningPhase.Loading,
    val current: DictionaryEntryEntity? = null,
    val revealed: Boolean = false,
    val pendingUndo: PendingUndo? = null,
    val showsSwipeHint: Boolean = false,
    val audio: CardAudio = CardAudio(),
    val playback: PracticePlayback = PracticePlayback(),
    val contextStatus: ContextualTranslationStatus = ContextualTranslationStatus.Idle,
    /** The words of the card's breakdown, and their explanations. */
    val wordRows: List<ContextWordRow> = emptyList(),
    val words: WordExplanations = WordExplanations(),
    val translationDraft: String? = null,
    val contextExpanded: Boolean = false,
    val confirmLeave: Boolean = false,
    val completion: CompletionSummary? = null,
    val error: LocalizableMessage? = null,
) {
    val round: LearningRoundState? get() = (phase as? LearningPhase.Round)?.round
    val preview: LearningPreviewState? get() = (phase as? LearningPhase.Preview)?.preview
    val presentationID: UUID? get() = preview?.currentPresentationID ?: round?.currentPresentationID

    /** What takes the touches: a card's question, its answer, or a screen without cards. */
    val shownHalf: Any get() = presentationID?.let { it to revealed } ?: phase::class

    /** Whether the dictionary will offer this round again: a round without answers has no checkpoint. */
    val canContinueLater: Boolean
        get() = (phase as? LearningPhase.Round)?.let { it.continued || it.round.hasAnswers } ?: false

    /** The system Back closes without a question unless a round is in progress. */
    val interceptsBack: Boolean get() = phase is LearningPhase.Round || phase is LearningPhase.Preview
}
