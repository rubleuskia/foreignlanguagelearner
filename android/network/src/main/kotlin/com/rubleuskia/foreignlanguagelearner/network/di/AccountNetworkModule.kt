package com.rubleuskia.foreignlanguagelearner.network.di

import android.content.Context
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecords
import com.rubleuskia.foreignlanguagelearner.data.backup.WordExplanationCacheFile
import com.rubleuskia.foreignlanguagelearner.data.secrets.SessionSecrets
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.account.AccountConfig
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.SecretsAccountCredentialStore
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.diagnostics.DiagnosticLog
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackService
import com.rubleuskia.foreignlanguagelearner.network.http.AppUpdateGate
import com.rubleuskia.foreignlanguagelearner.network.http.ClientVersion
import com.rubleuskia.foreignlanguagelearner.network.http.ClientVersionInterceptor
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportService
import com.rubleuskia.foreignlanguagelearner.network.translation.AccountContextAnalysisProvider
import com.rubleuskia.foreignlanguagelearner.network.translation.AccountTranslationClient
import com.rubleuskia.foreignlanguagelearner.network.translation.ContextAnalysisProvider
import com.rubleuskia.foreignlanguagelearner.network.translation.WordExplanationCache
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton

/** The OkHttp client of the account and operator calls: no cookies, no cache, one instance for every service. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AccountHttp

/**
 * The account session and the clients that use it. `BookDownloadService` and `BuiltinLibraryService` are provided by
 * the app module (phase 2), and so is the `ClientVersion`; `CloudAnalysisAvailability` is bound by the app, which owns
 * the profile settings.
 */
@Module
@InstallIn(SingletonComponent::class)
object AccountNetworkModule {
    private const val SHARED_TIMEOUT_SECONDS = 60L

    @Provides
    @Singleton
    fun accountConfig(): AccountConfig = AccountConfig.default

    @Provides
    @Singleton
    @AccountHttp
    fun httpClient(
        config: AccountConfig,
        version: ClientVersion,
        gate: AppUpdateGate,
    ): okhttp3.OkHttpClient = HttpExchange.client(SHARED_TIMEOUT_SECONDS).newBuilder()
        .addInterceptor(ClientVersionInterceptor(config.apiUrl.host, version, gate))
        .build()

    @Provides
    @Singleton
    fun accountSession(
        config: AccountConfig,
        secrets: SessionSecrets,
        @AccountHttp client: okhttp3.OkHttpClient,
    ): AccountSession =
        AccountSession(config, SecretsAccountCredentialStore(secrets), client)

    @Provides
    @Singleton
    fun diagnosticLog(@ApplicationContext context: Context): DiagnosticLog =
        DiagnosticLog(File(context.filesDir, DiagnosticLog.RELATIVE_PATH))

    @Provides
    @Singleton
    fun translationClient(
        session: AccountSession,
        @AccountHttp client: okhttp3.OkHttpClient,
        log: DiagnosticLog,
    ): AccountTranslationClient =
        AccountTranslationClient(session, client = client, log = log)

    /** `WordExplanationCache.defaultFile`: the cache file the explanation service and the library backup share. */
    @Provides
    @Singleton
    @WordExplanationCacheFile
    fun wordExplanationCacheFile(@ApplicationContext context: Context): File =
        File(context.cacheDir, WordExplanationRecords.FILE_NAME)

    @Provides
    @Singleton
    fun wordExplanationCache(
        @WordExplanationCacheFile file: File,
    ): WordExplanationCache = WordExplanationCache(file.parentFile)

    @Provides
    @Singleton
    fun syncReports(
        session: AccountSession,
        @AccountHttp client: okhttp3.OkHttpClient,
    ): SyncReportService = SyncReportService(session, client = client)

    @Provides
    @Singleton
    fun feedback(
        session: AccountSession,
        @AccountHttp client: okhttp3.OkHttpClient,
    ): FeedbackService = FeedbackService(session, client = client)

    @Provides
    @Singleton
    fun cloudAlignment(
        session: AccountSession,
        @AccountHttp client: okhttp3.OkHttpClient,
        downloads: BookDownloadService,
    ): CloudAlignmentClient = CloudAlignmentClient(session, client = client, downloads = downloads)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ContextAnalysisProviderModule {
    @Binds
    abstract fun contextAnalysisProvider(provider: AccountContextAnalysisProvider): ContextAnalysisProvider
}
