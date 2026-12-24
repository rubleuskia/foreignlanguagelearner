package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/** The profile-scoped YouTube objects reachable from the active [ProfileComponent]. */
@EntryPoint
@InstallIn(ProfileComponent::class)
interface YouTubeEntryPoint {
    fun database(): ProfileDatabase

    fun libraryRepository(): LibraryRepository

    fun libraryPaths(): LibraryPaths
}

/** What the YouTube reader needs; the tests build one over an in-memory profile. */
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
