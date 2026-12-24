package com.rubleuskia.foreignlanguagelearner.di

import android.content.Context
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.BuiltinLibraryService
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.http.MessageFormatter
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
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

    /** `AppLanguage.format`: a service formats a message with a value in it in the interface language, when it fails. */
    @Provides
    @Singleton
    @Suppress("SpreadOperator") // One or two values per message; the copy is negligible.
    fun messageFormatter(@ApplicationContext context: Context): MessageFormatter =
        MessageFormatter { key, arguments -> Localize.format(context, key, *arguments) }

    /** With the account session the service calls the operator routes for an `operator` group member. */
    @Provides
    @Singleton
    fun builtinLibrary(
        downloads: BookDownloadService,
        session: AccountSession,
        formatter: MessageFormatter,
    ): BuiltinLibraryService = BuiltinLibraryService(downloads, authentication = session, formatter = formatter)
}
