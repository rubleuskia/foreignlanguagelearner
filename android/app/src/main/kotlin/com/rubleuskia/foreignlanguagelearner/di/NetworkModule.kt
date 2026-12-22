package com.rubleuskia.foreignlanguagelearner.di

import android.content.Context
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.BuiltinLibraryService
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

/** Device-level network services; downloads land in the cache and are deleted once imported. */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun bookDownloads(@ApplicationContext context: Context): BookDownloadService =
        BookDownloadService(temporaryDirectory = File(context.cacheDir, "downloads"))

    @Provides
    @Singleton
    fun builtinLibrary(downloads: BookDownloadService): BuiltinLibraryService = BuiltinLibraryService(downloads)
}
