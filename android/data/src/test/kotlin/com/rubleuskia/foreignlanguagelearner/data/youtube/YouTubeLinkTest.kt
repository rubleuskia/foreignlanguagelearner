package com.rubleuskia.foreignlanguagelearner.data.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeLinkTest {
    @Test fun onlyYouTubeVideoURLsAreAccepted() {
        val accepted = listOf(
            "https://youtu.be/jNQXAC9IVRw?t=2",
            "https://m.youtube.com/watch?v=jNQXAC9IVRw",
            "https://www.youtube.com/shorts/jNQXAC9IVRw",
            "https://www.youtube.com/embed/jNQXAC9IVRw",
            "  https://YouTube.com/watch?feature=share&v=jNQXAC9IVRw\n",
        )
        for (url in accepted) {
            assertEquals(url, "jNQXAC9IVRw", YouTubeLink.videoID(url))
        }
        val rejected = listOf(
            "https://youtube.com.evil.test/watch?v=jNQXAC9IVRw",
            "http://youtube.com/watch?v=jNQXAC9IVRw",
            "https://youtube.com/playlist?list=test",
            "https://youtube.com/watch?v=bad'ID",
            "https://youtube.com/watch?v=jNQXAC9IVRwX",
            "https://youtube.com/clip/jNQXAC9IVRw",
            "not a url at all",
            "https://",
        )
        for (url in rejected) {
            assertNull(url, YouTubeLink.videoID(url))
        }
    }

    @Test fun theWatchURLNamesTheVideo() {
        assertEquals("https://www.youtube.com/watch?v=jNQXAC9IVRw", YouTubeLink.watchURL("jNQXAC9IVRw"))
    }
}
