package com.rubleuskia.foreignlanguagelearner.di

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.rubleuskia.foreignlanguagelearner.BuildConfig
import com.rubleuskia.foreignlanguagelearner.catalog.BuiltinDownloads
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogBrowser
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogBrowsing
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogCache
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogCoverLoader
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogPolling
import com.rubleuskia.foreignlanguagelearner.catalog.DownloadKeeper
import com.rubleuskia.foreignlanguagelearner.catalog.ForegroundDownloads
import com.rubleuskia.foreignlanguagelearner.cloud.ClientCloudAlignmentRemote
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentImporter
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.backup.BackupClient
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileClosedException
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScoped
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.LibraryBookImporter
import com.rubleuskia.foreignlanguagelearner.data.importing.PackagedBook
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.network.BuiltinLibraryService
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackDraft
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackService
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportService
import com.rubleuskia.foreignlanguagelearner.premium.PremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.knownPremium
import com.rubleuskia.foreignlanguagelearner.ui.feedback.FeedbackBackend
import com.rubleuskia.foreignlanguagelearner.ui.syncreport.SyncReportSender
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The cloud services of one profile: the catalog model with its cache under the profile's caches root and the
 * cloud alignment wizard with its draft and files under `CloudAlignment/` of the profile's files root.
 */
@Module
@InstallIn(ProfileComponent::class)
object CatalogProfileModule {
    @Provides
    fun catalogBrowser(cloud: CloudAlignmentClient, library: BuiltinLibraryService): CatalogBrowsing =
        CatalogBrowser(cloud, library)

    @Provides
    @ProfileScoped
    @Suppress("LongParameterList")
    fun catalogModel(
        storage: ProfileStorage,
        profile: AccountProfile,
        browser: CatalogBrowsing,
        premium: PremiumBackend,
        settings: ProfileSettings,
        importer: LibraryBookImporter,
        covers: CatalogCoverLoader,
        scope: CoroutineScope,
        keeper: DownloadKeeper,
    ): CatalogModel = CatalogModel(
        browser = browser,
        cache = CatalogCache(File(storage.cachesRoot(profile.id), CatalogCache.DIRECTORY_NAME)),
        importer = { archive, book ->
            importer.importPackage(
                archive = archive,
                book = PackagedBook(
                    id = book.id,
                    title = book.title,
                    author = book.author,
                    language = book.language,
                    coverName = book.prepared?.metadata?.coverName,
                    cover = { book.coverURL?.let { covers.data(it) } },
                ),
            )
        },
        directory = File(storage.filesRoot(profile.id), CloudAlignmentModel.DIRECTORY_NAME),
        scope = scope,
        catalogAccess = { premium.account() != null },
        knownPremium = settings.knownPremium(),
        keeper = keeper,
    )

    @Provides
    @ProfileScoped
    @Suppress("LongParameterList")
    fun builtinDownloads(
        scope: CoroutineScope,
        library: BuiltinLibraryService,
        catalog: CatalogModel,
        importer: LibraryBookImporter,
        covers: CatalogCoverLoader,
        keeper: DownloadKeeper,
    ): BuiltinDownloads = BuiltinDownloads(
        scope = scope,
        fetch = library::download,
        add = { archive, book ->
            importer.importPackage(
                archive = archive,
                book = PackagedBook(
                    id = book.id,
                    title = book.title,
                    author = book.metadata.author.orEmpty(),
                    language = book.language,
                    coverName = book.metadata.coverName,
                    // The cover of the same book in the catalog, once the catalog was loaded.
                    cover = { catalog.state.value.book(book.id)?.coverURL?.let { covers.data(it) } },
                ),
            ).item
        },
        keeper = keeper,
    )

    @Provides
    @ProfileScoped
    fun cloudAlignmentModel(
        storage: ProfileStorage,
        profile: AccountProfile,
        cloud: CloudAlignmentClient,
        scope: CoroutineScope,
    ): CloudAlignmentModel = CloudAlignmentModel(
        ClientCloudAlignmentRemote(cloud),
        File(storage.filesRoot(profile.id), CloudAlignmentModel.DIRECTORY_NAME),
        scope,
    )

