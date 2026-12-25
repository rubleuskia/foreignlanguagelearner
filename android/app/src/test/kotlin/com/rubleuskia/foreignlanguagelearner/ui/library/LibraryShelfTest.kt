package com.rubleuskia.foreignlanguagelearner.ui.library

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyState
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
import java.io.File
import java.util.UUID
import kotlin.math.abs

/** The shelf pieces that do not need the view model: the filter chips, a book row, the metadata line. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "pl-rPL-w411dp-h891dp-xxhdpi")
class LibraryShelfTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun book(title: String, youtube: String? = null) = LearningItemEntity(
        id = UUID.randomUUID(),
        title = title,
        mediaKind = if (youtube != null) "video" else "text",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = if (youtube != null) 300.0 else 0.0,
        sourceLanguageCode = "pl",
        youtubeVideoID = youtube,
    )

    @Test
    fun thePolishAllBooksChipStaysOnOneLine() {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { LibraryFilterRow(LibraryFilter.ALL, onSelect = {}) }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText("Wszystkie książki", useUnmergedTree = true).fetchSemanticsNode()
        checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(layouts)
        assertEquals(1, layouts.single().lineCount)
    }

    /** R4-IOS1-08: at the largest font the labels used to lose their ends ("Прочитан"). */
    @Test
    @Config(qualifiers = "ru-rRU-w411dp-h891dp-xxhdpi")
    fun theRussianFiltersKeepTheirWholeLabelsAtTheLargestFont() =
        filtersAreWhole("Все книги", "В процессе", "Прочитано")

    @Test
    fun thePolishFiltersKeepTheirWholeLabelsAtTheLargestFont() =
        filtersAreWhole("Wszystkie książki", "W toku", "Przeczytane")

    private fun filtersAreWhole(vararg labels: String) {
        RuntimeEnvironment.setFontScale(2f)
        compose.activityRule.scenario.recreate()
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { LibraryFilterRow(LibraryFilter.ALL, onSelect = {}) }
        }
        val row = compose.onNodeWithTag("library.filter").fetchSemanticsNode().boundsInRoot
        for (label in labels) {
            val layouts = mutableListOf<TextLayoutResult>()
            val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(layouts)
            val layout = layouts.single()
            assertEquals("$label is on one line", 1, layout.lineCount)
            assertTrue("$label is cut", layout.getLineRight(0) <= layout.size.width && !layout.didOverflowHeight)
            assertEquals("the font follows the setting", 2f, layout.layoutInput.density.fontScale)
            assertTrue("$label is small", layout.layoutInput.style.fontSize.value >= NORMAL_CHIP_FONT)
            assertTrue("$label leaves the screen", node.boundsInRoot.right <= row.right)
        }
    }

    @Test
    fun theDeleteIconStaysHiddenBehindAnUnswipedRow() {
        val item = book("Lalka")
        var error = Color.Unspecified
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                error = MaterialTheme.colorScheme.error
                Row(item)
            }
        }
        // Robolectric cannot capture the window (`captureToImage` waits for a draw that never comes), so the
        // activity's view hierarchy is drawn into a bitmap by hand.
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val bounds = compose.onNodeWithTag("library.row.${item.id}").fetchSemanticsNode().boundsInWindow
        var tinted = 0
        var opaque = 0
        for (x in bounds.left.toInt() until bounds.right.toInt()) {
            for (y in bounds.top.toInt() until bounds.bottom.toInt()) {
                val pixel = Color(bitmap.getPixel(x, y))
                if (pixel.alpha > 0f) opaque += 1
                if (pixel.near(error)) tinted += 1
            }
        }
        assertTrue("the row was drawn", opaque > 0)
        assertEquals("pixels in the delete colour", 0, tinted)
    }

    @Test
    fun aVideoHasNoMenuToReplaceItsFiles() {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { Row(book("Wideo", youtube = "abc")) }
        }
        compose.onNodeWithTag("book.resources").assertDoesNotExist()
    }

    /** R3-AND1-10: the menu opened at the left edge of the row, away from its button on the right. */
    @Test
    fun theFilesMenuOpensAtItsButton() {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { Row(book("Lalka")) }
        }
        val button = compose.onNodeWithTag("book.resources").fetchSemanticsNode()
        compose.onNodeWithTag("book.resources").performClick()
        val item = compose.onNodeWithText("Dodaj audio").fetchSemanticsNode()
        val left = item.positionOnScreen.x
        val right = left + item.size.width
        val center = button.positionOnScreen.x + button.size.width / 2
        assertTrue("the menu $left..$right is over the button at $center", center in left..right)
    }

    @Test
    @Config(qualifiers = "pl-rPL-w320dp-h640dp")
    fun aFailedWordCountLeavesThePhraseCountOnOneLine() {
        val item = book("Lalka")
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                Row(item, ReadingVocabularyState(bookErrors = mapOf(item.id to "disk")))
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        val phrases = compose.onNodeWithText("Frazy: 0", useUnmergedTree = true).fetchSemanticsNode()
        checkNotNull(phrases.config[SemanticsActions.GetTextLayoutResult].action).invoke(layouts)
        assertEquals(1, layouts.single().lineCount)
    }

    @Composable
    private fun Row(
        item: LearningItemEntity,
        vocabulary: ReadingVocabularyState = ReadingVocabularyState(),
        locked: Boolean = false,
    ) = BookRow(
        item = item,
        directory = File("missing"),
        locked = locked,
        phraseCount = 0,
        vocabulary = vocabulary,
        onOpen = {},
        onDelete = {},
        onRebuildVocabulary = {},
        onUpdate = {},
        onFiles = {},
    )

    /** A catalog book that needs Premium again stays on the shelf, marked: it still opens its page. */
    @Test
    fun aBookThatNeedsPremiumCarriesALockOnItsCover() {
        val closed = book("Lalka")
        val open = book("Faraon")
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                Column {
                    Row(closed, locked = true)
                    Row(open)
                }
            }
        }
        compose.onNodeWithTag("library.locked.${closed.id}", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("library.locked.${open.id}", useUnmergedTree = true).assertDoesNotExist()
        // Read with the row, which is one element for a screen reader.
        compose.onNodeWithContentDescription("Wymaga Premium", substring = true).assertExists()
        compose.onNodeWithTag("library.book.${closed.id}").assertHasClickAction()
    }

    @Test
    fun aCapturedVideoCarriesTheYouTubeLabelAndATextBookDoesNot() {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                BookMetadataLine(book("Wideo", youtube = "abc"))
                BookMetadataLine(book("Lalka"))
            }
        }
        assertEquals(1, compose.onAllNodes(hasText("YouTube")).fetchSemanticsNodes().size)
        compose.onNodeWithTag("book.youtube-badge", useUnmergedTree = true).assertExists()
        assertTrue(compose.onAllNodes(hasText("5:00", substring = true)).fetchSemanticsNodes().isNotEmpty())
    }

    private fun Color.near(other: Color): Boolean =
        abs(red - other.red) < TOLERANCE && abs(green - other.green) < TOLERANCE && abs(blue - other.blue) < TOLERANCE
}

private const val TOLERANCE = 0.05f
private const val NORMAL_CHIP_FONT = 12f
