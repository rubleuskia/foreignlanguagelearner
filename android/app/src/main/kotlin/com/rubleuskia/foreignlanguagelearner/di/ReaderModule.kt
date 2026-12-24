package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.data.library.WordTimingUpdateService
import com.rubleuskia.foreignlanguagelearner.data.playback.ReadingProgressStore
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.BookAutoTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.SentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackControllerFactory
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import com.rubleuskia.foreignlanguagelearner.ui.dictionary.SelectionDictionaryActions
import com.rubleuskia.foreignlanguagelearner.ui.reader.ActivityReaderTracking
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderActivityTracking
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderDictionaryActions
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderEnvironment
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderPlayers
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.util.UUID
import javax.inject.Singleton

/**
 * The reader's seams: the dictionary actions are the shared `SelectionDictionaryActions` (also behind the YouTube
 * reader's dock) and the activity recorder is the app-wide `ActivityTracking`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ReaderModule {
    @Binds
    @Singleton
    abstract fun dictionaryActions(implementation: SelectionDictionaryActions): ReaderDictionaryActions

    @Binds
    abstract fun activityTracking(implementation: ActivityReaderTracking): ReaderActivityTracking

    companion object {
        @Provides
        @Singleton
        @Suppress("LongParameterList")
        fun environment(
            profile: ProfileServices,
            translation: TranslationServices,
            progress: ReadingProgressStore,
            questions: SentenceQuestionGateway,
            settings: DeviceSettings,
            session: AccountSession,
        ): ReaderEnvironment =
            object : ReaderEnvironment {
                override val repository: LibraryRepository get() = profile.entry.libraryRepository()
                override val vocabulary: ReadingVocabularyStore get() = profile.entry.vocabulary()
                override val settings: DeviceSettings get() = settings
                override val readingProgress: ReadingProgressStore get() = progress
                override val autoTranslation: BookAutoTranslationCoordinator get() = translation.entry.bookAutoTranslation()
                override val questions: SentenceQuestionGateway get() = questions
                override val wordTimings: WordTimingUpdateService get() = profile.entry.wordTimingUpdates()
                override val io: CoroutineDispatcher get() = Dispatchers.IO
                override val computation: CoroutineDispatcher get() = Dispatchers.Default

                override suspend fun reportsSync(): Boolean = try {
                    session.isOperator()
                } catch (_: AccountSessionException) {
                    false
                }

                override fun bookDirectory(itemID: UUID): File = profile.entry.libraryPaths().bookDirectory(itemID)
            }

        @Provides
        @Singleton
        fun players(factory: PlaybackControllerFactory): ReaderPlayers = object : ReaderPlayers {
            override fun bookController(mediaLocator: BookMediaLocator): BookPlaybackController =
                factory.bookController(mediaLocator)

            override fun phrasePlayer(): PhraseAudioPlayer = factory.phrasePlayer()
        }
    }
}
