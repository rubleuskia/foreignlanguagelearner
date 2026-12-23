package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScoped
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeCoverService
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeImportService
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeTranscriptUpdateService
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/** The YouTube services of one profile: thumbnails, adding a captured video, replacing its subtitles. */
@Module
@InstallIn(ProfileComponent::class)
object YouTubeProfileModule {
    @Provides
    @ProfileScoped
    fun covers(): YouTubeCoverService = YouTubeCoverService()

    @Provides
    @ProfileScoped
    fun imports(database: ProfileDatabase, paths: LibraryPaths, covers: YouTubeCoverService): YouTubeImportService =
        YouTubeImportService(database, paths, covers)

    @Provides
    @ProfileScoped
    fun transcriptUpdates(database: ProfileDatabase): YouTubeTranscriptUpdateService =
        YouTubeTranscriptUpdateService(database)
}

/** The profile-scoped YouTube objects reachable from the active [ProfileComponent]. */
@EntryPoint
@InstallIn(ProfileComponent::class)
interface YouTubeEntryPoint {
    fun database(): ProfileDatabase

    fun libraryRepository(): LibraryRepository

    fun libraryPaths(): LibraryPaths

    fun imports(): YouTubeImportService

    fun transcriptUpdates(): YouTubeTranscriptUpdateService
}

/** What the YouTube view models need; the tests build one over an in-memory profile. */
interface YouTubeServices {
    val entry: YouTubeEntryPoint
}

@Singleton
class ProfileYouTubeServices @Inject constructor(private val manager: ProfileScopeManager) : YouTubeServices {
    override val entry: YouTubeEntryPoint
        get() = EntryPoints.get(
            checkNotNull(manager.active.value) { "No profile is open" }.component,
            YouTubeEntryPoint::class.java,
        )
}

/** The YouTube reader's dictionary is the reader's `ReaderDictionaryActions`, bound in `ReaderModule`. */
@Module
@InstallIn(SingletonComponent::class)
abstract class YouTubeModule {
    @Binds
    abstract fun services(implementation: ProfileYouTubeServices): YouTubeServices
}
