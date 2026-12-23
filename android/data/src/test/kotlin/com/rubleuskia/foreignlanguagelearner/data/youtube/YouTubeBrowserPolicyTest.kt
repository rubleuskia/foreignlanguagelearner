package com.rubleuskia.foreignlanguagelearner.data.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeBrowserPolicyTest {
    @Test fun onlyYouTubeAndTheConsentPageAreAllowedOverHttps() {
        val accepted = listOf(
            "https://m.youtube.com/watch?v=jNQXAC9IVRw",
            "https://www.youtube.com/",
            "https://youtube.com/results?search_query=polish",
            "https://accounts.youtube.com/accounts/SetSID",
            "https://consent.google.com/m?continue=https://m.youtube.com/",
        )
        for (url in accepted) {
            assertTrue(url, YouTubeBrowserPolicy.allows(url))
        }
        val rejected = listOf(
            "http://m.youtube.com/",
            "https://youtube.com.evil.test/",
            "https://notyoutube.com/",
            "https://google.com/",
            "https://youtu.be/jNQXAC9IVRw",
            "intent://m.youtube.com/#Intent;scheme=https;end",
            "about:blank",
            "",
        )
        for (url in rejected) {
            assertFalse(url, YouTubeBrowserPolicy.allows(url))
        }
    }

    @Test fun theBrowserOpensTheMobileWatchPageOrTheHome() {
        assertEquals("https://m.youtube.com/watch?v=jNQXAC9IVRw", YouTubeBrowserPolicy.startURL("jNQXAC9IVRw"))
        assertEquals("https://m.youtube.com/", YouTubeBrowserPolicy.startURL(null))
    }
}
