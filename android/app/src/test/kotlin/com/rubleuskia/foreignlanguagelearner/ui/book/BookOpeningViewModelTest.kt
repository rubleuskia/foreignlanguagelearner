package com.rubleuskia.foreignlanguagelearner.ui.book

import androidx.lifecycle.SavedStateHandle
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.util.UUID

/** R3-AND1-04: a book read without sound never became the one to continue. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BookOpeningViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun book(title: String, playedAt: Instant? = null) = LearningItemEntity(
        id = UUID.randomUUID(),
        title = title,
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 0.0,
        lastPlayedAt = playedAt,
    )

    @Test
    fun openingABookWithoutAudioMakesItTheOneToContinue() = runBlocking {
        val profile = MemoryProfile(folder.root)
        val profiles = profile.open()
        val played = book("Played", playedAt = Instant.now().minusSeconds(60))
        val silent = book("Silent")
        profile.database().learningItems().upsert(played)
        profile.database().learningItems().upsert(silent)
        val repository = profile.libraryRepository()
        val recent = profile.database().learningItems().observeAll().map(repository::continueReadingItem)
        assertEquals("Played", recent.first()?.title)
        BookOpeningViewModel(
            SavedStateHandle(mapOf(Route.READER_ITEM_ID to silent.id.toString())),
            ProfileServices(profiles),
        )
        withTimeout(TIMEOUT_MILLIS) { recent.first { it?.title == "Silent" } }
        profiles.close()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
