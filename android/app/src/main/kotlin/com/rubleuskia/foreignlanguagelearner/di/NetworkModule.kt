package com.rubleuskia.foreignlanguagelearner.di

import android.content.Context
import com.rubleuskia.foreignlanguagelearner.BuildConfig
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.BuiltinLibraryService
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.di.AccountHttp
import com.rubleuskia.foreignlanguagelearner.network.http.ClientVersion
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Singleton

/** Device-level network services; downloads land in the cache and are deleted once imported. */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun clientVersion(): ClientVersion =
        ClientVersion(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEBUG)

    @Provides
    @Singleton
    fun bookDownloads(@ApplicationContext context: Context): BookDownloadService =
        BookDownloadService(temporaryDirectory = File(context.cacheDir, "downloads"))

    /** With the account session the service calls the operator routes for an `operator` group member. */
    @Provides
    @Singleton
    fun builtinLibrary(
        downloads: BookDownloadService,
        session: AccountSession,
        @AccountHttp client: OkHttpClient,
    ): BuiltinLibraryService = BuiltinLibraryService(downloads, client, authentication = session)
}
