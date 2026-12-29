package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.learning.BookSentenceRanges
import com.rubleuskia.foreignlanguagelearner.core.learning.BookText
import com.rubleuskia.foreignlanguagelearner.core.learning.SelectionPassage
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParser
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTextIndex
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.playback.TrackTranscriptLoader
import com.rubleuskia.foreignlanguagelearner.data.translation.BookAutoTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingCompletionService
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingScope
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackItem
import com.rubleuskia.foreignlanguagelearner.reader.ChapterPickerSnapshot
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSentenceTranslation
import com.rubleuskia.foreignlanguagelearner.reader.ReaderText
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextLayout
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection
import com.rubleuskia.foreignlanguagelearner.reader.ReaderVocabulary
import com.rubleuskia.foreignlanguagelearner.reader.TranslatedSentence
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlin.math.abs

/**
 * The port of `BookReaderView` and the local `ReaderView`: opens the book on a [BookPlaybackController], loads
 * the active track's transcript or the full text, builds the reader text and vocabulary marks, and keeps the
 * reading state (positions every five seconds and on leaving, the reading offset, track completion at the end
 * of the audio). The screen renders [state] and calls the actions below; the dock goes through [selection], the
 * auto-translation of the visible page through the profile's `BookAutoTranslationCoordinator`.
 */
