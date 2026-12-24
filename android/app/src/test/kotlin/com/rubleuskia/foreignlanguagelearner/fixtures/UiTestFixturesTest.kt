package com.rubleuskia.foreignlanguagelearner.fixtures

import android.app.Application
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** A UI test starts from an empty profile, so it sees its fixture only. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UiTestFixturesTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** A phrase restored from a backup or left by a deleted book has no local book, so no book leads to it. */
    @Test
    fun aPhraseWithoutALocalBookDoesNotSurviveTheWipe() = runBlocking {
        val profile = MemoryProfile(folder.root)
        profile.database().dictionaryEntries().upsert(
            listOf(DictionaryEntryEntity(text = "Lis", sourceItemID = UUID.randomUUID(), sourceTitle = "Zamek i dom")),
        )

        UiTestFixtures.wipe(profile)

        assertEquals(emptyList<DictionaryEntryEntity>(), profile.database().dictionaryEntries().all())
    }

    /** The studied language filters the dictionary, so a language chosen earlier would hide the fixture's phrases. */
    @Test
    fun theSettingsOfTheProfileDoNotSurviveTheWipe() = runBlocking {
        val profile = MemoryProfile(folder.root)
        profile.settings().setNewBookLanguage("de")

        UiTestFixtures.wipe(profile)

        assertEquals("pl", profile.settings().newBookLanguage.first())
    }
}
