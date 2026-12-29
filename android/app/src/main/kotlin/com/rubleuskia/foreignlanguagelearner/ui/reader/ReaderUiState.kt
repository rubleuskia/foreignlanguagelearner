package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.settings.ReaderSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingCompletionProposal
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingScope
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportSource
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackController
import com.rubleuskia.foreignlanguagelearner.reader.ChapterPickerSnapshot
import com.rubleuskia.foreignlanguagelearner.reader.DockAudioState
import com.rubleuskia.foreignlanguagelearner.reader.QuickTranslation
import com.rubleuskia.foreignlanguagelearner.reader.ReaderText
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextLayout
import com.rubleuskia.foreignlanguagelearner.reader.ReaderVocabulary
import com.rubleuskia.foreignlanguagelearner.reader.TranslatedSentence
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage

/** `BookReaderView.ReadingMode`: the active track's timed transcript, or the full text of the book. */
enum class ReadingMode { TRACK, FULL }

/** What the dock shows for the current selection besides the text itself. */
data class DockState(
    val inDictionary: Boolean = false,
    val quickTranslation: QuickTranslation = QuickTranslation(),
    val canAdd: Boolean = true,
    val audio: DockAudioState? = null,
)

/** A message for the reader's alert: a string resource, or the failure of a service. */
data class ReaderMessage(
    @StringRes val resource: Int? = null,
    /** Values of a [resource] with placeholders. */
    val arguments: List<Any> = emptyList(),
    /** The failure of a service, shown in the interface language. */
    val failure: LocalizableMessage? = null,
) {
    @Composable
    @Suppress("SpreadOperator") // A handful of format values.
    fun resolve(): String = when {
        failure != null -> localizedMessage(failure).orEmpty()
        resource != null -> stringResource(resource, *arguments.toTypedArray())
        else -> ""
    }
}

/** What the screen shows of `BookAutoTranslationCoordinator`: the switch, the marked sentences, progress and errors. */
data class AutoTranslationUiState(
    /** The book's parallel text mode (`reader.parallel-text.<item UUID>`). */
    val mode: ParallelTextMode = ParallelTextMode.OFF,
    val enabled: Boolean = false,
    val translations: List<TranslatedSentence> = emptyList(),
    val pendingCount: Int = 0,
    /**
     * The message of the first failed sentence on the page, the storage error, or why the reading
     * vocabulary could not load while the mode waits for it; the screen localizes it.
     */
    val errorMessage: LocalizableMessage? = null,
    /**
     * The account has no requests left and sentences of this page wait for a translation: the reason is shown in
     * their place, without "Retry", which could not help.
     */
    val limit: ContextAnalysisError? = null,
    /** The mode is on but no sentence can be queued until the reading vocabulary is ready. */
    val waitingForVocabulary: Boolean = false,
    /** A manual page turn was refused while translations of the page are pending ("Translations in progress"). */
    val showBlockedPopup: Boolean = false,
    /** Bumped when the visible page's translations are complete: the pager re-breaks pages once per page. */
    val layoutRevision: Int = 0,
) {
    val translatedSentences: List<Utf16Range> get() = translations.map { it.range }
}

/** The "Mark read" confirmation: the proposal with its word count, and whether it covers the whole book. */
data class CompletionPrompt(val proposal: ReadingCompletionProposal) {
    val isBook: Boolean get() = proposal.scope == ReadingScope.Book
}

/**
 * The moment "Report a sync issue" was pressed, what `SyncReportSheet` describes: the item, the active track, its
 * transcript and the player's state. Captured before the sheet opens, as `BookReaderView.syncReportButton` does.
 */
data class SyncReportMoment(
    val source: SyncReportSource,
    val track: LearningTrack,
    val document: TranscriptDocument,
    val playback: SyncReport.PlaybackState,
) {
    companion object {
        /** The fields of the item a report carries; a legacy item reports its one `legacy` track. */
        fun source(item: LearningItemEntity): SyncReportSource = SyncReportSource(
            title = item.title,
            builtinLibraryID = item.builtinLibraryID,
            sourceLanguageCode = item.sourceLanguageCode,
            resourceRevision = item.resourceRevision,
            tracks = ReaderUiState.playableTracks(item),
        )
    }
}

