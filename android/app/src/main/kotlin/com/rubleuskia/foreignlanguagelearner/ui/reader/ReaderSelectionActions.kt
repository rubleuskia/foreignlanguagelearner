package com.rubleuskia.foreignlanguagelearner.ui.reader

import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioTiming
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.playback.TrackTranscriptLoader
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import com.rubleuskia.foreignlanguagelearner.reader.DockAudioState
import com.rubleuskia.foreignlanguagelearner.reader.QuickTranslation
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSelectionModel
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSentenceTranslation
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** What the selection refers to: the document on screen, the book and the track it belongs to. */
data class SelectionSource(
    val item: LearningItemEntity,
    val document: TranscriptDocument,
    /** The active track while the track transcript is shown; `null` for the full text and legacy items. */
    val track: LearningTrack?,
    val timed: Boolean,
)

/**
 * The dock's actions on the current selection (`readerSelectionDock` and `preview(for:)` on iOS): the preview
 * with its audio range, "Add to Dictionary" with undo through [ReaderDictionaryActions], "Listen" on the phrase
 * player, "Explain" and "Sentence" as the contextual sheet in [explanation], which plays the same audio at the
 * phrase player's speed. The transcript changing under a selection rejects the action instead of saving a
 * misaligned phrase.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderSelectionActions(
    private val scope: CoroutineScope,
    private val dictionary: ReaderDictionaryActions,
    /** `null` in a reader without phrase audio (a video). */
    private val phrasePlayer: (() -> PhraseAudioPlayer)?,
    private val bookDirectory: (UUID) -> File,
    private val source: () -> SelectionSource?,
    private val onMessage: (ReaderMessage) -> Unit,
) {
    val model = ReaderSelectionModel()

    private val mutableDock = MutableStateFlow(DockState())
    val dock: StateFlow<DockState> = mutableDock

    private val mutableExplanation = MutableStateFlow<SelectionExplanation?>(null)

    /** The open "Explain" or "Sentence" sheet; `null` when none is shown. */
    val explanation: StateFlow<SelectionExplanation?> = mutableExplanation

    /** The words of the breakdown on the sheet, each with its explanation. */
    val words = WordExplainer(scope) { dictionary.wordExplanations }

    /** Whether the audio of what the sheet shows plays; `null` while the sheet is closed or the phrase has no audio. */
    val explanationAudio: Flow<DockAudioState?> =
        combine(explanation, dock) { sheet, _ -> sheet != null }.flatMapLatest { open ->
            if (open) audioState(audioSource(sheetUsesSentence)) else flowOf(null)
        }

    /** The speed of the phrase player (`PlaybackRateMenu` on the iOS sheet), shared with "Listen" on the dock. */
    val phraseRate: Flow<PlaybackRate> = flow {
        emitAll(activePlayer()?.state?.map { it.rate } ?: flowOf(PlaybackRate.NORMAL))
    }

    private var lookupJob: Job? = null
    private var audioSource: PhraseAudioSource? = null
    private var sentenceSource: PhraseAudioSource? = null
    private var player: PhraseAudioPlayer? = null

    /** Whether the open sheet shows the sentence around the selection rather than the selection itself. */
    private var sheetUsesSentence = false

    private val audioEnvironment = object : PhraseAudioEnvironment {
        override fun mediaPath(itemID: UUID, filename: String): String = File(bookDirectory(itemID), filename).path

        override fun fileExists(path: String): Boolean = File(path).isFile

        override fun loadTrackDocument(itemID: UUID, track: LearningTrack): TranscriptDocument? =
            runCatching { TrackTranscriptLoader.load(track, bookDirectory(itemID)) }.getOrNull()
    }

    /** The transcript reported a new selection (or none): refresh the dock's dictionary state and audio. */
    fun update(selection: ReaderTextSelection?) {
        model.update(selection)
        lookupJob?.cancel()
        audioSource = null
        sentenceSource = null
        mutableDock.update {
            it.copy(inDictionary = false, quickTranslation = QuickTranslation(), audio = null)
        }
        val current = selection ?: return
        val context = source() ?: return
        val preview = preview(current, context, report = false) ?: return
        lookupJob = scope.launch {
            val inDictionary = runCatching { dictionary.isInDictionary(preview) }.getOrDefault(false)
            val resolved = withContext(Dispatchers.IO) { audioEnvironment.audio(preview, context) }
            audioSource = resolved
            sentenceSource = withContext(Dispatchers.IO) { audioEnvironment.audio(preview, context, sentence = true) }
            mutableDock.update { it.copy(inDictionary = inDictionary, audio = resolved?.let { DockAudioState(false) }) }
            launch {
                combine(dictionary.quickTranslation(preview), audioState(resolved)) { translation, audio ->
                    translation to audio
                }.collect { (translation, audio) -> mutableDock.update { it.copy(quickTranslation = translation, audio = audio) } }
            }
        }
    }

    /** "Download languages" on the dock, in place of the quick translation that needs them. */
    fun downloadLanguages() {
        val selection = model.selection ?: return
        val context = source() ?: return
        dictionary.downloadLanguages(preview(selection, context) ?: return)
    }

    fun clear() {
        model.clear()
        update(null)
    }

    fun add() {
        val selection = model.selection ?: return
        val context = source() ?: return
        val preview = preview(selection, context) ?: return
        scope.launch {
            try {
                val save = dictionary.addFromSelection(preview)
                model.toast = ReaderSelectionModel.Toast(canUndo = true, needsSetup = save.needsSetup)
                clear()
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                model.toast = ReaderSelectionModel.Toast(failure = error.localizableMessage)
            }
        }
    }

    fun undo() {
        model.toast = null
        scope.launch { dictionary.undoLastAdd() }
    }

    /** "Explain": the contextual translation of the selection in a sheet. */
    fun explain() {
        val selection = model.selection ?: return
        val context = source() ?: return
        sheetUsesSentence = false
        open(preview(selection, context) ?: return)
    }

    /** "Sentence": the saved auto-translation of the sentence around the selection, in the same sheet. */
    fun sentence() {
        val sentence = model.selection?.sentence ?: return
        val context = source() ?: return
        val preview = preview(sentence.selection, context) ?: return
        sheetUsesSentence = true
        open(preview.copy(cachedTranslation = sentence.translation))
    }

    fun closeExplanation() {
        val current = mutableExplanation.value ?: return
        mutableExplanation.value = null
        scope.launch { current.dismiss() }
    }

    /** "Add to Dictionary" on the sheet; the dock's toast reports it, as the iOS sheet does on close. */
    fun saveFromExplanation() {
        val current = mutableExplanation.value ?: return
        scope.launch { current.save() }
    }

    fun retryExplanation() {
        val current = mutableExplanation.value ?: return
        scope.launch { current.retry() }
    }

    /** Play the selection's audio, or the whole sentence around it ("Listen" and "Sentence" on the dock). */
    fun listen(sentence: Boolean = false) {
        val audio = audioSource(sentence) ?: return
        activePlayer()?.play(audio)
    }

    fun pause() {
        player?.pause()
    }

    /** "▶" on the sheet: the audio of what the sheet shows, the selection or its sentence. */
    fun listenExplanation() = listen(sentence = sheetUsesSentence)

    fun setPhraseRate(rate: PlaybackRate) {
        activePlayer()?.playback?.setRate(rate)
    }

    /** The preview of the sentence around the selection, for the "Ask about the sentence" sheet. */
    internal fun sentencePreview(sentence: ReaderSentenceTranslation): SelectionTranslationPreview? {
        val context = source() ?: return null
        return preview(sentence.selection, context, report = false)?.copy(cachedTranslation = sentence.translation)
    }

    /** Whether the sentence's audio plays, or `null` when the sentence has no audio. */
    internal fun sentenceAudio(): Flow<DockAudioState?> = audioState(sentenceSource)

    fun dismissToast() {
        model.toast = null
    }

    fun release() {
        lookupJob?.cancel()
        closeExplanation()
        player?.release()
        player = null
    }

    private fun open(preview: SelectionTranslationPreview) {
        scope.launch {
            val opened = dictionary.explanation(preview)
            mutableExplanation.value?.dismiss()
            words.close()
            mutableExplanation.value = opened
            opened.start()
        }
    }

    private fun activePlayer(): PhraseAudioPlayer? = player ?: phrasePlayer?.invoke()?.also { player = it }

    private fun audioSource(sentence: Boolean): PhraseAudioSource? =
        if (sentence) sentenceSource ?: audioSource else audioSource

    private fun audioState(resolved: PhraseAudioSource?) = flow {
        val active = if (resolved == null) null else activePlayer()
        if (resolved == null || active == null) {
            emit(null)
            return@flow
        }
        combine(active.state, active.openedIdentity) { state, opened ->
            DockAudioState(isPlaying = opened == resolved.identity && state.wantsToPlay)
        }.collect { emit(it) }
    }

    /** `BookReaderView.preview(for:)`: built at action time; a stale selection is rejected, not misaligned. */
    private fun preview(
        selection: ReaderTextSelection,
        context: SelectionSource,
        report: Boolean = true,
    ): SelectionTranslationPreview? {
        val document = context.document
        if (selection.range.end > document.text.length) {
            if (report) onMessage(ReaderMessage(R.string.the_transcript_changed_select_the_text_again))
            return null
        }
        val track = context.track
        val duration = track?.duration ?: context.item.duration
        val audio = if (context.timed) PhraseAudioTiming.range(selection.range, document, duration) else null
        // The dictionary stores the book's own track id; a legacy item has no track rows and plays from the item file.
        val trackID = track?.id?.takeIf { context.item.tracks.isNotEmpty() }
        return SelectionTranslationPreview(
            selectedText = selection.text,
            sourceLanguageCode = context.item.sourceLanguageCode,
            context = selection.context,
            sourceItemID = context.item.id,
            sourceTitle = context.item.title,
            audioRange = audio,
            phraseAudioRange = audio?.let { PhraseAudioTiming.sentenceRange(selection.range, document, duration) },
            sourceTrackID = if (audio == null) null else trackID,
            segmentIndex = if (context.timed) selection.segment else null,
        )
    }
}

/** The audio of what the [preview] selects in the book of [context], or of the whole sentence around it. */
private fun PhraseAudioEnvironment.audio(
    preview: SelectionTranslationPreview,
    context: SelectionSource,
    sentence: Boolean = false,
): PhraseAudioSource? {
    val chosen = if (sentence) preview.copy(audioRange = preview.phraseAudioRange ?: return null) else preview
    val item = context.item
    val snapshot = PhraseAudioSourceResolver.ItemSnapshot.of(
        id = item.id,
        title = item.title,
        mediaFilename = item.mediaFilename,
        duration = item.duration,
        segments = item.segments,
        resourceRevision = item.resourceRevision,
        tracks = item.tracks,
    )
    return PhraseAudioSourceResolver.resolve(chosen, listOf(snapshot), this)
}
