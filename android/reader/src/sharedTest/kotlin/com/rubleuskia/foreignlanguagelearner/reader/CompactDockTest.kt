package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** R2-AND2-04: beside the text of a phone on its side, every action of the dock can be reached and pressed. */
@RunWith(AndroidJUnit4::class)
class CompactDockTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun everyActionIsReachableInTheHeightOfAPhoneOnItsSide() {
        val pressed = mutableListOf<String>()
        val range = Utf16Range(0, WORD.length)
        val selection = ReaderTextSelection(
            WORD,
            range,
            0,
            null,
            ReaderSentenceTranslation("Dorośli są dziwni.", range, 0, null, LONG_TRANSLATION),
        )
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(WIDTH, HEIGHT).testTag("room")) {
                    ReaderSelectionDock(
                        selection = selection,
                        quickTranslation = QuickTranslation("взрослые люди, взрослое население, совершеннолетние"),
                        inDictionary = false,
                        canAdd = true,
                        audio = DockAudioState(isPlaying = false),
                        onAdd = { pressed += "add" },
                        onExplain = { pressed += "explain" },
                        onListen = { pressed += "listen" },
                        onSentence = { pressed += "sentence" },
                        onCopy = { pressed += "copy" },
                        onDownloadLanguages = {},
                        onClose = { pressed += "close" },
                        onAsk = { pressed += "ask" },
                        compact = true,
                    )
                }
            }
        }
        val actions = listOf("add", "explain", "listen", "sentence", "ask", "copy", "close")
        for (action in actions) {
            val button = compose.onNodeWithTag("reader.selection.$action").performScrollTo()
            val bounds = button.getBoundsInRoot()
            assertTrue("$action is inside the room: $bounds", bounds.top >= 0.dp && bounds.bottom <= HEIGHT)
            button.performClick()
        }
        assertEquals(actions, pressed)
    }

    private companion object {
        const val WORD = "dorośli"
        const val LONG_TRANSLATION = "Взрослые, решил он, право же, очень и очень странные люди, и каждый из них живёт " +
            "на своей маленькой планете."
        val WIDTH = 300.dp
        val HEIGHT = 230.dp
    }
}
