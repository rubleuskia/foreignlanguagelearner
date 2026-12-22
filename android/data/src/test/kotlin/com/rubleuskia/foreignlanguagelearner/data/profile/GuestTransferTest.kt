package com.rubleuskia.foreignlanguagelearner.data.profile

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The guest-transfer rules of `AccountModel.open(identity:)` on iOS: offered once, into an empty account, all or nothing. */
class GuestTransferTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var storage: ProfileStorage
    private lateinit var settings: DeviceSettings
    private lateinit var transfer: GuestTransfer
    private val account = AccountProfile.google(subject = "s", email = "a@example.com", name = "A")

    @Before
    fun setUp() {
        val files = temporary.newFolder("files")
        storage = ProfileStorage(ProfileStorage.Roots(files = files, caches = temporary.newFolder("cache")))
        settings = DeviceSettings(PreferenceDataStoreFactory.create(scope = scope) { File(files, DeviceSettings.FILE_NAME) })
        transfer = GuestTransfer(storage, settings)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun guestStore(): File = storage.file(ProfileStorage.Item.STORE, AccountProfile.GUEST_ID).also {
        it.parentFile?.mkdirs()
        it.writeText("guest")
    }

    @Test
    fun offeredOnlyFromGuestWithDataIntoEmptyAccount() = runBlocking {
        guestStore()
        assertTrue(transfer.isOffered(AccountProfile.guest, account, guestHasLearningData = true))
        assertFalse(transfer.isOffered(AccountProfile.guest, account, guestHasLearningData = false))
        assertFalse(transfer.isOffered(account, account, guestHasLearningData = true))
        storage.file(ProfileStorage.Item.STORE, account.id).let {
            it.parentFile!!.mkdirs()
            it.writeText("account")
        }
        assertFalse(transfer.isOffered(AccountProfile.guest, account, guestHasLearningData = true))
    }

    @Test
    fun transferHappensOncePerDevice() = runBlocking {
        guestStore()
        transfer.transfer(account)
        assertEquals("guest", storage.file(ProfileStorage.Item.STORE, account.id).readText())
        assertTrue(settings.isGuestTransferred())

        val second = AccountProfile.google(subject = "t", email = null, name = null)
        guestStore()
        assertFalse(transfer.isOffered(AccountProfile.guest, second, guestHasLearningData = true))
        assertThrows(
            ProfileStorageException.AlreadyTransferred::class.java,
        ) { runBlocking { transfer.transfer(second) } }
        assertEquals("guest", storage.file(ProfileStorage.Item.STORE, AccountProfile.GUEST_ID).readText())
        assertTrue(storage.isEmpty(second.id))
    }

    @Test
    fun transferIntoAccountWithDataIsRefusedAndNotRecorded() = runBlocking {
        guestStore()
        storage.file(ProfileStorage.Item.STORE, account.id).let {
            it.parentFile!!.mkdirs()
            it.writeText("account")
        }
        assertThrows(ProfileStorageException.TargetNotEmpty::class.java) { runBlocking { transfer.transfer(account) } }
        assertFalse(settings.isGuestTransferred())
        assertEquals("guest", storage.file(ProfileStorage.Item.STORE, AccountProfile.GUEST_ID).readText())
    }
}
