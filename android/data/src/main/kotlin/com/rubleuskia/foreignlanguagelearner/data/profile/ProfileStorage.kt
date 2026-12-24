package com.rubleuskia.foreignlanguagelearner.data.profile

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Locations of per-profile learning data. The guest keeps the original layout at the roots; each account lives in
 * `Profiles/<id>/` under both roots. Device-level data (diagnostics, operator caches, reader appearance) stays outside
 * every profile. Mirrors `ProfileStorage` in the iOS app with Android file names (`default.db` instead of `default.store`,
 * `ProfileDefaults.preferences_pb` instead of `ProfileDefaults.plist`).
 */
class ProfileStorage internal constructor(
    val roots: Roots,
    private val move: (source: File, destination: File) -> Unit,
) {
    constructor(roots: Roots) : this(roots, ::atomicMove)

    /** `files` is the app's `filesDir`, `caches` its `cacheDir`. */
    data class Roots(val files: File, val caches: File)

    /** Profile-owned entries under the profile's files root. */
    enum class Item(val entryName: String, val isFile: Boolean = false, val isDerived: Boolean = false) {
        STORE("default.db", isFile = true),
        STORE_SHM("default.db-shm", isFile = true),
        STORE_WAL("default.db-wal", isFile = true),
        LIBRARY("Library"),
        RESOURCE_JOURNALS("ResourceJournals"),
        IMPORT_STAGING("ImportStaging"),
        IMPORT_JOURNALS("ImportJournals"),
        LIBRARY_TRASH("LibraryTrash"),
        DELETE_JOURNALS("DeleteJournals"),
        DEFAULTS("ProfileDefaults.preferences_pb", isFile = true),

        /** Disposable projection rebuilt from the store; deleted instead of moved. */
        VOCABULARY_INDEX("VocabularyIndex", isDerived = true),
    }

    /** Profile-owned derived caches under the profile's caches root; always deleted, never moved. */
    enum class CacheItem(val entryName: String) {
        ACTIVITY("Activity"),
        VOCABULARY_POSITIONS("VocabularyPositions-v1"),
    }

    fun filesRoot(profileId: String): File =
        if (profileId == AccountProfile.GUEST_ID) roots.files else File(roots.files, "$PROFILES_DIRECTORY/$profileId")

    fun cachesRoot(profileId: String): File =
        if (profileId == AccountProfile.GUEST_ID) roots.caches else File(roots.caches, "$PROFILES_DIRECTORY/$profileId")

    fun file(item: Item, profileId: String): File = File(filesRoot(profileId), item.entryName)

    fun file(item: CacheItem, profileId: String): File = File(cachesRoot(profileId), item.entryName)

    /** True when the profile has never stored learning data on this device. */
    fun isEmpty(profileId: String): Boolean = Item.entries.none { !it.isDerived && file(it, profileId).exists() }

    /**
     * Moves every guest-owned entry into an empty account profile and drops guest projections and caches.
     * The guest's Room database and DataStore must already be closed. All or nothing: on failure every entry
     * already moved goes back so the guest keeps a consistent store and library.
     */
    @Throws(IOException::class, ProfileStorageException::class)
    fun moveGuest(toProfileId: String) {
        require(toProfileId != AccountProfile.GUEST_ID) { "The guest cannot be moved into itself" }
        if (!isEmpty(toProfileId)) throw ProfileStorageException.TargetNotEmpty(toProfileId)
        createDirectory(filesRoot(toProfileId))
        val moved = mutableListOf<Item>()
        try {
            for (item in ownedEntries(AccountProfile.GUEST_ID)) {
                move(file(item, AccountProfile.GUEST_ID), file(item, toProfileId))
                moved += item
            }
        } catch (error: IOException) {
            for (item in moved.asReversed()) {
                runCatching { move(file(item, toProfileId), file(item, AccountProfile.GUEST_ID)) }
            }
            throw error
        }
        for (item in Item.entries) {
            if (item.isDerived) file(item, AccountProfile.GUEST_ID).deleteRecursively()
        }
        // The data has moved: a cache that stays behind must not report the transfer as failed.
        runCatching { removeCaches(AccountProfile.GUEST_ID) }
    }

    /** The non-derived entries that exist for the profile, in the order they are moved. */
    private fun ownedEntries(profileId: String): List<Item> =
        Item.entries.filter { !it.isDerived && file(it, profileId).exists() }

    private fun createDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create $directory")
    }

    /**
     * Deletes everything an account keeps on this device ("delete local account data"): both `Profiles/<id>/` roots.
     * The guest cannot be deleted this way, and the profile's database and DataStore must already be closed.
     */
    @Throws(IOException::class)
    fun deleteProfile(profileId: String) {
        require(profileId != AccountProfile.GUEST_ID) { "The guest profile is never deleted" }
        for (root in listOf(filesRoot(profileId), cachesRoot(profileId))) {
            if (root.exists() && !root.deleteRecursively()) throw IOException("Cannot delete $root")
        }
    }

    fun removeCaches(profileId: String) {
        for (item in CacheItem.entries) {
            val cache = file(item, profileId)
            if (cache.exists() && !cache.deleteRecursively()) throw IOException("Cannot delete $cache")
        }
    }

    private companion object {
        const val PROFILES_DIRECTORY = "Profiles"

        fun atomicMove(source: File, destination: File) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }
}

sealed class ProfileStorageException(message: String) : Exception(message) {
    /** The account already has data on this device; guest data was not moved. */
    class TargetNotEmpty(profileId: String) : ProfileStorageException("Profile $profileId already has data")

    /** A second transfer on the same device is refused even when the account is empty. */
    class AlreadyTransferred : ProfileStorageException("Guest data was already moved on this device")
}
