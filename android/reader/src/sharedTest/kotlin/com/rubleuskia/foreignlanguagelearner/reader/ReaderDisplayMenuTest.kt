package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** R4-IOS2-01: on iOS every step of the playback built the menu anew and took it back to its top. */
@RunWith(AndroidJUnit4::class)
class ReaderDisplayMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theMenuStaysWhereItWasScrolledWhileTheAudioPlays() {
        var position by mutableIntStateOf(0)
        compose.setContent {
            Column {
                Text("$position")
                ReaderDisplayMenu(
                    fontScale = 1.0,
                    onFontScaleChange = {},
                    layout = ReaderTextLayout.PAGES,
                    onLayoutChange = {},
                    showsNewWords = true,
                    onShowsNewWordsChange = { position = 0 },
                    parallelText = ParallelTextOptions(
                        ParallelTextMode.OFF,
                        false,
                        false,
                        false,
                        allowsColumns = position < 0,
                    ),
                    parallelTextCallbacks = ParallelTextCallbacks({ position = 0 }, {}, {}, {}),
                )
            }
        }
        compose.onNodeWithTag("reader.options").performClick()
        compose.onNodeWithTag("reader.parallel-text.prefetch").performScrollTo().assertIsDisplayed()
        repeat(PLAYBACK_STEPS) {
            compose.runOnIdle { position += 1 }
            compose.onNodeWithTag("reader.parallel-text.prefetch").assertIsDisplayed()
        }
    }

    private companion object {
        const val PLAYBACK_STEPS = 5
    }
}
