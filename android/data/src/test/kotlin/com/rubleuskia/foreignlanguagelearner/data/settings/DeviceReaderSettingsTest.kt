package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** The `reader.*` keys are device-wide, as on iOS (`ProfileStorage.prefixes` leaves them out of the profile). */
class DeviceReaderSettingsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun readerSettingsLiveInTheDeviceStoreUnderTheIosKeys() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(temporary.root, "device.preferences_pb") }
        val settings = DeviceSettings(store)
        assertEquals(ReaderSettings(), settings.reader.first())
        settings.setReaderFontScale(1.3)
        settings.setReaderTextLayout(ReaderSettings.LAYOUT_VERTICAL)
        settings.setReaderShowsNewWords(false)
        settings.setParallelTextOnlyNewWords(false)
        settings.setParallelTextPrefetch(true)
        val reader = settings.reader.first()
        assertEquals(1.3, reader.fontScale, 0.0)
        assertEquals(ReaderSettings.LAYOUT_VERTICAL, reader.textLayout)
        assertEquals(false, reader.showsNewWords)
        assertEquals(false, reader.parallelTextOnlyNewWords)
        assertEquals(true, reader.parallelTextPrefetch)
        assertEquals(1.3, store.data.first()[DeviceSettings.READER_FONT_SCALE])
        assertEquals("reader.font-scale", DeviceSettings.READER_FONT_SCALE.name)
        assertEquals("reader.parallel-text.only-new-words", DeviceSettings.READER_PARALLEL_TEXT_ONLY_NEW_WORDS.name)
    }

    @Test
    fun theParallelTextModeKeyIsTheUpperCaseUuidAndOffRemovesIt() = runBlocking {
        val store = PreferenceDataStoreFactory.create(scope = scope) { File(temporary.root, "device.preferences_pb") }
        val settings = DeviceSettings(store)
        val itemID = UUID.fromString("0f4a2a2e-5c1b-4b4e-9f1e-0d2b7c1a9a01")
        val key = stringPreferencesKey("reader.parallel-text.0F4A2A2E-5C1B-4B4E-9F1E-0D2B7C1A9A01")
        assertEquals(ParallelTextMode.OFF, settings.parallelTextMode(itemID).first())
        settings.setParallelTextMode(itemID, ParallelTextMode.UNDER)
        assertEquals("under", store.data.first()[key])
        assertEquals(ParallelTextMode.UNDER, settings.parallelTextMode(itemID).first())
        settings.setParallelTextMode(itemID, ParallelTextMode.OFF)
        assertNull(store.data.first()[key])
        assertEquals(ParallelTextMode.OFF, settings.parallelTextMode(itemID).first())
    }
}
