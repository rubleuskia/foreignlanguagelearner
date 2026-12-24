package com.rubleuskia.foreignlanguagelearner.ui.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The native half of the player bridge: what the samples of the page do to the published state. */
class YouTubePlaybackTest {
    @Test fun playbackKeepsSavedPositionUntilPlayerReportsProgress() {
        val playback = YouTubePlayback(initialPosition = 123.5)
        assertEquals(123.5, playback.state.value.position, 0.0)
        assertFalse(playback.state.value.hasReceivedPosition)
        assertEquals(0.0, YouTubePlayback(initialPosition = Double.NaN).state.value.position, 0.0)
        assertEquals(0.0, YouTubePlayback(initialPosition = -4.0).state.value.position, 0.0)
        playback.receive("""{"playing":false}""")
        assertEquals(123.5, playback.state.value.position, 0.0)
        assertFalse(playback.state.value.hasReceivedPosition)
        playback.receive("""{"playing":true,"time":46}""")
        assertEquals(46.0, playback.state.value.position, 0.0)
        assertTrue(playback.state.value.hasReceivedPosition)
        assertTrue(playback.state.value.isPlaying)
    }

    @Test fun blockedAutoplayClearsWhenTheVideoPlaysAndErrorsAreReported() {
        val playback = YouTubePlayback()
        playback.receive("""{"autoplayBlocked":true}""")
        assertTrue(playback.state.value.autoplayBlocked)
        playback.receive("""{"playing":false}""")
        assertTrue(playback.state.value.autoplayBlocked)
        playback.receive("""{"playing":true,"time":1.5}""")
        assertFalse(playback.state.value.autoplayBlocked)
        playback.receive("""{"error":150}""")
        assertEquals(150, playback.state.value.errorCode)
    }

    @Test fun malformedAndNegativeSamplesAreIgnored() {
        val playback = YouTubePlayback(initialPosition = 10.0)
        playback.receive("not json")
        playback.receive("""{"time":-1}""")
        playback.receive("""{"time":"soon"}""")
        assertEquals(10.0, playback.state.value.position, 0.0)
        assertFalse(playback.state.value.hasReceivedPosition)
    }

    @Test fun commandsReachThePageWhileAViewIsAttached() {
        val playback = YouTubePlayback()
        playback.pause()
        val page = RecordingPage()
        val scripts = page.scripts
        playback.page = page
        playback.play()
        playback.pause()
        playback.seekBy(-10)
        assertEquals(listOf("player?.playVideo()", "player?.pauseVideo()"), scripts.take(2))
        assertNotNull(scripts[2].takeIf { "(-10)" in it && "seekTo" in it })
    }

    /** R3-AND2-03: a player that did not load is loaded again by "Play", from the same place. */
    @Test fun playLoadsAPlayerThatFailedToLoad() {
        val playback = YouTubePlayback(initialPosition = 45.5)
        val page = RecordingPage()
        playback.page = page
        playback.loadFailed()
        assertTrue(playback.state.value.loadFailed)
        playback.play()
        assertFalse(playback.state.value.loadFailed)
        assertEquals(listOf(45.5), page.loads)
        assertTrue(page.scripts.isEmpty())
        playback.receive("""{"playing":true,"time":46}""")
        playback.loadFailed()
        assertFalse("A video that plays goes on", playback.state.value.loadFailed)
        playback.play()
        assertEquals(1, page.loads.size)
    }

    private class RecordingPage : YouTubePlayback.Page {
        val scripts = mutableListOf<String>()
        val loads = mutableListOf<Double>()

        override fun evaluate(script: String) {
            scripts += script
        }

        override fun load(start: Double) {
            loads += start
        }
    }
}
