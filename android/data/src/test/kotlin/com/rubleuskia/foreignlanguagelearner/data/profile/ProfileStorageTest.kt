package com.rubleuskia.foreignlanguagelearner.data.profile

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage.CacheItem
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The counterpart of `ProfileStorageTests` in `Tests/Unit/AccountProfileTests.swift`. */
class ProfileStorageTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private lateinit var roots: ProfileStorage.Roots
    private lateinit var storage: ProfileStorage

    @Before
    fun setUp() {
        roots = ProfileStorage.Roots(files = temporary.newFolder("files"), caches = temporary.newFolder("cache"))
        storage = ProfileStorage(roots)
    }

    private fun write(text: String, file: File) {
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    @Test
    fun guestKeepsOriginalLayoutAndAccountsAreIsolated() {
        val account = AccountProfile.google(subject = "123", email = "a@example.com", name = null)
        assertEquals(File(roots.files, "default.db"), storage.file(Item.STORE, AccountProfile.GUEST_ID))
        assertEquals(
            File(roots.files, "ProfileDefaults.preferences_pb"),
            storage.file(Item.DEFAULTS, AccountProfile.GUEST_ID),
        )
        assertEquals(account.id, storage.file(Item.LIBRARY, account.id).parentFile!!.name)
        assertEquals(File(roots.files, "Profiles/${account.id}/Library"), storage.file(Item.LIBRARY, account.id))
        assertNotEquals(
            storage.file(CacheItem.ACTIVITY, account.id),
            storage.file(CacheItem.ACTIVITY, AccountProfile.GUEST_ID),
        )
        assertEquals(
            File(roots.caches, "Profiles/${account.id}/Activity"),
            storage.file(CacheItem.ACTIVITY, account.id),
        )
    }

    @Test
    fun movingGuestTransfersOwnedDataDropsDerivedAndKeepsDeviceData() {
        val target = AccountProfile.google(subject = "s", email = null, name = null).id
        write("db", storage.file(Item.STORE, AccountProfile.GUEST_ID))
        write("book", File(storage.file(Item.LIBRARY, AccountProfile.GUEST_ID), "B/transcript.txt"))
        write("defaults", storage.file(Item.DEFAULTS, AccountProfile.GUEST_ID))
        write("index", File(storage.file(Item.VOCABULARY_INDEX, AccountProfile.GUEST_ID), "index-v1.sqlite"))
        write("stats", File(storage.file(CacheItem.ACTIVITY, AccountProfile.GUEST_ID), "statistics-v1.json"))
        val device = File(roots.files, "Diagnostics/context-log.json")
        write("log", device)
        assertTrue(storage.isEmpty(target))

        storage.moveGuest(target)

        assertTrue(storage.isEmpty(AccountProfile.GUEST_ID))
        assertEquals("db", storage.file(Item.STORE, target).readText())
        assertTrue(File(storage.file(Item.LIBRARY, target), "B/transcript.txt").exists())
        assertEquals("defaults", storage.file(Item.DEFAULTS, target).readText())
        assertFalse(storage.file(Item.VOCABULARY_INDEX, AccountProfile.GUEST_ID).exists())
        assertFalse(storage.file(Item.VOCABULARY_INDEX, target).exists())
        assertFalse(storage.file(CacheItem.ACTIVITY, AccountProfile.GUEST_ID).exists())
        assertTrue(device.exists())
    }

    @Test
    fun guestIsNeverMergedIntoAnAccountWithData() {
        val target = AccountProfile.google(subject = "s", email = null, name = null).id
        write("guest", storage.file(Item.STORE, AccountProfile.GUEST_ID))
        write("account", storage.file(Item.STORE, target))

        assertThrows(ProfileStorageException.TargetNotEmpty::class.java) { storage.moveGuest(target) }

        assertEquals("guest", storage.file(Item.STORE, AccountProfile.GUEST_ID).readText())
        assertEquals("account", storage.file(Item.STORE, target).readText())
    }

    @Test
    fun failedMovePutsEveryMovedEntryBack() {
        val target = AccountProfile.google(subject = "s", email = null, name = null).id
        val failing = ProfileStorage(roots) { source, destination ->
            if (source.name == Item.LIBRARY.entryName) throw IOException("disk full")
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        write("db", failing.file(Item.STORE, AccountProfile.GUEST_ID))
        write("book", File(failing.file(Item.LIBRARY, AccountProfile.GUEST_ID), "B/transcript.txt"))
        write("index", File(failing.file(Item.VOCABULARY_INDEX, AccountProfile.GUEST_ID), "index-v1.sqlite"))

        assertThrows(IOException::class.java) { failing.moveGuest(target) }

        assertEquals("db", failing.file(Item.STORE, AccountProfile.GUEST_ID).readText())
        assertTrue(File(failing.file(Item.LIBRARY, AccountProfile.GUEST_ID), "B/transcript.txt").exists())
        assertTrue(failing.file(Item.VOCABULARY_INDEX, AccountProfile.GUEST_ID).exists())
        assertTrue(failing.isEmpty(target))
    }

    /** An error here would leave the guest on screen with an empty library, although everything has moved. */
    @Test
    fun aCacheThatCannotBeDeletedDoesNotFailTheMove() {
        val target = AccountProfile.google(subject = "s", email = null, name = null).id
        write("db", storage.file(Item.STORE, AccountProfile.GUEST_ID))
        val cache = storage.file(CacheItem.ACTIVITY, AccountProfile.GUEST_ID)
        write("stats", File(cache, "statistics-v1.json"))
        assertTrue(cache.setWritable(false))
        try {
            storage.moveGuest(target)
        } finally {
            cache.setWritable(true)
        }

        assertEquals("db", storage.file(Item.STORE, target).readText())
        assertTrue(storage.isEmpty(AccountProfile.GUEST_ID))
    }

    @Test
    fun removingCachesLeavesProfileData() {
        write("db", storage.file(Item.STORE, AccountProfile.GUEST_ID))
        write("stats", File(storage.file(CacheItem.ACTIVITY, AccountProfile.GUEST_ID), "statistics-v1.json"))
        write("pos", File(storage.file(CacheItem.VOCABULARY_POSITIONS, AccountProfile.GUEST_ID), "p.json"))

        storage.removeCaches(AccountProfile.GUEST_ID)

        assertFalse(storage.file(CacheItem.ACTIVITY, AccountProfile.GUEST_ID).exists())
        assertFalse(storage.file(CacheItem.VOCABULARY_POSITIONS, AccountProfile.GUEST_ID).exists())
        assertTrue(storage.file(Item.STORE, AccountProfile.GUEST_ID).exists())
    }

    @Test
    fun deletingAnAccountRemovesBothRootsAndSparesGuestAndDevice() {
        val account = AccountProfile.google(subject = "s", email = null, name = null).id
        write("db", storage.file(Item.STORE, account))
        write("book", File(storage.file(Item.LIBRARY, account), "B/transcript.txt"))
        write("stats", File(storage.file(CacheItem.ACTIVITY, account), "statistics-v1.json"))
        write("guest", storage.file(Item.STORE, AccountProfile.GUEST_ID))
        val device = File(roots.files, "Diagnostics/context-log.json")
        write("log", device)

        storage.deleteProfile(account)

        assertTrue(storage.isEmpty(account))
        assertFalse(storage.filesRoot(account).exists())
        assertFalse(storage.cachesRoot(account).exists())
        assertEquals("guest", storage.file(Item.STORE, AccountProfile.GUEST_ID).readText())
        assertTrue(device.exists())
        assertThrows(IllegalArgumentException::class.java) { storage.deleteProfile(AccountProfile.GUEST_ID) }
    }
}
