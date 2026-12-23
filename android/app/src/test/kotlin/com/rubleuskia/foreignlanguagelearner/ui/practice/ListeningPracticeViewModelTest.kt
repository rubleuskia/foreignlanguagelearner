package com.rubleuskia.foreignlanguagelearner.ui.practice

import com.rubleuskia.foreignlanguagelearner.core.learning.ListeningMisses
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

/** Listening practice over an in-memory profile: cards, offline options, misses and the summary. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ListeningPracticeViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var services: PracticeTestServices
    private lateinit var audio: RecordingPracticeAudio

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        services = PracticeTestServices(folder.root, now = { Instant.parse("2026-10-28T12:00:00Z") })
        audio = RecordingPracticeAudio()
    }

    @After
    fun tearDown() {
        services.close()
        Dispatchers.resetMain()
    }

    private suspend fun ListeningPracticeViewModel.await(predicate: (ListeningUiState) -> Boolean) =
        withTimeout(TIMEOUT_MILLIS) { state.first(predicate) }

    @Test
    fun aRoundPlaysChoosesRecordsMissesAndFinishes() = runBlocking {
        services.insert(
            services.phrase("jeden", "один"),
            services.phrase("dwa", "два"),
            services.phrase("trzy", "три"),
            services.phrase("cztery", "четыре"),
        )
        val viewModel = ListeningPracticeViewModel(services, audio)
        val ready = viewModel.await { it.options.isNotEmpty() }
        assertEquals(4, ready.cards.size)
        assertEquals(4, ready.options.size)
        assertNull(ready.selected)

        viewModel.play()
        assertEquals(1, audio.played.size)
        assertEquals(ready.card!!.audio.identity, viewModel.await { it.playback.isPlaying }.playback.opened)

        val wrong = ready.options.first { it != ready.correct }
        viewModel.choose(wrong)
        val chosen = viewModel.await { it.selected != null }
        assertEquals(false, chosen.answeredRight)
        assertEquals(0, chosen.rightCount)
        withTimeout(TIMEOUT_MILLIS) {
            while (ListeningMisses.ids(PreferenceSnapshot.of(services.settings.store)).isEmpty()) delay(POLL_MILLIS)
        }
        assertEquals(setOf(ready.card!!.entryID), ListeningMisses.ids(PreferenceSnapshot.of(services.settings.store)))

        viewModel.advance()
        assertEquals(1, audio.closed)
        var state = viewModel.await { it.index == 1 && it.options.isNotEmpty() }
        while (!state.isFinished) {
            viewModel.choose(state.correct!!)
            viewModel.await { it.selected != null }
            viewModel.advance()
            state = viewModel.await { it.isFinished || (it.selected == null && it.options.isNotEmpty()) }
        }
        assertEquals(3, state.rightCount)
        assertFalse(state.isEmpty)
    }

    @Test
    fun tooFewPhrasesLeaveTheOptionsUnavailableAndNoAudioMeansNoCards() = runBlocking {
        services.insert(services.phrase("jeden", "один"), services.phrase("dwa", "два", audio = false))
        val viewModel = ListeningPracticeViewModel(services, audio)
        val state = viewModel.await { it.unavailable }
        assertEquals(1, state.cards.size)
        assertTrue(state.options.isEmpty())
        viewModel.advance()
        assertTrue(viewModel.await { it.isFinished }.isFinished)

        val blank = PracticeTestServices(folder.newFolder(), { Instant.EPOCH })
        val empty = ListeningPracticeViewModel(blank, audio)
        assertTrue(empty.await { it.prepared }.isEmpty)
        blank.close()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
        const val POLL_MILLIS = 20L
    }
}
