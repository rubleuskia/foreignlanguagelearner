package com.rubleuskia.foreignlanguagelearner.di

import android.net.Uri
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.InMemoryPlaybackPositionStore
import com.rubleuskia.foreignlanguagelearner.playback.book.PlaybackPositionStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/** Playback bindings: track media lives in the active profile's `Library/<id>/`; positions persist with phase 4's data PR. */
@Module
@InstallIn(SingletonComponent::class)
object PlaybackModule {
    @Provides
    @Singleton
    fun positionStore(): PlaybackPositionStore = InMemoryPlaybackPositionStore()

    @Provides
    @Singleton
    fun bookMediaLocator(profile: ProfileServices): BookMediaLocator = BookMediaLocator { itemID, filename ->
        Uri.fromFile(File(profile.entry.libraryPaths().bookDirectory(itemID), filename))
    }
}
