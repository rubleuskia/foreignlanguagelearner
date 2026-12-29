package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeviceSettingsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun interfaceLanguageDefaultsToRussianAndRejectsUnknownValues() = runBlocking {
        val file = File(temporary.root, "device.preferences_pb")
        val settings = DeviceSettings(PreferenceDataStoreFactory.create(scope = scope) { file })
        assertEquals("ru", settings.interfaceLanguage.first())
        settings.setInterfaceLanguage("pl")
        assertEquals("pl", settings.interfaceLanguage.first())
        settings.setInterfaceLanguage("de")
        assertEquals("ru", settings.interfaceLanguage.first())
        assertEquals("en", InterfaceLanguage.resolved("en"))
        assertEquals("ru", InterfaceLanguage.resolved(null))
    }

    @Test
    fun interfaceLanguageFollowsTheDeviceUntilOneIsChosen() = runBlocking {
        val file = File(temporary.root, "device.preferences_pb")
        val store = PreferenceDataStoreFactory.create(scope = scope) { file }
        val settings = DeviceSettings(store) { listOf("de-DE", "pl-PL", "en-US") }
        assertEquals("pl", settings.interfaceLanguage.first())
        settings.setInterfaceLanguage("en")
        assertEquals("en", settings.interfaceLanguage.first())
        assertEquals("ru", InterfaceLanguage.resolved(null, listOf("de-DE")))
    }

    @Test
    fun activeProfileIsStoredAsTheIosJsonAndTheGuestClearsIt() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(temporary.root, "device.preferences_pb") }
        val settings = DeviceSettings(store)
        assertNull(settings.activeProfile.first())

        val account = AccountProfile.google(subject = "107", email = "a@example.com", name = "A")
        settings.setActiveProfile(account)
        assertEquals(account, settings.activeProfile.first())
        assertEquals(
            """{"id":"${account.id}","provider":"google","email":"a@example.com","name":"A"}""",
            store.data.first()[DeviceSettings.ACTIVE_PROFILE],
        )

        // An Apple account is kept the same way; Apple may give neither a name nor an e-mail.
        val apple = AccountProfile.account(SignInProvider.APPLE, subject = "001", email = null, name = null)
        settings.setActiveProfile(apple)
        assertEquals(apple, settings.activeProfile.first())
        assertEquals("""{"id":"${apple.id}","provider":"apple"}""", store.data.first()[DeviceSettings.ACTIVE_PROFILE])

        settings.setActiveProfile(AccountProfile.guest)
        assertNull(settings.activeProfile.first())
        assertNull(store.data.first()[DeviceSettings.ACTIVE_PROFILE])

        store.edit { it[DeviceSettings.ACTIVE_PROFILE] = "not json" }
        assertNull(settings.activeProfile.first())
    }

    @Test
    fun everyProfileHasItsOwnConsentToCloudAnalysis() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(temporary.root, "device.preferences_pb") }
        val settings = DeviceSettings(store)
        assertFalse(settings.isCloudAnalysisEnabled.first())
        val anna = AccountProfile.google(subject = "1", email = null, name = null)
        val boris = AccountProfile.google(subject = "2", email = null, name = null)

        settings.setActiveProfile(anna)
        settings.setCloudAnalysisEnabled(true)
        assertTrue(settings.isCloudAnalysisEnabled.first())
        settings.setActiveProfile(boris)
        assertFalse("the next account starts without consent", settings.isCloudAnalysisEnabled.first())
        settings.setActiveProfile(null)
        assertFalse(settings.isCloudAnalysisEnabled.first())
        settings.setActiveProfile(anna)
        assertTrue("a returning learner is not asked again", settings.isCloudAnalysisEnabled.first())

        settings.removeActiveProfile(anna.id)
        settings.setActiveProfile(anna)
        assertFalse(settings.isCloudAnalysisEnabled.first())
    }

    @Test
    fun filesOfARemovedProfileAreDueUntilTheyAreDeletedOrTheProfileReturns() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(temporary.root, "device.preferences_pb") }
        val settings = DeviceSettings(store)
        val anna = AccountProfile.google(subject = "1", email = null, name = null)
        val boris = AccountProfile.google(subject = "2", email = null, name = null)
        settings.setActiveProfile(anna)
        settings.removeActiveProfile(anna.id)
        assertNull(settings.activeProfile.first())
        settings.setActiveProfile(boris)
        settings.removeActiveProfile(boris.id)
        assertEquals(setOf(anna.id, boris.id), settings.profilesWithFilesToDelete())

        settings.markFilesDeleted(boris.id)
        assertEquals(setOf(anna.id), settings.profilesWithFilesToDelete())
        settings.setActiveProfile(anna)
        assertEquals(emptySet<String>(), settings.profilesWithFilesToDelete())
    }

    @Test
    fun theGuestsConsentEndsWithTheTransferToAnAccount() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(temporary.root, "device.preferences_pb") }
        val settings = DeviceSettings(store)
        settings.setCloudAnalysisEnabled(true)
        settings.markGuestTransferred()
        assertFalse(settings.isCloudAnalysisEnabled.first())
        settings.setActiveProfile(AccountProfile.google(subject = "1", email = null, name = null))
        assertFalse(settings.isCloudAnalysisEnabled.first())
    }
}
