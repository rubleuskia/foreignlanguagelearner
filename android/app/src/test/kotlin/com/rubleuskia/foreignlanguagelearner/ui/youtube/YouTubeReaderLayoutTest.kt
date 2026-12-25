package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** R2-AND2-04 in the YouTube reader: the video leaves the text and the selection dock a usable height. */
@RunWith(RobolectricTestRunner::class)
class YouTubeReaderLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun onAPhoneOnItsSideTheTextKeepsTheWholeHeight() {
        show()
        val text = compose.onNodeWithTag("text").getUnclippedBoundsInRoot()
        assertTrue("the text is ${text.height} high", text.height >= DOCK_HEIGHT)
        assertTrue("the text is ${text.width} wide", text.width >= DOCK_WIDTH)
        val video = compose.onNodeWithTag("video").getUnclippedBoundsInRoot()
        assertTrue("the video is ${video.height} high", video.height >= SMALLEST_PLAYER)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port")
    fun uprightTheTextIsUnderTheVideo() {
        show()
        val video = compose.onNodeWithTag("video").getUnclippedBoundsInRoot()
        val text = compose.onNodeWithTag("text").getUnclippedBoundsInRoot()
        assertTrue("$text is under $video", text.top >= video.bottom && text.height >= DOCK_HEIGHT)
    }

    /** R2-AND2-05: a text that follows the video again after a rotation drops the selection. */
    @Test
    fun aRotationKeepsTheSavedStateOfTheText() {
        val restoration = StateRestorationTester(compose)
        var height by mutableStateOf(UPRIGHT)
        var following = true
        var stopFollowing = {}
        restoration.setContent {
            val turned = Configuration(LocalConfiguration.current).apply { screenHeightDp = height }
            CompositionLocalProvider(LocalConfiguration provides turned) {
                YouTubeReaderLayout(video = {}, controls = {}, text = {
                    var follows by rememberSaveable { mutableStateOf(true) }
                    following = follows
                    stopFollowing = { follows = false }
                })
            }
        }
        compose.runOnIdle { stopFollowing() }
        compose.runOnIdle { assertFalse(following) }
        height = ON_ITS_SIDE
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertFalse("the text follows the video again", following) }
    }

    /** R4-IOS2-04: on a phone on its side iOS cut the message off; here the video gives way to it. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "ru-w800dp-h300dp-land", fontScale = 1.5f)
    fun onAPhoneOnItsSideTheOfflineMessageIsWhole() {
        compose.setContent {
            YouTubeReaderLayout(
                video = { Box(Modifier.testTag("video")) },
                controls = {
                    PlaybackHints(YouTubePlayback.State(position = 0.0, loadFailed = true), onRetry = {})
                    Box(Modifier.fillMaxWidth().height(CONTROLS).testTag("bar"))
                },
                text = { Box(Modifier.testTag("text")) },
            )
        }
        val layouts = mutableListOf<TextLayoutResult>()
        val message = compose.onNodeWithTag("youtube.unreachable").assertIsDisplayed()
        message.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        assertFalse("the message is cut", layouts.single().hasVisualOverflow)
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        for (tag in listOf("youtube.unreachable", "youtube.retry", "bar")) {
            val bounds = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag at $bounds", bounds.top >= screen.top && bounds.bottom <= screen.bottom)
        }
    }

    private fun show() = compose.setContent {
        YouTubeReaderLayout(
            video = { Box(Modifier.testTag("video")) },
            controls = { Box(Modifier.height(CONTROLS)) },
            text = { Box(Modifier.testTag("text")) },
        )
    }

    private companion object {
        const val UPRIGHT = 891
        const val ON_ITS_SIDE = 411
        val CONTROLS = 48.dp
        val DOCK_HEIGHT = 230.dp
        val DOCK_WIDTH = 300.dp

        /** The smallest player the YouTube iframe API allows. */
        val SMALLEST_PLAYER = 200.dp
    }
}
