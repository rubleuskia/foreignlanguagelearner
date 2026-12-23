package com.rubleuskia.foreignlanguagelearner.data.learning

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningCooldown
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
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

/** Cooldown hours under the iOS keys, and the parsing of the settings drafts. */
class PracticeSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings = ProfileSettings(
        PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "ProfileDefaults.preferences_pb") },
    )

    @After
    fun close() = scope.cancel()

    @Test
    fun defaultsComeFromTheCoreAndSavesLandUnderTheSettingKeys() = runBlocking {
        val practice = PracticeSettings(settings)
        assertEquals(listOf(24.0, 72.0, 96.0), practice.currentCooldownHours())
        practice.saveCooldownHours(listOf(0.0, 12.5, 200.0))
        assertEquals(listOf(0.0, 12.5, 200.0), practice.cooldownHours.first())
        val preferences = PreferenceSnapshot.of(settings.store)
        assertEquals(12.5, LearningCooldown.hours(2, preferences), 0.0)
        assertEquals(0.0, LearningCooldown.hours(1, preferences), 0.0)
    }

    @Test
    fun draftsParseWithACommaAndRejectNegativeOrMissingValues() {
        assertEquals(listOf(24.0, 1.5, 0.0), PracticeSettings.parseCooldowns(listOf("24", "1,5", " 0 ")))
        assertNull(PracticeSettings.parseCooldowns(listOf("24", "-1", "0")))
        assertNull(PracticeSettings.parseCooldowns(listOf("24", "", "0")))
        assertNull(PracticeSettings.parseCooldowns(listOf("24", "1")))
        assertNull(PracticeSettings.parseCooldowns(listOf("24", "abc", "0")))
    }

    @Test
    fun theSwipeHintCountsItsShowings() = runBlocking {
        val practice = PracticeSettings(settings)
        assertEquals(0, practice.swipeHintShownCount.first())
        repeat(2) { practice.recordSwipeHintShown() }
        assertEquals(2, practice.swipeHintShownCount.first())
    }
}