    @Provides
    @ProfileScoped
    fun cloudAlignmentImporter(service: BookImportService, importer: LibraryBookImporter): CloudAlignmentImporter =
        CloudAlignmentImporter(service, importer)
}

/** The profile-scoped cloud objects reachable from the active [ProfileComponent]. */
@EntryPoint
@InstallIn(ProfileComponent::class)
interface CatalogEntryPoint {
    fun catalog(): CatalogModel

    fun builtinDownloads(): BuiltinDownloads

    fun cloudAlignment(): CloudAlignmentModel

    fun cloudImporter(): CloudAlignmentImporter

    fun libraryRepository(): LibraryRepository
}

/** What the catalog and alignment view models need: the active profile's cloud services. Tests substitute it. */
interface CatalogServices {
    val entry: CatalogEntryPoint
}

@Singleton
class ProfileCatalogServices @Inject constructor(private val manager: ProfileScopeManager) : CatalogServices {
    override val entry: CatalogEntryPoint
        get() = EntryPoints.get(
            manager.requireActive().component,
            CatalogEntryPoint::class.java,
        )
}

/**
 * `ContentView.task(id: scenePhase)`: polls the pending catalog imports of the active profile every five seconds while
 * the process is in the foreground, and suspends the automatic downloads when it leaves it. Created with the first
 * catalog view model and kept for the process; a profile opened later is polled from its next foreground tick.
 */
@Singleton
class CatalogPoller internal constructor(
    private val model: () -> CatalogPolling?,
    lifecycle: Lifecycle,
) : DefaultLifecycleObserver {
    /**
     * `CatalogService.poll` runs from the first frame on iOS, not from the first visit to the catalog: the main
     * activity injects the poller, which follows the process lifecycle from then on.
     */
    @Inject
    constructor(manager: ProfileScopeManager) : this(
        { manager.active.value?.let { EntryPoints.get(it.component, CatalogEntryPoint::class.java).catalog() } },
        ProcessLifecycleOwner.get().lifecycle,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    init {
        val register = Runnable { lifecycle.addObserver(this) }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            register.run()
        } else {
            Handler(
                Looper.getMainLooper(),
            ).post(register)
        }
    }

    /** Nothing to do beyond construction; the call documents why the activity holds the poller. */
    fun ensureStarted() = Unit

    override fun onStart(owner: LifecycleOwner) {
        job?.cancel()
        job = scope.launch {
            while (true) {
                try {
                    model()?.poll()
                } catch (@Suppress("SwallowedException") error: ProfileClosedException) {
                    // The account changed under a finished import; the next poll asks the new profile.
                }
                delay(POLL_INTERVAL_MILLIS)
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        job?.cancel()
        job = null
        model()?.suspendAutomaticDownloads()
    }

    companion object {
        const val POLL_INTERVAL_MILLIS = 5_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
object SyncReportModule {
    @Provides
    @Singleton
    fun syncReportSender(service: SyncReportService): SyncReportSender = SyncReportSender(service::send)

    @Provides
    @Singleton
    fun feedbackBackend(service: FeedbackService): FeedbackBackend = object : FeedbackBackend {
        override suspend fun list() = service.list()
        override suspend fun send(draft: FeedbackDraft) = service.send(draft)
    }

    /** `LibraryBackupService.export` on iOS records "version (build)" and the OS version in the dictionary document. */
    @Provides
    @Singleton
    fun backupClient(): BackupClient = BackupClient(
        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        operatingSystem = "Android ${Build.VERSION.RELEASE ?: "unknown"}",
    )

    /** `SyncReport.currentClient`: the app version of this build, the OS, the device and the locale. */
    @Provides
    fun syncReportClient(): SyncReport.Client = SyncReport.currentClient(BuildConfig.VERSION_NAME)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class CatalogModule {
    companion object {
        @Provides
        fun catalogCoverLoader(
            @ApplicationContext context: Context,
        ): CatalogCoverLoader = CatalogCoverLoader.of(context)
    }

    @Binds
    abstract fun catalogServices(implementation: ProfileCatalogServices): CatalogServices

    @Binds
    abstract fun downloadKeeper(implementation: ForegroundDownloads): DownloadKeeper
}
