package com.rubleuskia.foreignlanguagelearner.data.di

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.LibraryBookImporter
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryRecoveryService
import com.rubleuskia.foreignlanguagelearner.data.library.WordTimingUpdateService
import com.rubleuskia.foreignlanguagelearner.data.premium.CatalogBookLocks
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import dagger.BindsInstance
import dagger.hilt.DefineComponent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import javax.inject.Scope

/**
 * Lifetime of everything that belongs to the active profile: the Room database, profile settings, later the
 * translation coordinator and the vocabulary index.
 */
@Scope
@Retention(AnnotationRetention.RUNTIME)
annotation class ProfileScoped

/**
 * The Hilt component recreated when the active profile changes, the counterpart of the per-profile object tree in
 * `ForeignLanguageLearnerApp.swift`.
 */
@ProfileScoped
@DefineComponent(parent = SingletonComponent::class)
interface ProfileComponent

@DefineComponent.Builder
interface ProfileComponentBuilder {
    fun profile(@BindsInstance profile: AccountProfile): ProfileComponentBuilder

    fun scope(@BindsInstance scope: CoroutineScope): ProfileComponentBuilder

    fun build(): ProfileComponent
}

/** The profile-scoped objects reachable from the active [ProfileComponent]. */
@EntryPoint
@InstallIn(ProfileComponent::class)
interface ProfileEntryPoint {
    fun profile(): AccountProfile

    fun database(): ProfileDatabase

    fun settings(): ProfileSettings

    fun libraryPaths(): LibraryPaths

    fun libraryRepository(): LibraryRepository

    fun recovery(): LibraryRecoveryService

    fun vocabulary(): ReadingVocabularyStore

    fun bookImport(): BookImportService

    fun importer(): LibraryBookImporter

    fun wordTimingUpdates(): WordTimingUpdateService

    fun backup(): LibraryBackupService

    fun catalogBookLocks(): CatalogBookLocks
}
