package com.rubleuskia.foreignlanguagelearner.data.premium

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileModule
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/**
 * What the backend last said about Premium is kept with the profile of its account, and the locks of that profile's
 * library follow it.
 */
class PremiumSnapshotStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val storage by lazy {
        ProfileStorage(ProfileStorage.Roots(File(temporary.root, "files"), File(temporary.root, "caches")))
    }
    private val ended =
        PremiumSnapshot(premium = false, freeCatalogBooks = listOf("kept"), checkedAt = NOW, clock = NOW)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun settings(profile: AccountProfile): ProfileSettings = ProfileModule.settings(storage, profile, scope)

    private fun account(subject: String) = AccountProfile.google(subject, email = null, name = null)

    private fun book(catalogId: String?) = LearningItemEntity(
        id = UUID.randomUUID(),
        title = catalogId ?: "Own",
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 0.0,
        sourceLanguageCode = "pl",
        builtinLibraryID = catalogId,
    )

    @Test
    fun twoAccountsAndTheGuestDoNotShareTheSnapshot() = runBlocking {
        val first = settings(account("1"))
        val second = settings(account("2"))
        val guest = settings(AccountProfile.guest)
        first.setPremiumSnapshot(ended)
        assertEquals(ended, first.premiumSnapshot.first())
        assertNull(second.premiumSnapshot.first())
        assertNull(guest.premiumSnapshot.first())

        val paid = PremiumSnapshot(true, NOW + DAY, emptyList(), checkedAt = NOW, clock = NOW)
        second.setPremiumSnapshot(paid)
        assertEquals(ended, first.premiumSnapshot.first())
        assertEquals(paid, second.premiumSnapshot.first())
        assertTrue(storage.file(ProfileStorage.Item.DEFAULTS, account("1").id).isFile)
    }

    @Test
    fun theSnapshotOutlivesTheProcessAndIsReplacedOrRemovedWhole() = runBlocking {
        val profile = account("1")
        val writing = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        ProfileModule.settings(storage, profile, writing).setPremiumSnapshot(ended)
        writing.coroutineContext.job.cancelAndJoin()

        val reopened = settings(profile)
        assertEquals(ended, reopened.premiumSnapshot.first())
        val paid = PremiumSnapshot(true, NOW + DAY, listOf("a", "b"), checkedAt = NOW + 5, clock = NOW + 5)
        reopened.setPremiumSnapshot(paid)
        assertEquals(paid, reopened.premiumSnapshot.first())
        // An operator has no limits: the answer without them leaves nothing behind.
        reopened.setPremiumSnapshot(null)
        assertNull(reopened.premiumSnapshot.first())
        assertNull(reopened.advancePremiumClock(NOW + 10))
    }

    @Test
    fun theClockOnlyMovesForwardAndIsStored() = runBlocking {
        val settings = settings(account("1"))
        settings.setPremiumSnapshot(ended)
        assertEquals(NOW + 100, settings.advancePremiumClock(NOW + 100)?.clock)
        // The device's clock was set back: the stored one stays.
        assertEquals(NOW + 100, settings.advancePremiumClock(NOW - DAY)?.clock)
        assertEquals(ended.copy(clock = NOW + 100), settings.premiumSnapshot.first())
    }

    @Test
    fun aValueThatCannotBeReadIsNoSnapshot() = runBlocking {
        val settings = settings(account("1"))
        settings.store.edit { it[stringPreferencesKey("premium.snapshot.v1")] = "{\"premium\":" }
        assertNull(settings.premiumSnapshot.first())
        assertNull(settings.advancePremiumClock(NOW))
    }

    @Test
    fun theLocksFollowTheLibraryAndTheSnapshot() = runBlocking {
        val own = book(null)
        val added = book("lalka")
        val kept = book("kept")
        val items = MutableStateFlow(listOf(own, added, kept))
        val snapshots = MutableStateFlow<PremiumSnapshot?>(null)
        var time = NOW
        val locks = CatalogBookLocks(items, snapshots, scope) { time }

        // A guest and an account the backend has not answered about: nothing closes.
        assertEquals(emptyMap<UUID, CatalogBookAccess.State>(), locks.closed.first())
        assertEquals(CatalogBookAccess.State.OPEN, locks.state(added.id))

        snapshots.value = ended
        assertEquals(mapOf(added.id to CatalogBookAccess.State.PREMIUM_ENDED), locks.closed.first())
        assertEquals(CatalogBookAccess.State.PREMIUM_ENDED, locks.state(added.id))
        assertEquals(CatalogBookAccess.State.OPEN, locks.state(kept.id))
        assertEquals(CatalogBookAccess.State.OPEN, locks.state(own.id))
        assertEquals(CatalogBookAccess.State.OPEN, locks.state(UUID.randomUUID()))

        // Premium is back; a week past its stored end the app has to ask again.
        snapshots.value = PremiumSnapshot(true, NOW + DAY, listOf("kept"), checkedAt = NOW, clock = NOW)
        assertEquals(emptyMap<UUID, CatalogBookAccess.State>(), locks.closed.first())
        time = NOW + DAY + CatalogBookAccess.GRACE_SECONDS + 1
        assertEquals(CatalogBookAccess.State.NEEDS_CHECK, locks.state(added.id))
        snapshots.value = snapshots.value?.seenAt(time)
        assertEquals(mapOf(added.id to CatalogBookAccess.State.NEEDS_CHECK), locks.closed.first())

        // The book is deleted: its lock goes with it.
        items.value = listOf(own, kept)
        assertEquals(emptyMap<UUID, CatalogBookAccess.State>(), locks.closed.first())
    }

    private companion object {
        const val NOW = 1_800_000_000L
        const val DAY = 24 * 60 * 60L
    }
}
