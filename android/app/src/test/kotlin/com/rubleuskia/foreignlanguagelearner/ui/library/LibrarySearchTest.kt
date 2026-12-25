package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.library.LibraryStartup
import com.rubleuskia.foreignlanguagelearner.ui.common.KEYBOARD_HEIGHT
import com.rubleuskia.foreignlanguagelearner.ui.common.OpenKeyboard
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** The shelf knew nothing of the keyboard: the last books found stayed under it however far one scrolled. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w411dp-h891dp")
class LibrarySearchTest {
    @get:Rule(order = 0)
    val folder = TemporaryFolder()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theLastBookScrollsAboveTheKeyboard() {
        val profiles = MemoryProfile(folder.root).open()
        val viewModel = LibraryViewModel(ProfileServices(profiles), LibraryStartup(profiles))
        val books = (1..BOOKS).map {
            LearningItemEntity(
                id = UUID.randomUUID(),
                title = "Lalka $it",
                mediaKind = "text",
                mediaFilename = "",
                transcriptFilename = "text.txt",
                duration = 0.0,
                sourceLanguageCode = "pl",
            )
        }
        val state = LibraryUiState(loaded = true, items = books, search = "lalka")
        compose.setContent {
            OpenKeyboard {
                ForeignLanguageLearnerTheme(darkTheme = false) {
                    LibraryShelf(state, viewModel, {}, {}, { _, _ -> }, {})
                }
            }
        }
        val shelf = compose.onNodeWithTag("library.shelf")
        shelf.performTouchInput { repeat(BOOKS) { swipeUp() } }
        val last = compose.onNodeWithTag("library.book.${books.last().id}").getUnclippedBoundsInRoot().bottom
        val keyboard = shelf.getUnclippedBoundsInRoot().bottom - KEYBOARD_HEIGHT
        assertTrue("The last book ends at $last, the keyboard begins at $keyboard", last <= keyboard)
        profiles.close()
    }

    private companion object {
        const val BOOKS = 20
    }
}
