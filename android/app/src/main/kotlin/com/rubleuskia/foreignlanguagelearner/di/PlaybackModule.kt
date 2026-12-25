package com.rubleuskia.foreignlanguagelearner.di

import android.net.Uri
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabaseWriter
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.playback.ReadingProgressStore
import com.rubleuskia.foreignlanguagelearner.data.playback.RoomPlaybackPositionStore
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackAccess
import com.rubleuskia.foreignlanguagelearner.playback.book.PlaybackPositionStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * Playback bindings: track media lives in the active profile's `Library/<id>/`; positions and the reading offset
 * go to the active profile's Room database, resolved per write; the profile closes after the write, and without an open
 * one the write is skipped.
 */
@Module
@InstallIn(SingletonComponent::class)
object PlaybackModule {
    @Provides
    @Singleton
    fun positionStore(profiles: ProfileScopeManager): PlaybackPositionStore =
        RoomPlaybackPositionStore(databaseWriter(profiles))

    @Provides
    @Singleton
    fun readingProgressStore(profiles: ProfileScopeManager): ReadingProgressStore =
        ReadingProgressStore(databaseWriter(profiles))

    private fun databaseWriter(profiles: ProfileScopeManager) =
        ProfileDatabaseWriter { write -> profiles.finish { write(it.database()) } }

    /**
     * A catalog book that was added with Premium is closed once it has ended (`CatalogBookAccess`); asked of the open
     * profile's locks, which are in memory because the system's media buttons do not wait.
     */
    @Provides
    @Singleton
    fun bookPlaybackAccess(profiles: ProfileScopeManager): BookPlaybackAccess = BookPlaybackAccess { itemID ->
        profiles.active.value?.entry?.catalogBookLocks()?.state(itemID)
            ?.let(LibraryLimit::closing)
            ?.let { LocalizableMessage(it.userMessage) }
    }

    @Provides
    @Singleton
    fun bookMediaLocator(profile: ProfileServices): BookMediaLocator = BookMediaLocator { itemID, filename ->
        Uri.fromFile(File(profile.entry.libraryPaths().bookDirectory(itemID), filename))
    }
}
