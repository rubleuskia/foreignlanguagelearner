package com.rubleuskia.foreignlanguagelearner.ui.youtube

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The ⋮ menu of a YouTube item offers what the iOS menu offers: updating the subtitles, nothing else. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class YouTubeResourceMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theMenuOffersOnlyUpdateSubtitles() {
        var updates = 0
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { YouTubeResourceMenu(onUpdateSubtitles = { updates += 1 }) }
        }
        compose.onNodeWithTag("youtube.actions").performClick()
        compose.onNodeWithTag("youtube.open-on-youtube").assertDoesNotExist()
        compose.onNodeWithTag("youtube.update-subtitles").assertExists().performClick()
        assertTrue(updates == 1)
    }
}
