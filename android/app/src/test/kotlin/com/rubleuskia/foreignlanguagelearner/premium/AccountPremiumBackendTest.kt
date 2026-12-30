package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Application
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.account.AccountConfig
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.MemoryAccountCredentialStore
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Whose answers the backend gives: the open profile's account, and only while the cloud session is that account's. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AccountPremiumBackendTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val config = AccountConfig.default

    private fun credentials(subject: String) = AccountCredentials(
        clientID = config.clientID,
        apiURL = config.apiUrl.toString(),
        provider = SignInProvider.GOOGLE,
        subject = subject,
        email = null,
        name = null,
        isOperator = false,
        accessToken = "access",
        refreshToken = "refresh",
        expiresAt = Long.MAX_VALUE,
    )

    @Test
    fun theSessionOfAnotherAccountIsNotTheOpenAccount() = runBlocking {
        val store = MemoryAccountCredentialStore(credentials("1"))
        val session = AccountSession(config, store)
        val profiles = MemoryProfile(folder.newFolder("guest")).open(MemoryProfile(folder.newFolder("account")))
        val client = CloudAlignmentClient(session, downloads = BookDownloadService(temporaryDirectory = folder.root))
        val backend = AccountPremiumBackend(profiles, session, client)
        try {
            // The transfer question is up: the session is the account's already, the guest's profile is still open.
            assertNull(backend.account())

            val account = AccountProfile.google("1", email = null, name = null)
            profiles.open(account)
            assertEquals(account.id, backend.account())

            // "Switch Google account": the new session arrives before the profile changes.
            store.save(credentials("2"))
            assertNull(backend.account())
            store.save(null)
            assertNull(backend.account())
        } finally {
            profiles.close()
        }
    }
}
