package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
}