data class ReaderUiState(
    val item: LearningItemEntity? = null,
    val missing: Boolean = false,
    val mode: ReadingMode = ReadingMode.FULL,
    val text: ReaderText? = null,
    val transcriptError: LocalizableMessage? = null,
    /** Bumped on a manual chapter switch so the transcript starts afresh (`manualChapterGeneration`). */
    val chapterGeneration: Int = 0,
    val settings: ReaderSettings = ReaderSettings(),
    val vocabulary: ReaderVocabulary = ReaderVocabulary(),
    val vocabularyReady: Boolean = false,
    val playback: BookPlaybackController.State = BookPlaybackController.State(),
    val activeCue: Int? = null,
    /** Where the audio stands in a timed chapter, also between cues: the start of the sentence it read last. */
    val audioOffset: Int? = null,
    val following: Boolean = true,
    val followGeneration: Int = 0,
    /** Where a transcript built now opens: at the audio while following it, else at the place the reader left. */
    val initialReadingOffset: Int? = null,
    val message: ReaderMessage? = null,
    val chapterPicker: ChapterPickerSnapshot? = null,
    val completion: CompletionPrompt? = null,
    val completing: Boolean = false,
    /** "Update phrase audio" is reading the picked ZIP. */
    val updatingWordTimings: Boolean = false,
    /** "Report a sync issue" is offered: the account is an operator. */
    val reportsSync: Boolean = false,
    /** The sync report sheet is open for this moment. */
    val syncReport: SyncReportMoment? = null,
    val dock: DockState = DockState(),
    val autoTranslation: AutoTranslationUiState = AutoTranslationUiState(),
    /**
     * "Audio first": the end of the furthest cue the narrator reached in this document visit; sentences from there
     * on show "…" instead of their translation. `null` for untimed text, the full text or the option off.
     */
    val revealedEnd: Int? = null,
) {
    val hasAudio: Boolean get() = item?.hasAudio == true
    val hasText: Boolean get() = item?.hasText == true
    val isVideo: Boolean get() = item?.mediaKind == "video"
    val layout: ReaderTextLayout get() = ReaderTextLayout.from(settings.textLayout)

    /** The track that plays; a legacy single-file item is presented as one `legacy` track. */
    val activeTrack: LearningTrack? get() = tracks.firstOrNull { it.id == playback.activeTrackID }

    val tracks: List<LearningTrack> get() = item?.let(::playableTracks).orEmpty()

    val activeTrackTimed: Boolean get() = activeTrack?.alignmentStatus?.hasTimedTranscript == true

    /** The chapter scope of the "Complete" menu: the active track of a book, nothing for legacy items. */
    val chapterScope: ReadingScope? get() = item?.takeIf { it.tracks.isNotEmpty() }?.let { playback.activeTrackID }
        ?.let { ReadingScope.Track(it) }

    companion object {
        const val LEGACY_TRACK_ID = "legacy"

        /** `BookMediaDescriptor.of`: a legacy item plays as one track with its inline segments' timing. */
        fun playableTracks(item: LearningItemEntity): List<LearningTrack> {
            if (item.tracks.isNotEmpty()) return item.tracks
            if (item.mediaFilename.isEmpty()) return emptyList()
            val timed = item.segments.firstOrNull()?.start != null
            return listOf(
                LearningTrack(
                    id = LEGACY_TRACK_ID,
                    title = item.title,
                    mediaFilename = item.mediaFilename,
                    subtitleFilename = item.transcriptFilename.takeIf { it.isNotEmpty() },
                    duration = item.duration,
                    alignmentStatus = if (timed) TrackAlignmentStatus.ALIGNED else TrackAlignmentStatus.UNTIMED,
                    lastPosition = item.lastPosition,
                ),
            )
        }
    }
}
