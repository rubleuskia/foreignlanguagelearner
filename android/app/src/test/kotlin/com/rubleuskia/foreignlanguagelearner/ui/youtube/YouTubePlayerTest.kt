package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** R3-AND2-03, R3-PAR-05: a video that cannot be shown is announced in the language of the interface. */
@RunWith(RobolectricTestRunner::class)
class YouTubePlayerTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aMissingPartOfThePlayerMeansTheVideoDidNotLoad() {
        for ((url, fails) in listOf(
            "https://www.youtube.com/iframe_api" to true,
            "https://www.youtube.com/embed/$VIDEO?autoplay=1" to true,
            "https://www.youtube.com/s/player/abc/www-widgetapi.vflset/www-widgetapi.js" to true,
            "https://www.youtube.com/generate_204" to false,
            "https://i.ytimg.com/vi/$VIDEO/hqdefault.jpg" to false,
        )) {
            val playback = YouTubePlayback(0.0)
            PlayerClient(playback).onReceivedError(WebView(context), request(url), null)
            assertEquals(url, fails, playback.state.value.loadFailed)
        }
    }

    @Test
    fun playLoadsThePageAgainFromThePlaceOfTheVideo() {
        val player = YouTubePlayer(context, VIDEO, initialPosition = 45.5)
        val page = shadowOf(player.attach(context) as WebView)
        assertTrue(page.lastLoadDataWithBaseURL.data.contains("seekTo(45.500,true)"))
        val first = page.lastLoadDataWithBaseURL
        player.playback.loadFailed()
        player.playback.play()
        assertTrue(page.lastLoadDataWithBaseURL.data.contains("seekTo(45.500,true)"))
        assertNotSame(first, page.lastLoadDataWithBaseURL)
        assertFalse(player.playback.state.value.loadFailed)
        player.release()
    }

    @Test
    @Config(qualifiers = "ru")
    fun theReasonIsShownInTheLanguageOfTheInterface() {
        var state by mutableStateOf(YouTubePlayback.State(position = 0.0, loadFailed = true))
        var retried = false
        compose.setContent { Column { PlaybackHints(state, onRetry = { retried = true }) } }
        compose.onNodeWithText("Для видео нужен интернет. Субтитры можно читать и без него.").assertIsDisplayed()
        compose.onNodeWithText("Повторить").performClick()
        assertTrue(retried)
        state = YouTubePlayback.State(position = 0.0, errorCode = 150)
        compose.onNodeWithText("YouTube не может показать это видео здесь (150)", substring = true).assertIsDisplayed()
        state = YouTubePlayback.State(position = 0.0)
        compose.onNodeWithTag("youtube.player-error").assertDoesNotExist()
        compose.onNodeWithTag("youtube.retry").assertDoesNotExist()
    }

    private fun request(url: String) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)

        override fun isForMainFrame() = false

        override fun isRedirect() = false

        override fun hasGesture() = false

        override fun getMethod() = "GET"

        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    private companion object {
        const val VIDEO = "arj7oStGLkU"
    }
}
