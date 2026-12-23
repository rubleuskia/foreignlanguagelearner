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
        assertEquals(
            "YouTube cannot play this video here (150). It may be unavailable or embedding may be disabled.",
            playback.state.value.error,
        )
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
        val scripts = mutableListOf<String>()
        playback.pause()
        playback.evaluate = { scripts += it }
        playback.play()
        playback.pause()
        playback.seekBy(-10)
        assertEquals(listOf("player?.playVideo()", "player?.pauseVideo()"), scripts.take(2))
        assertNotNull(scripts[2].takeIf { "(-10)" in it && "seekTo" in it })
    }
}
