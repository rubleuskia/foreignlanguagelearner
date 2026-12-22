package com.rubleuskia.foreignlanguagelearner.playback.phrase

import androidx.media3.common.util.UnstableApi
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.playback.FakePlayer
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackTestHarness
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class PhraseAudioPlayerTest {
    private val harness = PlaybackTestHarness()
    private val player = FakePlayer()
    private val phrase = PhraseAudioPlayer(harness.controller(player))
    private val itemID = UUID.randomUUID()

    private fun source(range: ClosedFloatingPointRange<Double>, trackID: String = "t1") = PhraseAudioSource(
        identity = PhraseAudioSource.Identity(itemID, trackID, "/library/$itemID/01.mp3", range),
        itemTitle = "Mały Książę · Chapter 1",
    )

    @After
    fun tearDown() {
        phrase.release()
        harness.settle()
    }

    @Test
    fun playOpensTheClipAtItsStartAndTheSameSourceToggles() {
        val clip = source(4.5..6.25)
        phrase.play(clip, title = "książę")
        harness.settle()
        assertEquals(clip.identity, phrase.openedIdentity.value)
        assertEquals(4500L, player.seekRequests.last())
        assertEquals("książę", phrase.playback.mediaTitle)
        assertEquals("Phrase audio", phrase.playback.mediaSubtitle)
        assertEquals(4.5..6.25, phrase.state.value.range)
        assertTrue(phrase.playback.wantsToPlay)
        player.finishSeek()
        harness.settle()
        harness.session.complete()
        harness.settle()
        assertTrue(player.playWhenReady)

        phrase.play(clip)
        harness.settle()
        assertFalse(phrase.isPlaying)
        assertFalse(player.playWhenReady)
        assertEquals(clip.identity, phrase.openedIdentity.value)

        val other = source(7.0..8.0)
        phrase.play(other)
        harness.settle()
        assertEquals(other.identity, phrase.openedIdentity.value)
        assertEquals(7000L, player.seekRequests.last())
        assertTrue(phrase.playback.wantsToPlay)

        phrase.close()
        harness.settle()
        assertNull(phrase.openedIdentity.value)
        assertFalse(phrase.playback.hasItem)
    }
}
