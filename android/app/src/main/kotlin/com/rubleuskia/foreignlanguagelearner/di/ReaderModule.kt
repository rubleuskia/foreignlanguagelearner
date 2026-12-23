package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.data.playback.ReadingProgressStore
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackControllerFactory
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import com.rubleuskia.foreignlanguagelearner.ui.reader.NoOpReaderActivityTracking
import com.rubleuskia.foreignlanguagelearner.ui.reader.NoOpReaderDictionaryActions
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
 * The reader's seams: the dictionary and the activity recorder are bound to no-ops here, and the dictionary and
 * activity PRs replace these two `@Binds` lines with their coordinators; the reader screen itself does not change.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ReaderModule {
    @Binds
    abstract fun dictionaryActions(implementation: NoOpReaderDictionaryActions): ReaderDictionaryActions

    @Binds
    abstract fun activityTracking(implementation: NoOpReaderActivityTracking): ReaderActivityTracking

    companion object {
        @Provides
        @Singleton
        fun environment(profile: ProfileServices, progress: ReadingProgressStore): ReaderEnvironment =
            object : ReaderEnvironment {
                override val repository: LibraryRepository get() = profile.entry.libraryRepository()
                override val vocabulary: ReadingVocabularyStore get() = profile.entry.vocabulary()
                override val settings: ProfileSettings get() = profile.entry.settings()
                override val readingProgress: ReadingProgressStore get() = progress
                override val io: CoroutineDispatcher get() = Dispatchers.IO
                override val computation: CoroutineDispatcher get() = Dispatchers.Default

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
