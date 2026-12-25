package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportPreview
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.backup.BackupImportPreview
import com.rubleuskia.foreignlanguagelearner.data.backup.DictionaryImportSummary
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.toRecord
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponentBuilder
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileEntryPoint
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileLibraryModule
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.LibraryBookImporter
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryRecoveryService
import com.rubleuskia.foreignlanguagelearner.data.library.WordTimingUpdateService
import com.rubleuskia.foreignlanguagelearner.data.premium.CatalogBookLocks
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.BookAutoTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.DictionaryTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageAvailability
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageModelDownloads
import com.rubleuskia.foreignlanguagelearner.data.translation.OnDeviceTranslator
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCache
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.di.TranslationEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.TranslationServices
import dagger.hilt.internal.GeneratedComponent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Instant
import java.util.UUID
import javax.inject.Provider

/**
 * `LibraryBackupMenu.restore` on iOS: queued translations of the incoming entries are cancelled before the restore
 * and the restored entries still pending are queued after it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BackupViewModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    /** Queries run inline, as in `DictionaryTranslationCoordinatorTest`, so the test dispatcher drives everything. */
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ProfileDatabase::class.java,
    ).allowMainThreadQueries().setQueryExecutor { it.run() }.setTransactionExecutor { it.run() }.build()
    private val translator = GatedTranslator()
    private val coordinator by lazy {
        DictionaryTranslationCoordinator(database.dictionaryEntries(), database.learningItems(), translator, scope)
    }
    private val item = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Antek",
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "t.txt",
        duration = 0.0,
    )
    private val blocker = entry("pierwszy")
    private val incoming = entry("drugi")
    private var pendingAfterRestore: List<UUID> = emptyList()
    private var failure: LibraryBackupException? = null
    private var changed: BackupImportPreview? = null
    private lateinit var profiles: ProfileScopeManager

    /** A translator whose first job never finishes, so every later id stays visible in the queue. */
    private class GatedTranslator : OnDeviceTranslator {
        val gate = CompletableDeferred<Unit>()
        override suspend fun availability(
            sourceLanguage: String,
            targetLanguage: String,
        ) = LanguageAvailability.INSTALLED
        override suspend fun translate(text: String, sourceLanguage: String, targetLanguage: String): String {
            gate.await()
            return text
        }
        override suspend fun downloadModel(
            sourceLanguage: String,
            targetLanguage: String,
            allowCellular: Boolean,
        ) = Unit
    }

    private fun entry(text: String) = DictionaryEntryEntity(
        id = UUID.randomUUID(),
        text = text,
        sourceItemID = item.id,
        sourceTitle = item.title,
        segmentIndex = 0,
        sourceLanguageCode = "pl",
        targetLanguageCode = "ru",
    )

    /** The backup service as the view model sees it: the preview names [incoming], the restore reports the pending ids. */
    private val backup = object : LibraryBackupService {
        override suspend fun export(): ByteArray = error("unused")
        override suspend fun preview(bytes: ByteArray, mode: DictionaryImportMode): BackupImportPreview {
            val document = DictionaryTransferService.decode(
                DictionaryTransferService.export(listOf(incoming.toRecord()), includeContext = false),
            )
            val plan =
                DictionaryImportPreview(
                    document,
                    mode,
                    additions = 1,
                    translationChanges = 0,
                    unchanged = 0,
                    conflicts = 0,
                    skipped = 0,
                )
            return BackupImportPreview.Dictionary(DictionaryImportSummary(mode, 1, 0, emptyList()), plan)
        }
        override suspend fun refresh(preview: BackupImportPreview): BackupImportPreview = changed ?: preview
        override suspend fun restore(preview: BackupImportPreview): List<UUID> {
            failure?.let { throw it }
            return pendingAfterRestore
        }
    }

    private inner class Profile : ProfileComponent, ProfileEntryPoint, TranslationEntryPoint, GeneratedComponent {
        private val paths = LibraryPaths(
            ProfileStorage(ProfileStorage.Roots(File(folder.root, "files"), File(folder.root, "caches"))),
            AccountProfile.GUEST_ID,
        )
        private val words = ProfileLibraryModule.vocabularyStore(
            database,
            paths,
            ProfileLibraryModule.vocabularyIndex(paths),
        )
        override fun profile(): AccountProfile = AccountProfile.guest
        override fun database(): ProfileDatabase = database
        override fun settings(): ProfileSettings = error("unused")
        override fun libraryPaths(): LibraryPaths = paths
        override fun libraryRepository(): LibraryRepository = error("unused")
        override fun recovery(): LibraryRecoveryService = error("unused")
        override fun vocabulary(): ReadingVocabularyStore = words
        override fun bookImport(): BookImportService = error("unused")
        override fun wordTimingUpdates(): WordTimingUpdateService = error("unused")
        override fun importer(): LibraryBookImporter = error("unused")
        override fun backup(): LibraryBackupService = this@BackupViewModelTest.backup
        override fun catalogBookLocks(): CatalogBookLocks = error("unused")
        override fun dictionaryStore(): DictionaryStore = error("unused")
        override fun dictionaryTranslation(): DictionaryTranslationCoordinator = coordinator
        override fun modelDownloads(): LanguageModelDownloads = error("unused")
        override fun contextualTranslation(): ContextualTranslationCoordinator = error("unused")
        override fun bookAutoTranslation(): BookAutoTranslationCoordinator = error("unused")
        override fun selectionTranslations(): SelectionTranslationCache = error("unused")
        override fun phraseAudioEnvironment(): PhraseAudioEnvironment = error("unused")
        override fun wordExplanations(): WordExplanationGateway = error("unused")
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        scope.launch {
            database.learningItems().upsert(item)
            database.dictionaryEntries().upsert(listOf(blocker, incoming))
            coordinator.enqueue(blocker)
            coordinator.enqueue(incoming)
        }
        scope.runCurrent()
        val profile = Profile()
        scope.launch { profile.vocabulary().start() }
        settle { profile.vocabulary().ready }
        profiles = ProfileScopeManager(
            Provider {
                object : ProfileComponentBuilder {
                    override fun profile(profile: AccountProfile) = this
                    override fun scope(scope: CoroutineScope) = this
                    override fun build(): ProfileComponent = profile
                }
            },
        )
        profiles.open(AccountProfile.guest)
    }

    @After
    fun tearDown() {
        profiles.close()
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun queued(): List<UUID> = runBlocking { coordinator.queuedIDs() }

    /** The file read of `readImport` and the restore hop to real IO threads: run the test dispatcher until [done]. */
    private fun settle(done: () -> Boolean) {
        repeat(SETTLE_ATTEMPTS) {
            scope.runCurrent()
            if (done()) return
            Thread.sleep(SETTLE_STEP_MILLIS)
        }
        error("the view model did not settle")
    }

    private fun viewModel() = BackupViewModel(ProfileServices(profiles), TranslationServices(profiles))

    /** Reads any file through the view model; the fake backup service ignores the bytes. */
    private fun BackupViewModel.review() = readImport(
        ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver,
        android.net.Uri.fromFile(folder.newFile("backup.json").apply { writeText("{}") }),
    )

    @Test fun restoreDropsTheQueuedTranslationsOfTheIncomingEntries() {
        assertEquals(blocker.id, coordinator.currentJob.value?.id)
        assertEquals(listOf(incoming.id), queued())
        val viewModel = viewModel()
        viewModel.review()
        settle { viewModel.state.value.preview != null || viewModel.state.value.error != null }
        assertNull(viewModel.state.value.error)
        viewModel.restore()
        settle { viewModel.state.value.preview == null || viewModel.state.value.restoreError != null }
        assertNull(viewModel.state.value.restoreError)
        assertEquals(emptyList<UUID>(), queued())
    }

    @Test fun restoreQueuesTheRestoredEntriesStillPending() {
        pendingAfterRestore = listOf(incoming.id)
        val viewModel = viewModel()
        viewModel.review()
        settle { viewModel.state.value.preview != null || viewModel.state.value.error != null }
        assertNull(viewModel.state.value.error)
        viewModel.restore()
        settle { viewModel.state.value.preview == null || viewModel.state.value.restoreError != null }
        assertNull(viewModel.state.value.restoreError)
        assertEquals(listOf(incoming.id), queued())
    }

    @Test fun aFinishedImportIsConfirmedOnceAndAFailedOneIsNot() {
        val viewModel = viewModel()
        viewModel.review()
        settle { viewModel.state.value.preview != null || viewModel.state.value.error != null }
        assertNull(viewModel.state.value.completion)
        failure = LibraryBackupException("Conflicting activity identity.")
        viewModel.restore()
        settle { viewModel.state.value.restoreError != null }
        assertEquals(LocalizableMessage("Conflicting activity identity."), viewModel.state.value.restoreError)
        assertNull(viewModel.state.value.completion)
        failure = null
        viewModel.restore()
        settle { viewModel.state.value.preview == null }
        assertEquals(LocalizableMessage("Dictionary imported."), viewModel.state.value.completion)
        viewModel.dismissCompletion()
        assertNull(viewModel.state.value.completion)
    }

    @Test fun aLibraryChangedSinceTheReviewIsPreviewedAgainAndNothingElseHappens() {
        val viewModel = viewModel()
        viewModel.review()
        settle { viewModel.state.value.preview != null || viewModel.state.value.error != null }
        val reviewed = viewModel.state.value.preview as BackupImportPreview.Dictionary
        val current = reviewed.copy(
            plan = reviewed.plan.copy(vocabularyDuplicates = 1, vocabularySnapshot = mapOf("pl|kot" to Instant.EPOCH)),
        )
        changed = current
        viewModel.restore()
        settle { viewModel.state.value.restoreError != null || viewModel.state.value.completion != null }
        assertEquals(current, viewModel.state.value.preview)
        assertEquals(
            LocalizableMessage("The text or known words changed. Review the completion again."),
            viewModel.state.value.restoreError,
        )
        assertEquals(listOf(incoming.id), queued())
        // The new preview is what the user confirms next.
        viewModel.restore()
        settle { viewModel.state.value.completion != null }
        assertNull(viewModel.state.value.preview)
    }

    @Test fun aFileThatCannotBeOpenedIsReportedWithoutTheReasonOfTheSystem() {
        val viewModel = viewModel()
        viewModel.readImport(
            ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver,
            android.net.Uri.fromFile(File(folder.root, "missing.json")),
        )
        settle { viewModel.state.value.error != null }
        assertEquals(LocalizableMessage("Cannot read the backup."), viewModel.state.value.error)
    }

    /** R3-AND1-07: a provider answers so when the picked document is gone, in English and with its own address. */
    @Test fun aFileWithoutPermissionIsReportedWithoutTheReasonOfTheSystem() {
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        val uri = android.net.Uri.parse("content://documents/backup.json")
        val denied = { throw SecurityException("Permission Denial: reading $uri") }
        shadowOf(resolver).registerInputStreamSupplier(uri, denied)
        val viewModel = viewModel()
        viewModel.readImport(resolver, uri)
        settle { viewModel.state.value.error != null }
        assertEquals(LocalizableMessage("Cannot read the backup."), viewModel.state.value.error)
    }

    private companion object {
        const val SETTLE_ATTEMPTS = 500
        const val SETTLE_STEP_MILLIS = 10L
    }
}
