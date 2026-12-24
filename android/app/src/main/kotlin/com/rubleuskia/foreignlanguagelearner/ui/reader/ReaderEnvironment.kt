package com.rubleuskia.foreignlanguagelearner.ui.reader

import com.rubleuskia.foreignlanguagelearner.data.library.WordTimingUpdateService
import com.rubleuskia.foreignlanguagelearner.data.playback.ReadingProgressStore
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.BookAutoTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.SentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import kotlinx.coroutines.CoroutineDispatcher
import java.io.File
import java.util.UUID

/**
 * The profile services the reader reads and writes, resolved on access because the active profile can change
 * between screens. `ReaderModule` implements it over `ProfileServices`; the view-model tests over in-memory stores.
 */
interface ReaderEnvironment {
    val repository: LibraryRepository
    val vocabulary: ReadingVocabularyStore
    val settings: DeviceSettings
    val readingProgress: ReadingProgressStore

    /** The profile's auto-translation worker; the reader opens and closes it with the book. */
    val autoTranslation: BookAutoTranslationCoordinator

    /** "Ask about the sentence": the account backend behind the sheet. */
    val questions: SentenceQuestionGateway

    /** "Update phrase audio" in the ⋮ menu: word timings from a book ZIP. */
    val wordTimings: WordTimingUpdateService

    /** File reads and writes (`Dispatchers.IO` in the app, the test dispatcher in tests). */
    val io: CoroutineDispatcher

    /** Tokenizing and other CPU work (`Dispatchers.Default` in the app). */
    val computation: CoroutineDispatcher

    /** Whether the backend takes sync reports from this account: only from operators. */
    suspend fun reportsSync(): Boolean

    fun bookDirectory(itemID: UUID): File
}

/** The players the reader screen owns: `PlaybackControllerFactory` in the app, fakes in tests. */
interface ReaderPlayers {
    fun bookController(mediaLocator: BookMediaLocator): BookPlaybackController

    fun phrasePlayer(): PhraseAudioPlayer
}