@HiltViewModel
@Suppress("TooManyFunctions")
class ReaderViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val environment: ReaderEnvironment,
    players: ReaderPlayers,
    mediaLocator: BookMediaLocator,
    dictionary: ReaderDictionaryActions,
    private val activity: ReaderActivityTracking,
) : ViewModel() {
    val itemID: UUID = UUID.fromString(handle.toRoute<Route.Reader>().itemID)

    private val controller = players.bookController(mediaLocator)

    /** Held, not looked up again: the profile may be closed or switched by the time [onCleared] closes it. */
    private val autoTranslation: BookAutoTranslationCoordinator = environment.autoTranslation
    private val local = MutableStateFlow(Local())
    private val document = MutableStateFlow<TranscriptDocument?>(null)
    private val textIndex = MutableStateFlow<Pair<String, VocabularyTextIndex>?>(null)
    private val persistScope = CoroutineScope(SupervisorJob() + environment.io)
    private var onScreen = false
    private var currentItem: LearningItemEntity? = null
    private var openedRevision: String? = null
    private var transcriptKey: String? = null
    private var transcriptJob: Job? = null
    private var completionJob: Job? = null
    private var offsetJob: Job? = null
    private var pendingPlace: ReadingPlace? = null
    private var placeJob: Job? = null
    private var shownTrackID: String? = null

    /** The controller reports the chapter it opens on before `open` has restored it. */
    private var opening = false

    /** The place in the full text, which chapters without a timed transcript share. */
    private var fullTextOffset: Int? = null
    private var lastSavedLocal = 0.0

    val selection = ReaderSelectionActions(
        scope = viewModelScope,
        dictionary = dictionary,
        phrasePlayer = players::phrasePlayer,
        bookDirectory = environment::bookDirectory,
        source = ::selectionSource,
        onMessage = { message -> local.update { it.copy(message = message) } },
    )

    /** The "Ask about the sentence" sheet (`docs/PARALLEL_TEXT.md` §3). */
    val questions = SentenceQuestionActions(
        scope = viewModelScope,
        gateway = environment.questions,
        dictionary = dictionary,
        selection = selection,
        source = ::selectionSource,
    )

    /** The Media3 player behind the book controller, for the video surface. */
    val player: Player get() = controller.playback.player

    private data class Local(
        val mode: ReadingMode = ReadingMode.FULL,
        val text: ReaderText? = null,
        val transcriptError: LocalizableMessage? = null,
        val chapterGeneration: Int = 0,
        val following: Boolean = true,
        val followGeneration: Int = 0,
        /** The place on the screen in [text]; `null` before the transcript reported one and nothing was saved. */
        val readingOffset: Int? = null,
        val message: ReaderMessage? = null,
        val chapterPicker: ChapterPickerSnapshot? = null,
        val completion: CompletionPrompt? = null,
        val completing: Boolean = false,
        val updatingWordTimings: Boolean = false,
        val reportsSync: Boolean = false,
        val syncReport: SyncReportMoment? = null,
        /** The high-water mark of the active cue's end in this document visit ("Audio first"). */
        val revealedEnd: Int? = null,
    )

    val state: StateFlow<ReaderUiState> = combine(
        local,
        environment.repository.observeItem(itemID),
        environment.settings.reader,
        environment.vocabulary.state,
        combine(
            controller.state,
            document,
            textIndex,
            selection.dock,
            autoTranslation.state,
        ) { playback, doc, index, dock, auto ->
            Playing(playback, doc, index, dock, auto)
        },
    ) { current, item, settings, vocabularyState, playing ->
        val language = item?.sourceLanguageCode.orEmpty()
        val text = current.text
        val timed = playing.document?.takeIf { current.mode == ReadingMode.TRACK && text?.timed == true }
        val audioOffset = timed?.let { doc ->
            doc.startedSegment(playing.playback.localPosition)?.let { doc.ranges[it].location } ?: 0
        }
        ReaderUiState(
            item = item,
            missing = item == null,
            mode = current.mode,
            text = text,
            transcriptError = current.transcriptError,
            chapterGeneration = current.chapterGeneration,
            settings = settings,
            vocabulary = ReaderVocabulary(
                index = playing.index?.takeIf { settings.showsNewWords && vocabularyState.ready && it.first == text?.text }?.second,
                // Words learned from this page's translations stay marked until the page changes (`retainedNewForms`).
                knownForms = environment.vocabulary.forms(language) - playing.auto.retainedNewForms,
                language = language,
                revision = vocabularyState.revision,
            ),
            vocabularyReady = vocabularyState.ready,
            playback = playing.playback,
            activeCue = playing.document
                ?.takeIf { current.mode == ReadingMode.TRACK }
                ?.activeSegment(playing.playback.localPosition),
            audioOffset = audioOffset,
            following = current.following,
            followGeneration = current.followGeneration,
            initialReadingOffset = audioOffset.takeIf { current.following } ?: current.readingOffset,
            message = current.message,
            chapterPicker = current.chapterPicker,
            completion = current.completion,
            completing = current.completing,
            updatingWordTimings = current.updatingWordTimings,
            reportsSync = current.reportsSync,
            syncReport = current.syncReport,
            dock = playing.dock,
            autoTranslation = AutoTranslationUiState(
                mode = playing.auto.mode,
                enabled = playing.auto.enabled,
                translations = playing.auto.translations.map { TranslatedSentence(it.range, it.translation) },
                pendingCount = playing.auto.pendingCount,
                errorMessage = playing.auto.errorMessage?.let { LocalizableMessage(it) }
                    ?: vocabularyState.errorMessage?.takeIf { playing.auto.enabled && !vocabularyState.ready },
                limit = playing.auto.limit,
                waitingForVocabulary = playing.auto.enabled && !vocabularyState.ready,
                showBlockedPopup = playing.auto.showBlockedPopup,
                layoutRevision = playing.auto.layoutRevision,
            ),
            revealedEnd = if (settings.parallelTextAudioFirst && current.mode == ReadingMode.TRACK && text?.timed == true) {
                current.revealedEnd ?: 0
            } else {
                null
            },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ReaderUiState())

    private class Playing(
        val playback: BookPlaybackController.State,
        val document: TranscriptDocument?,
        val index: Pair<String, VocabularyTextIndex>?,
        val dock: DockState,
        val auto: BookAutoTranslationCoordinator.State,
    )

    init {
        viewModelScope.launch {
            val allowed = environment.reportsSync()
            local.update { it.copy(reportsSync = allowed) }
        }
        viewModelScope.launch {
            environment.repository.observeItem(itemID).collect { item ->
                currentItem = item
                if (item != null) open(item)
            }
        }
        viewModelScope.launch {
            controller.state.map { it.activeTrackID }.distinctUntilChanged().collect { trackID ->
                // The audio went on to the next chapter; a chapter opened or chosen here is shown already.
                if (!opening && trackID != null && trackID != shownTrackID) showChapter(trackID)
            }
        }
        viewModelScope.launch {
            controller.state.map { it.isPlaying }.distinctUntilChanged().drop(1).collect { countTime(playing = it) }
        }
        viewModelScope.launch {
            // Vocabulary readiness can arrive after the page was laid out (`onChange(of: vocabulary.revision)`).
            environment.vocabulary.state.map { it.revision }.distinctUntilChanged().collect { autoTranslation.refresh() }
        }
        viewModelScope.launch {
            // "Audio first": the narrator reveals translations up to the end of the furthest cue heard.
            state.map {
                it.activeCue?.let { cue ->
                    it.text?.cues?.getOrNull(
                        cue,
                    )?.end
                }
            }.distinctUntilChanged().collect { end ->
                if (end != null) local.update { it.copy(revealedEnd = maxOf(it.revealedEnd ?: 0, end)) }
            }
        }
        viewModelScope.launch {
            // A manual position change of five seconds or more is saved at once (`onChange(of: playback.localPosition)`).
            controller.state.map { it.localPosition }.collect { position ->
                if (abs(position - lastSavedLocal) >= SAVE_THRESHOLD_SECONDS) {
                    lastSavedLocal = position
                    controller.save()
                }
            }
        }
    }

    // Playback.

    /** Play or pause; a fresh chapter skips the narrator's introduction to the first timed sentence. */
    fun toggle() {
        val wasPlaying = controller.wantsToPlay
        if (!wasPlaying) {
            narratorIntroductionEnd()?.let { if (controller.localPosition < 1) controller.seekLocal(it) }
            viewModelScope.launch { runCatching { environment.repository.markPlayed(itemID) } }
        }
        controller.toggle()
        if (controller.wantsToPlay) follow()
    }

    fun skip(seconds: Double) {
        controller.skip(seconds)
        follow()
    }

    /** The slider let go: seek inside the track and follow the audio again. */
    fun seek(localSeconds: Double) {
        controller.save()
        controller.seekLocal(localSeconds)
        follow()
    }

    fun setRate(rate: PlaybackRate) = controller.setRate(rate)

    fun retryPlayback() = controller.retry()

    fun stopPlayback() {
        controller.pause()
        controller.dismissError()
    }

    fun selectTrack(id: String) {
        if (tracks().none { it.id == id }) return
        controller.save()
        controller.selectTrack(id)
        // Also when it is the chapter already open: it starts over, text and audio.
        selection.clear()
        showChapter(id)
        local.update { it.copy(chapterGeneration = it.chapterGeneration + 1, chapterPicker = null) }
    }

    fun openChapterPicker() {
        val chapters = tracks().map {
            ChapterPickerSnapshot.Chapter(it.id, it.title, it.isCompleted, it.duration)
        }
        local.update { it.copy(chapterPicker = ChapterPickerSnapshot(chapters, controller.activeTrackID)) }
    }

    fun closeChapterPicker() = local.update { it.copy(chapterPicker = null) }

    // Following and the reading position.

    fun followAudio() = follow()

    /** The reader scrolled or turned a page by hand: following stops until "Follow audio". */
    fun setFollowing(value: Boolean) {
        if (local.value.following == value) return
        val audioOffset = state.value.audioOffset
        local.update { it.copy(following = value, readingOffset = it.readingOffset ?: audioOffset) }
    }

    /**
     * The transcript shows another place. The audio's place is the player position; a place the reader went to on
     * their own is saved, for the full text on the book and for a synchronized chapter on its track.
     */
    fun onReadingOffsetChanged(offset: Int) {
        local.update { it.copy(readingOffset = offset) }
        val mode = local.value.mode
        if (mode == ReadingMode.FULL) fullTextOffset = offset
        if (mode == ReadingMode.TRACK && local.value.following) return
        pendingPlace = ReadingPlace(chapterOfPlace(), offset)
        offsetJob?.cancel()
        offsetJob = viewModelScope.launch {
            delay(OFFSET_DEBOUNCE_MILLIS)
            flushReadingOffset()
        }
    }

    // Selection.

    /** The selection with the saved auto-translation of its sentence, when there is one (`withSentence` on iOS). */
    fun updateSelection(value: ReaderTextSelection?) = selection.update(value?.let(::withSentence))

    /** A selection gesture started: playback pauses and following stops, as on iOS. */
    fun selectionBegan() {
        controller.pause()
        setFollowing(false)
    }

    // Display settings.

    fun setFontScale(value: Double) {
        viewModelScope.launch { environment.settings.setReaderFontScale(value) }
    }

    fun setLayout(value: ReaderTextLayout) {
        selection.clear()
        viewModelScope.launch {
            environment.settings.setReaderTextLayout(value.rawValue)
            if (value != ReaderTextLayout.PAGES) autoTranslation.leavePages()
        }
    }

    fun setShowsNewWords(value: Boolean) {
        viewModelScope.launch { environment.settings.setReaderShowsNewWords(value) }
    }

    /** "Parallel text" in the "Aa" menu: the book's mode, remembered per book by the coordinator. */
    fun setParallelTextMode(mode: ParallelTextMode) {
        viewModelScope.launch { autoTranslation.setMode(mode) }
    }

    fun setOnlyNewWords(value: Boolean) {
        viewModelScope.launch {
            environment.settings.setParallelTextOnlyNewWords(value)
            autoTranslation.refresh()
        }
    }

    fun setAudioFirst(value: Boolean) {
        viewModelScope.launch { environment.settings.setParallelTextAudioFirst(value) }
    }

    fun setPrefetch(value: Boolean) {
        viewModelScope.launch {
            environment.settings.setParallelTextPrefetch(value)
            autoTranslation.refresh()
        }
    }

    // Auto-translation of the visible page.

    /** The pager shows [range]; `newVisit` is false when the audio moved the page; [lookahead] are the pages after it. */
    fun onPageVisible(range: Utf16Range, newVisit: Boolean, lookahead: List<Utf16Range> = emptyList()) {
        val item = currentItem ?: return
        val doc = document.value ?: return
        viewModelScope.launch { autoTranslation.pageVisible(range, doc, item, sourceScope(), newVisit, lookahead) }
    }

    /** "Ask" on the dock: the sheet for the sentence around the selection. */
    fun askAboutSentence() {
        val current = selection.model.selection ?: return
        questions.open(current)
    }

    /** True when a manual page turn may happen; otherwise the "Translations in progress" popup is requested. */
    fun allowManualTurn(): Boolean {
        if (!autoTranslation.blocksManualTurn) return true
        viewModelScope.launch { autoTranslation.requestManualTurn() }
        return false
    }

    fun dismissBlockedPopup() = autoTranslation.dismissBlockedPopup()

    /** "Retry" on the status strip: the failed sentences, and the reading vocabulary when it could not load. */
    fun retryAutoTranslation() {
        viewModelScope.launch {
            if (!environment.vocabulary.ready) environment.vocabulary.start()
            autoTranslation.retry()
        }
    }

    // Completion ("Complete" menu).

    fun requestCompletion(scope: ReadingScope) {
        val item = currentItem ?: return
        local.update { it.copy(completing = true) }
        viewModelScope.launch {
            try {
                val proposal = environment.vocabulary.prepare(item, scope)
                local.update { it.copy(completion = CompletionPrompt(proposal), completing = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                val message = ReaderMessage(failure = error.localizableMessage)
                local.update { it.copy(message = message, completing = false) }
            }
        }
    }

    fun confirmCompletion() {
        val prompt = local.value.completion ?: return
        local.update { it.copy(completion = null, completing = true) }
        viewModelScope.launch {
            try {
                environment.vocabulary.complete(prompt.proposal)
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(message = ReaderMessage(failure = error.localizableMessage)) }
            }
            local.update { it.copy(completing = false) }
        }
    }

    fun cancelCompletion() = local.update { it.copy(completion = null) }

    // "Update phrase audio".

    /** The word timings of a book ZIP replace those of this book; the open chapter reloads with them. */
    fun updateWordTimings(source: ImportSource) {
        if (local.value.updatingWordTimings) return
        local.update { it.copy(updatingWordTimings = true) }
        viewModelScope.launch {
            val message = try {
                val result = environment.wordTimings.update(itemID, source)
                environment.repository.item(itemID)?.let { item ->
                    currentItem = item
                    transcriptKey = null
                    loadTranscript(item, local.value.mode, controller.activeTrackID)
                }
                ReaderMessage(
                    R.string.phrase_audio_updated_chapters_d_saved_phrases_d_words,
                    arguments = listOf(result.tracks, result.phrases),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                ReaderMessage(failure = error.localizableMessage)
            }
            local.update { it.copy(updatingWordTimings = false, message = message) }
        }
    }

    // "Report a sync issue".

    /**
     * Captures this moment before the sheet opens and pauses the audio, as `syncReportButton` on iOS: the position
     * and the cues around it describe the moment of the press even if the user writes for a while. Only while a
     * timed chapter follows the audio.
     */
    fun reportSyncIssue() {
        val item = currentItem ?: return
        if (local.value.mode != ReadingMode.TRACK) return
        val track = tracks().firstOrNull { it.id == controller.activeTrackID } ?: return
        if (!track.alignmentStatus.hasTimedTranscript) return
        val doc = document.value ?: return
        val playing = controller.wantsToPlay
        val playback = SyncReport.PlaybackState(
            position = controller.localPosition,
            rate = controller.state.value.rate.value.toDouble(),
            playing = playing,
            mode = SYNC_REPORT_MODE,
        )
        if (playing) controller.pause()
        local.update { it.copy(syncReport = SyncReportMoment(SyncReportMoment.source(item), track, doc, playback)) }
    }

    fun closeSyncReport() = local.update { it.copy(syncReport = null) }

    /** The sheet sent the report: the thank-you alert of `BookReaderView.onSent`. */
    fun syncReportSent() = showMessage(ReaderMessage(R.string.thank_you_the_sync_report_was_sent_for_review))

    fun showMessage(message: ReaderMessage) = local.update { it.copy(message = message) }

    fun dismissMessage() = local.update { it.copy(message = null) }

    // Lifecycle.

    fun onStart() {
        onScreen = true
        countTime(controller.isPlaying)
    }

    /** The screen left the foreground: positions and the reading offset are written now. */
    fun onStop() {
        onScreen = false
        controller.save()
        flushReadingOffset()
        countTime(controller.isPlaying)
    }

    /** "Time with the book" is the open reader and the audio, which goes on with the screen off. */
    private fun countTime(playing: Boolean) = when {
        playing -> activity.startListening(itemID)
        onScreen -> activity.startReading(itemID)
        else -> activity.stop()
    }

    public override fun onCleared() {
        flushReadingOffset()
        controller.release()
        selection.release()
        activity.stop()
        questions.close()
        persistScope.launch { withContext(NonCancellable) { autoTranslation.close() } }
    }

    // Internals.

    private fun open(item: LearningItemEntity) {
        if (openedRevision == item.resourceRevision) return
        val firstOpen = openedRevision == null
        openedRevision = item.resourceRevision
        if (firstOpen) viewModelScope.launch { autoTranslation.open(item.id) }
        val tracks = ReaderUiState.playableTracks(item)
        // A place of the replaced text means nothing in the new one.
        pendingPlace = null
        fullTextOffset = null
        if (tracks.isEmpty()) {
            local.update { it.copy(mode = ReadingMode.FULL, readingOffset = item.readingCharacterOffset) }
            loadTranscript(item, ReadingMode.FULL, null)
            return
        }
        opening = true
        controller.open(
            BookPlaybackItem(
                id = item.id,
                title = item.title,
                tracks = tracks,
                lastTrackID = if (item.tracks.isEmpty()) ReaderUiState.LEGACY_TRACK_ID else item.lastTrackID,
                lastPosition = item.lastPosition,
            ),
        )
        opening = false
        // `open` closes the previous book, which drops the callback: it is installed after every open.
        controller.didFinishTrack = ::completeTrack
        controller.activeTrackID?.let { showChapter(it, restored = true) }
    }

    /**
     * Shows the transcript of a chapter. A chapter chosen or reached by the audio follows it from its start; one
     * [restored] with the book opens where the reader left it, away from the audio if they had gone away.
     */
    private fun showChapter(trackID: String, restored: Boolean = false) {
        val item = currentItem ?: return
        val track = tracks().firstOrNull { it.id == trackID } ?: return
        shownTrackID = trackID
        flushReadingOffset()
        val mode = if (track.alignmentStatus.hasTimedTranscript) ReadingMode.TRACK else ReadingMode.FULL
        val place = when {
            mode == ReadingMode.FULL -> fullTextOffset ?: item.readingCharacterOffset
            !restored -> null
            item.tracks.isEmpty() -> item.readingCharacterOffset.takeIf { it > 0 }
            else -> track.readingCharacterOffset
        }
        local.update {
            it.copy(
                mode = mode,
                following = mode == ReadingMode.FULL || place == null,
                followGeneration = it.followGeneration + 1,
                readingOffset = place,
            )
        }
        if (!restored) forgetPlace()
        lastSavedLocal = controller.localPosition
        loadTranscript(item, mode, track.id)
    }

    private fun loadTranscript(item: LearningItemEntity, mode: ReadingMode, trackID: String?) {
        val key = "${item.resourceRevision}:$mode:${if (mode == ReadingMode.TRACK) trackID else ""}:${item.transcriptFilename}"
        if (key == transcriptKey) return
        transcriptKey = key
        transcriptJob?.cancel()
        selection.clear()
        local.update { it.copy(text = null, transcriptError = null) }
        document.value = null
        val track = ReaderUiState.playableTracks(item).firstOrNull { it.id == trackID }
        transcriptJob = viewModelScope.launch {
            try {
                val loaded = withContext(environment.io) { parse(item, mode, track) }
                if (loaded == null) return@launch
                val text = if (mode == ReadingMode.TRACK) ReaderText.of(loaded) else ReaderText.of(loaded).copy(timed = false)
                document.value = loaded
                local.update { it.copy(text = text, transcriptError = null) }
                documentShown(item, loaded, mode, trackID)
                val index = withContext(environment.computation) { VocabularyTokenizer.textIndex(text.text) }
                textIndex.value = text.text to index
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(transcriptError = error.localizableMessage) }
            }
        }
    }

    /** `loadTrackTranscript` and `loadFullText`: the track's subtitles with word timings, or the book text. */
    private fun parse(item: LearningItemEntity, mode: ReadingMode, track: LearningTrack?): TranscriptDocument? {
        val directory = environment.bookDirectory(item.id)
        return when {
            mode == ReadingMode.TRACK && track != null && item.tracks.isEmpty() -> TranscriptDocument(item.segments)
            mode == ReadingMode.TRACK && track != null -> TrackTranscriptLoader.load(track, directory)
            item.transcriptFilename.isNotEmpty() ->
                TranscriptParser.parse(File(directory, item.transcriptFilename).readText(Charsets.UTF_8), "txt")
            item.segments.isNotEmpty() -> TranscriptDocument(item.segments)
            else -> null
        }
    }

    /** `.task(id: document.text)`: the coordinator learns the document; the vertical layout has no pages to translate. */
    private suspend fun documentShown(
        item: LearningItemEntity,
        loaded: TranscriptDocument,
        mode: ReadingMode,
        trackID: String?,
    ) {
        local.update { it.copy(revealedEnd = null) }
        autoTranslation.pageVisible(Utf16Range(0, 0), loaded, item, sourceScope(mode, trackID))
        if (ReaderTextLayout.from(environment.settings.reader.first().textLayout) != ReaderTextLayout.PAGES) {
            autoTranslation.leavePages()
        }
    }

    /** `sourceScope` of `BookReaderView`: the full text, or the active track's transcript. */
    private fun sourceScope(
        mode: ReadingMode = local.value.mode,
        trackID: String? = controller.activeTrackID,
    ): String = if (mode == ReadingMode.FULL) "full" else "track:${trackID.orEmpty()}"

    /** The sentence around the selection (`BookSentenceRanges` over the document) with its saved translation, if any. */
    private fun withSentence(value: ReaderTextSelection): ReaderTextSelection {
        val reader = local.value.text ?: return value
        val text = document.value?.text ?: return value
        if (reader.source != text) return value
        // A phrase over two sentences is asked about with both: the server requires the phrase to be in the sentence.
        val range = BookSentenceRanges.union(reader.sentences, value.range) ?: return value
        return value.copy(
            sentence = ReaderSentenceTranslation(
                text = BookText.inOneLine(range.substring(text)),
                range = range,
                segment = reader.segment(range),
                context = SelectionPassage.around(range, text, reader.sentences),
                translation = autoTranslation.translations.firstOrNull { it.range == range }?.translation,
            ),
        )
    }

    private fun selectionSource(): SelectionSource? {
        val item = currentItem ?: return null
        val doc = document.value ?: return null
        val timed = local.value.mode == ReadingMode.TRACK
        val track = tracks().firstOrNull { it.id == controller.activeTrackID }
        return SelectionSource(item, doc, if (timed) track else null, timed)
    }

    private fun tracks(): List<LearningTrack> = currentItem?.let(ReaderUiState::playableTracks).orEmpty()

    private fun follow() {
        local.update { it.copy(following = true, followGeneration = it.followGeneration + 1) }
        forgetPlace()
    }

    /** The synchronized chapter is with its audio again: the place the reader had gone to is no longer kept. */
    private fun forgetPlace() {
        if (local.value.mode != ReadingMode.TRACK) return
        pendingPlace = ReadingPlace(chapterOfPlace(), null)
        flushReadingOffset()
    }

    /** The track that keeps the place of the shown text; `null` for the book itself (full text, a legacy item). */
    private fun chapterOfPlace(): String? =
        shownTrackID.takeIf { local.value.mode == ReadingMode.TRACK && currentItem?.tracks?.isNotEmpty() == true }

    /** Recordings open with credits the text lacks: play from the start jumps to the first timed sentence. */
    private fun narratorIntroductionEnd(): Double? {
        if (local.value.mode != ReadingMode.TRACK) return null
        val first = document.value?.segments?.firstNotNullOfOrNull { it.start } ?: return null
        return first.takeIf { it > NARRATOR_INTRODUCTION_SECONDS }
    }

    /** The audio of a track ended: the chapter is marked read with its words (`completeTrack` on iOS). */
    private fun completeTrack(trackID: String) {
        controller.save()
        val item = currentItem ?: return
        if (item.tracks.none { it.id == trackID }) return
        val previous = completionJob
        completionJob = viewModelScope.launch {
            previous?.join()
            val scope = ReadingScope.Track(trackID)
            val current = environment.repository.item(itemID) ?: return@launch
            if (ReadingCompletionService.completed(current, scope)) return@launch
            try {
                environment.vocabulary.complete(environment.vocabulary.prepare(current, scope))
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                val failure =
                    LocalizableMessage("Could not mark chapter read: %@", emptyList(), reason = error.localizableMessage)
                local.update { it.copy(message = ReaderMessage(failure = failure)) }
            }
        }
    }

    private fun flushReadingOffset() {
        val place = pendingPlace ?: return
        pendingPlace = null
        offsetJob?.cancel()
        val previous = placeJob
        // Undispatched: the write reaches the profile now, so a profile that closes next waits for it.
        placeJob = persistScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                // In the order the places were left: a late older write must not win.
                previous?.join()
                if (place.trackID == null) {
                    environment.readingProgress.saveReadingOffset(itemID, place.offset ?: 0)
                } else {
                    environment.readingProgress.saveChapterOffset(itemID, place.trackID, place.offset)
                }
            }
        }
    }

    /** A place to save: of the book ([trackID] is `null`) or of one chapter; no [offset] when it follows the audio. */
    private class ReadingPlace(val trackID: String?, val offset: Int?)

    private companion object {
        const val SAVE_THRESHOLD_SECONDS = 5.0

        /** `SyncReport.playback.mode`: the reader reports from the track mode only. */
        private const val SYNC_REPORT_MODE = "track"
        const val OFFSET_DEBOUNCE_MILLIS = 800L
        const val NARRATOR_INTRODUCTION_SECONDS = 3.0
    }
}
