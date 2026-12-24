package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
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

        settings.setActiveProfile(AccountProfile.guest)
        assertNull(settings.activeProfile.first())
        assertNull(store.data.first()[DeviceSettings.ACTIVE_PROFILE])

        store.edit { it[DeviceSettings.ACTIVE_PROFILE] = "not json" }
        assertNull(settings.activeProfile.first())
    }

    @Test
    fun cloudAnalysisIsOffByDefaultAndKeepsTheIosKey() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(temporary.root, "device.preferences_pb") }
        val settings = DeviceSettings(store)
        assertFalse(settings.isCloudAnalysisEnabled.first())
        settings.setCloudAnalysisEnabled(true)
        assertTrue(settings.isCloudAnalysisEnabled.first())
        assertEquals("contextAnalysis.cloudEnabled", DeviceSettings.CLOUD_ANALYSIS_ENABLED.name)
    }
}
