package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The dock without a quick translation says why, and on a tablet its text stands in the middle. */
@RunWith(AndroidJUnit4::class)
class MissingTranslationDockTest {
    @get:Rule
    val compose = createComposeRule()

    private val translation = mutableStateOf(QuickTranslation())
    private var downloads = 0

    private fun show(smallestWidth: Int) = compose.setContent {
        val configuration = android.content.res.Configuration(LocalConfiguration.current)
        configuration.smallestScreenWidthDp = smallestWidth
        CompositionLocalProvider(LocalConfiguration provides configuration) {
            MaterialTheme {
                Box(Modifier.width(WIDTH).testTag("room")) {
                    ReaderSelectionDock(
                        selection = ReaderTextSelection(WORD, Utf16Range(0, WORD.length), 0, null),
                        quickTranslation = translation.value,
                        inDictionary = false,
                        canAdd = true,
                        audio = null,
                        onAdd = {},
                        onExplain = {},
                        onListen = {},
                        onSentence = {},
                        onCopy = {},
                        onClose = {},
                        onDownloadLanguages = { downloads += 1 },
                    )
                }
            }
        }
    }

    @Test
    fun theReasonIsNamedAndTheLanguagesCanBeDownloaded() {
        show(smallestWidth = PHONE)
        compose.onAllNodesWithTag("reader.selection.no-translation").assertCountEquals(0)
        for ((missing, buttons) in listOf(
            MissingTranslation.LANGUAGES to 1,
            MissingTranslation.DOWNLOADING to 0,
            MissingTranslation.DOWNLOAD_FAILED to 1,
            MissingTranslation.UNAVAILABLE to 0,
        )) {
            translation.value = QuickTranslation(missing = missing)
            compose.waitForIdle()
            compose.onNodeWithTag("reader.selection.no-translation").assertExists()
            compose.onAllNodesWithTag("reader.selection.download-languages").assertCountEquals(buttons)
            if (buttons > 0) compose.onNodeWithTag("reader.selection.download-languages").performClick()
        }
        assertEquals(2, downloads)
        translation.value = QuickTranslation("кот")
        compose.waitForIdle()
        compose.onNodeWithTag("reader.selection.translation").assertExists()
        compose.onAllNodesWithTag("reader.selection.no-translation").assertCountEquals(0)
    }

    @Test
    fun aTabletShowsTheTextInTheMiddle() {
        translation.value = QuickTranslation("кот")
        show(smallestWidth = TABLET)
        // The screen of the test may be narrower than the room asked for: the middle is that of the room it got.
        val room = compose.onNodeWithTag("room").getBoundsInRoot()
        val center = (room.left + room.right) / 2
        for (tag in listOf("reader.selection.text", "reader.selection.translation")) {
            val bounds = compose.onNodeWithTag(tag).getBoundsInRoot()
            val middle = (bounds.left + bounds.right) / 2
            assertTrue("$tag: $bounds in $room", middle in center - 1.dp..center + 1.dp)
        }
    }

    private companion object {
        val WIDTH = 500.dp
        const val WORD = "kot"
        const val PHONE = 360
        const val TABLET = 600
    }
}
