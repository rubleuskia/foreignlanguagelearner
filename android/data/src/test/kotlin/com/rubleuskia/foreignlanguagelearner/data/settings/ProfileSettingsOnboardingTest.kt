package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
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

/** The `onboarding.*` keys of `OnboardingPreferences` and `GuidedTour.Stage` on iOS. */
class ProfileSettingsOnboardingTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun settings(): ProfileSettings =
        ProfileSettings(
            PreferenceDataStoreFactory.create(scope = scope) { File(temporary.root, "ProfileDefaults.preferences_pb") },
        )

    @Test
    fun tipsAreEnabledAndNothingIsCompletedByDefault() = runBlocking {
        val onboarding = settings().onboarding.first()
        assertTrue(onboarding.enabled)
        assertFalse(onboarding.skipped)
        assertEquals(0, onboarding.generation)
        assertTrue(onboarding.allowsTips)
        assertFalse(onboarding.isCompleted("onboarding.v1.reading"))
    }

    @Test
    fun completedTipsAndStagesAreStoredUnderTheIosKeys() = runBlocking {
        val settings = settings()
        settings.markOnboardingCompleted("onboarding.v1.reading")
        settings.markOnboardingCompleted("onboarding.tour.reader.v1")
        val onboarding = settings.onboarding.first()
        assertEquals(setOf("onboarding.v1.reading", "onboarding.tour.reader.v1"), onboarding.completed)
        assertEquals(true, settings.store.data.first()[booleanPreferencesKey("onboarding.v1.reading")])
        assertEquals(true, settings.store.data.first()[booleanPreferencesKey("onboarding.tour.reader.v1")])
    }

    @Test
    fun aForeignKeyIsRefused() = runBlocking {
        val settings = settings()
        val error = runCatching { settings.markOnboardingCompleted("reader.font-scale") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun skipHidesTipsAndResetForgetsProgressAndBumpsTheGeneration() = runBlocking {
        val settings = settings()
        settings.markOnboardingCompleted("onboarding.v1.dictionary")
        settings.markOnboardingCompleted("onboarding.tour.selection.v1")
        settings.setOnboardingSkipped(true)
        settings.setOnboardingEnabled(false)
        assertFalse(settings.onboarding.first().allowsTips)

        settings.resetOnboarding()
        val reset = settings.onboarding.first()
        assertEquals(emptySet<String>(), reset.completed)
        assertFalse(reset.skipped)
        assertEquals(1, reset.generation)
        // "Show tips" is a separate choice and survives the reset, as on iOS.
        assertFalse(reset.enabled)
        assertNull(settings.store.data.first()[booleanPreferencesKey("onboarding.v1.dictionary")])

        settings.resetOnboarding()
        assertEquals(2, settings.onboarding.first().generation)
    }
}
