package com.rubleuskia.foreignlanguagelearner.ui.reader

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityTracking
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.reader.QuickTranslation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import javax.inject.Inject

/**
 * What the readers need from the dictionary (`SelectionTranslationCoordinator`, `DictionaryEntry` lookups and the
 * quick translation of `ReaderSelectionDock` on iOS). The book reader and the YouTube reader depend on this
 * interface only; `ReaderModule` binds `SelectionDictionaryActions` of `ui/dictionary`, the view-model tests a stub.
 * Every call takes the `SelectionTranslationPreview` the reader builds for the selection (`preview(for:)`), which
 * carries the text, the language, the context and the audio identity.
 */
interface ReaderDictionaryActions {
    /** The explanation of one word of a breakdown, for the "Explain" sheet. */
    val wordExplanations: WordExplanationGateway

    /** True when the selected text is already a dictionary entry in its language ("In Dictionary"). */
    suspend fun isInDictionary(preview: SelectionTranslationPreview): Boolean

    /**
     * Save the selection as a dictionary entry now; the contextual or on-device translation fills it in later.
     * Throws with the message the toast should show when the entry could not be stored.
     */
    suspend fun addFromSelection(preview: SelectionTranslationPreview): DictionarySave

    /** Reverts the last [addFromSelection]; returns false when there is nothing to undo. */
    suspend fun undoLastAdd(): Boolean

    /**
     * The translation shown under the selected text: the saved one, else the on-device one, replaced by the
     * contextual result once it arrives; or why there is none.
     */
    fun quickTranslation(preview: SelectionTranslationPreview): Flow<QuickTranslation>

    /** Downloads the language packs the quick translation needs; [quickTranslation] follows the download. */
    fun downloadLanguages(preview: SelectionTranslationPreview)

    /** The contextual translation of the selection for the "Explain" and "Sentence" sheets. */
    suspend fun explanation(preview: SelectionTranslationPreview): SelectionExplanation

    /**
     * "Save answer" of the "Ask about the sentence" sheet: the sentence becomes a dictionary entry if it is not one
     * yet (with the preview's audio and cached translation), and `Q: question / A: answer` is appended to its note.
     * Throws with the message to show when the entry could not be stored.
     */
    suspend fun saveAnswer(preview: SelectionTranslationPreview, question: String, answer: String)
}

/** The outcome of a save: [needsSetup] when contextual translation failed for want of an account or the setting. */
data class DictionarySave(val needsSetup: Boolean)

/** `SelectionTranslationView` on iOS: the request the sheet shows, its result and the save through it. */
interface SelectionExplanation {
    val state: StateFlow<ExplanationState>

    /** Starts the contextual request unless a result is already there. */
    suspend fun start()

    /** "Add to Dictionary" on the sheet. */
    suspend fun save()

    suspend fun retry()

    /** Closing the sheet abandons an unsaved request. */
    suspend fun dismiss()
}

data class ExplanationState(
    val original: String,
    val sourceTitle: String,
    /** The sheet opened on a saved sentence translation: no request, the translation is shown as is. */
    val cached: Boolean = false,
    val status: Status = Status.IDLE,
    val translation: String? = null,
    val explanation: String? = null,
    /** The words of [explanation]; empty when it does not divide into them. */
    val wordRows: List<ContextWordRow> = emptyList(),
    val sourceSentence: String? = null,
    val contextUnavailable: Boolean = false,
    val saved: Boolean = false,
    /** Why the request failed, already the English `userMessage`; the sheet localizes it. */
    val failureMessage: String? = null,
    val failureCode: ContextAnalysisError? = null,
    /** A persistence error of the save. */
    val errorMessage: String? = null,
) {
    enum class Status { IDLE, TRANSLATING, READY, FAILED }
}

/** The reading-time recorder (`.readingActivity` on iOS): reading while the screen is open, listening while sound plays. */
interface ReaderActivityTracking {
    fun startReading(itemID: UUID)

    fun startListening(itemID: UUID)

    fun stop()
}

/** The reader's recorder is the app-wide [ActivityTracking] of the activity phase. */
class ActivityReaderTracking @Inject constructor(private val tracking: ActivityTracking) : ReaderActivityTracking {
    override fun startReading(itemID: UUID) = tracking.startReading(itemID)

    override fun startListening(itemID: UUID) = tracking.startListening(itemID)

    override fun stop() = tracking.stop()
}
