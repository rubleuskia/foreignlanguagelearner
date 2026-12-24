package com.rubleuskia.foreignlanguagelearner.ui.builtin

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AuthorInfoTest {
    @get:Rule val compose = createComposeRule()

    @Test
    @Config(qualifiers = "ru")
    fun theBiographyIsInTheLanguageOfTheInterfaceNotOfThePhone() {
        val phone = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val biographies = mapOf("en" to "A Polish novelist.", "ru" to "Польский писатель.")
            val book = LibraryBook("lalka", "Lalka", "pl", 1, "a", authorInfo = biographies)
            compose.setContent { ForeignLanguageLearnerTheme { AuthorInfo(book) } }
            compose.onNodeWithText("Об авторе").performClick()
            compose.onNodeWithText("Польский писатель.").assertExists()
        } finally {
            Locale.setDefault(phone)
        }
    }

    /** R4-PAR-05 */
    @Test
    @Config(qualifiers = "ru")
    fun aScreenReaderHearsWhetherTheAuthorIsOpen() {
        val book = LibraryBook("lalka", "Lalka", "pl", 1, "a", authorInfo = mapOf("ru" to "Польский писатель."))
        compose.setContent { ForeignLanguageLearnerTheme { AuthorInfo(book) } }
        compose.onNodeWithText("Об авторе").assert(hasStateDescription("Свёрнуто")).performClick()
        compose.onNodeWithText("Об авторе").assert(hasStateDescription("Развёрнуто"))
    }
}
