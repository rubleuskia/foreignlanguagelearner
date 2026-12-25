package com.rubleuskia.foreignlanguagelearner.ui.importing

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponentBuilder
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileEntryPoint
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileLibraryModule
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.LibraryBookImporter
import com.rubleuskia.foreignlanguagelearner.data.importing.MediaInfo
import com.rubleuskia.foreignlanguagelearner.data.importing.MediaProbe
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryRecoveryService
import com.rubleuskia.foreignlanguagelearner.data.library.WordTimingUpdateService
import com.rubleuskia.foreignlanguagelearner.data.premium.CatalogBookLocks
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import dagger.hilt.internal.GeneratedComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import java.io.File
import javax.inject.Provider

/** A guest profile over an in-memory database, opened the way the app opens a real one; any audio file is a minute long. */
class MemoryProfile(
    root: File,
    private val database: ProfileDatabase = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext()),
) : ProfileComponent, ProfileEntryPoint, GeneratedComponent {
    private val modules = ProfileLibraryModule
    val paths = LibraryPaths(
        ProfileStorage(ProfileStorage.Roots(File(root, "files"), File(root, "caches"))),
        AccountProfile.GUEST_ID,
    )
    private val probe = object : MediaProbe {
        override suspend fun probe(
            file: File,
            name: String,
        ): MediaInfo = MediaInfo(MINUTE, hasAudio = true, hasVideo = false)
    }
    private val settings by lazy {
        ProfileSettings(PreferenceDataStoreFactory.create { File(root, "ProfileDefaults.preferences_pb") })
    }
    private val books = modules.bookImportService(paths, probe)
    private val words = modules.vocabularyStore(database, paths, modules.vocabularyIndex(paths))
    private var scope = CoroutineScope(SupervisorJob())
    private val locks by lazy { modules.catalogBookLocks(libraryRepository(), settings, scope) }

    override fun profile(): AccountProfile = AccountProfile.guest
    override fun database(): ProfileDatabase = database
    override fun settings(): ProfileSettings = settings
    override fun libraryPaths(): LibraryPaths = paths
    override fun libraryRepository(): LibraryRepository =
        modules.libraryRepository(database, paths, modules.fileTransactions(paths))
    override fun recovery(): LibraryRecoveryService = error("unused")
    override fun vocabulary(): ReadingVocabularyStore = words
    override fun bookImport(): BookImportService = books
    override fun wordTimingUpdates(): WordTimingUpdateService = modules.wordTimingUpdates(database, paths)
    override fun importer(): LibraryBookImporter = modules.importer(
        database,
        paths,
        books,
        modules.mediaImportService(paths, probe),
        modules.resourceUpdates(database, paths),
        scope,
    )
    override fun backup(): LibraryBackupService = error("unused")
    override fun catalogBookLocks(): CatalogBookLocks = locks

    /**
     * A scope manager with this profile open as the guest; it opens [next] for the account after that. A [component]
     * stands in for this one when a test needs more entry points.
     */
    fun open(next: MemoryProfile? = null, component: ProfileComponent = this): ProfileScopeManager {
        val builders = listOfNotNull(Builder(component), next?.let { it.Builder(it) }).iterator()
        return ProfileScopeManager(Provider { builders.next() }).also { it.open(AccountProfile.guest) }
    }

    private inner class Builder(private val component: ProfileComponent) : ProfileComponentBuilder {
        override fun profile(profile: AccountProfile) = this
        override fun scope(scope: CoroutineScope) = apply { this@MemoryProfile.scope = scope }
        override fun build(): ProfileComponent = component
    }
}

private const val MINUTE = 60.0
