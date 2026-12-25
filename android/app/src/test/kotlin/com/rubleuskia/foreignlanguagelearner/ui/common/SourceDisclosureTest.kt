package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.material3.Text
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SourceDisclosureTest {
    @get:Rule val compose = createComposeRule()

    /** R4-PAR-05 */
    @Test
    @Config(qualifiers = "ru")
    fun aScreenReaderHearsWhetherTheSourceIsOpen() {
        compose.setContent { ForeignLanguageLearnerTheme { SourceDisclosure { Text("Wolne Lektury") } } }
        compose.onNodeWithText("Wolne Lektury").assertDoesNotExist()

        compose.onNodeWithText("Источник и лицензия").assert(hasStateDescription("Свёрнуто")).performClick()
        compose.onNodeWithText("Wolne Lektury").assertExists()

        compose.onNodeWithText("Источник и лицензия").assert(hasStateDescription("Развёрнуто")).performClick()
        compose.onNodeWithText("Wolne Lektury").assertDoesNotExist()
    }
}
