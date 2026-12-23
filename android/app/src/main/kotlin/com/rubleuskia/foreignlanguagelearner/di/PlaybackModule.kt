package com.rubleuskia.foreignlanguagelearner.di

import android.net.Uri
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.playback.ReadingProgressStore
import com.rubleuskia.foreignlanguagelearner.data.playback.RoomPlaybackPositionStore
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.PlaybackPositionStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/**
 * Playback bindings: track media lives in the active profile's `Library/<id>/`; positions and the reading offset
 * go to the active profile's Room database, resolved per write (and skipped when no profile is open) so a save that
 * races a profile switch never reaches a closed database.
 */
@Module
@InstallIn(SingletonComponent::class)
object PlaybackModule {
    @Provides
    @Singleton
    fun positionStore(profiles: ProfileScopeManager): PlaybackPositionStore =
        RoomPlaybackPositionStore { profiles.active.value?.entry?.database() }

    @Provides
    @Singleton
    fun readingProgressStore(profiles: ProfileScopeManager): ReadingProgressStore =
        ReadingProgressStore { profiles.active.value?.entry?.database() }

    @Provides
    @Singleton
    fun bookMediaLocator(profile: ProfileServices): BookMediaLocator = BookMediaLocator { itemID, filename ->
        Uri.fromFile(File(profile.entry.libraryPaths().bookDirectory(itemID), filename))
    }
}
