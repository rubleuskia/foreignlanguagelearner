package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentState
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/** The language chips of the cloud alignment on a narrow phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "ru-rRU-w320dp-h640dp")
class CloudAlignmentFilesSectionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val chosen = mutableListOf<String>()

    private fun assertEveryLanguageCanBeChosen() {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) {
                    FilesSection(CloudAlignmentState(), SourceLanguage.supportedCodes, {}, { chosen += it }, {}, {})
                }
            }
        }
        val width = compose.activity.window.decorView.width.toFloat()
        for (code in SourceLanguage.supportedCodes) {
            val chip = compose.onNodeWithTag("alignment.language.$code")
            chip.performScrollTo().assertIsDisplayed()
            val bounds = chip.fetchSemanticsNode().boundsInRoot
            assertTrue("$code is cut: $bounds of $width", bounds.width > 0 && bounds.right <= width)
            chip.performClick()
        }
        assertEquals(SourceLanguage.supportedCodes.toList(), chosen)
        compose.onNodeWithTag("alignment.language.pl").assertIsSelected()
    }

    @Test
    fun everyLanguageCanBeChosenOnANarrowPhone() = assertEveryLanguageCanBeChosen()

    @Test
    fun languagesAreNamedInTheLanguageOfTheInterfaceNotOfThePhone() {
        val phone = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            compose.setContent {
                ForeignLanguageLearnerTheme(darkTheme = false) {
                    Column { FilesSection(CloudAlignmentState(), listOf("pl"), {}, {}, {}, {}) }
                }
            }
            compose.onNodeWithText("Польский").assertExists()
        } finally {
            Locale.setDefault(phone)
        }
    }

    @Test
    fun everyLanguageCanBeChosenWithTheLargestFont() {
        RuntimeEnvironment.setFontScale(2f)
        assertEveryLanguageCanBeChosen()
    }
}
