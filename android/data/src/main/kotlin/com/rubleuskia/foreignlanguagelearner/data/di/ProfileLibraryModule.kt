package com.rubleuskia.foreignlanguagelearner.data.di

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.backup.BackupClient
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.data.backup.ProfileLibraryBackupService
import com.rubleuskia.foreignlanguagelearner.data.backup.WordExplanationCacheFile
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.LibraryBookImporter
import com.rubleuskia.foreignlanguagelearner.data.importing.MediaImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.MediaMetadataRetrieverProbe
import com.rubleuskia.foreignlanguagelearner.data.importing.MediaProbe
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceUpdateService
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryFileTransactionService
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryRecoveryService
import com.rubleuskia.foreignlanguagelearner.data.library.WordTimingUpdateService
import com.rubleuskia.foreignlanguagelearner.data.premium.CatalogBookLocks
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyIndex
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import kotlinx.coroutines.CoroutineScope
import java.io.File

/** The library services of one profile: folders, import, vocabulary index, recovery, backup. */
@Module
@InstallIn(ProfileComponent::class)
object ProfileLibraryModule {
    @Provides
    @ProfileScoped
    fun libraryPaths(storage: ProfileStorage, profile: AccountProfile): LibraryPaths = LibraryPaths(storage, profile.id)

    @Provides
    @ProfileScoped
    fun fileTransactions(paths: LibraryPaths): LibraryFileTransactionService = LibraryFileTransactionService(paths)

    @Provides
    @ProfileScoped
    fun recovery(
        database: ProfileDatabase,
        paths: LibraryPaths,
        transactions: LibraryFileTransactionService,
    ): LibraryRecoveryService = LibraryRecoveryService(database, paths, transactions)

    @Provides
    @ProfileScoped
    fun mediaProbe(): MediaProbe = MediaMetadataRetrieverProbe()

    @Provides
    @ProfileScoped
    fun vocabularyIndex(paths: LibraryPaths): VocabularyIndex =
        VocabularyIndex(File(paths.vocabularyIndex, VocabularyIndex.FILE_NAME))

    @Provides
    @ProfileScoped
    fun vocabularyStore(
        database: ProfileDatabase,
        paths: LibraryPaths,
        index: VocabularyIndex,
    ): ReadingVocabularyStore =
        ReadingVocabularyStore(database, paths::bookDirectory, index)

    @Provides
    @ProfileScoped
    fun bookImportService(paths: LibraryPaths, probe: MediaProbe): BookImportService = BookImportService(paths, probe)

    @Provides
    @ProfileScoped
    fun mediaImportService(paths: LibraryPaths, probe: MediaProbe): MediaImportService = MediaImportService(
        paths,
        probe,
    )

    @Provides
    @ProfileScoped
    fun resourceUpdates(database: ProfileDatabase, paths: LibraryPaths): BookResourceUpdateService =
        BookResourceUpdateService(database, paths)

    @Provides
    @ProfileScoped
    fun wordTimingUpdates(database: ProfileDatabase, paths: LibraryPaths): WordTimingUpdateService =
        WordTimingUpdateService(database, paths)

    @Provides
    @ProfileScoped
    @Suppress("LongParameterList") // A provider lists what the service is built from.
    fun importer(
        database: ProfileDatabase,
        paths: LibraryPaths,
        service: BookImportService,
        media: MediaImportService,
        updates: BookResourceUpdateService,
        scope: CoroutineScope,
    ): LibraryBookImporter = LibraryBookImporter(database, paths, service, media, updates, scope)

    @Provides
    @ProfileScoped
    fun libraryRepository(
        database: ProfileDatabase,
        paths: LibraryPaths,
        transactions: LibraryFileTransactionService,
    ): LibraryRepository = LibraryRepository(database, paths, transactions)

    @Provides
    @ProfileScoped
    fun catalogBookLocks(
        repository: LibraryRepository,
        settings: ProfileSettings,
        scope: CoroutineScope,
    ): CatalogBookLocks = CatalogBookLocks(repository.observeItems(), settings.premiumSnapshot, scope)

    @Provides
    @ProfileScoped
    @Suppress("LongParameterList") // A provider lists what the service is built from.
    fun backup(
        database: ProfileDatabase,
        paths: LibraryPaths,
        settings: ProfileSettings,
        device: DeviceSettings,
        @WordExplanationCacheFile explanations: File,
        client: BackupClient,
    ): LibraryBackupService = ProfileLibraryBackupService(database, paths, settings, device, explanations, client)
}
