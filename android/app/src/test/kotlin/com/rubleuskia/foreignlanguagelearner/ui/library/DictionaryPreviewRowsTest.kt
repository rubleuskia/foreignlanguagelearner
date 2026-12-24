package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportPreview
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferDocument
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.data.backup.BackupImportPreview
import com.rubleuskia.foreignlanguagelearner.data.backup.DictionaryImportSummary
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/** `DictionaryImportPreviewView`: the mode, the counted changes and the words from read texts, as on iOS. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class DictionaryPreviewRowsTest {
    @get:Rule val compose = createComposeRule()

    private fun document(words: Int): DictionaryTransferDocument = DictionaryTransferService.decode(
        DictionaryTransferService.export(
            emptyList(),
            includeContext = false,
            readingWords = WORDS.take(words).map {
                DictionaryTransferDocument.ReadingVocabulary.Word("pl", it, Instant.EPOCH)
            },
        ),
    )

    private fun show(plan: DictionaryImportPreview) = compose.setContent {
        ForeignLanguageLearnerTheme { Column { DictionaryPreviewRows(plan) } }
    }

    @Test fun restoreShowsEveryCountAndTheWordsFromReadTexts() {
        show(
            DictionaryImportPreview(
                document = document(words = 3),
                mode = DictionaryImportMode.RESTORE,
                additions = 5,
                translationChanges = 4,
                unchanged = 3,
                conflicts = 2,
                skipped = 1,
                restorations = 6,
                vocabularyAdditions = 2,
                vocabularyDuplicates = 1,
            ),
        )
        compose.onNodeWithTag("dictionary.preview.mode").assertTextEquals("Restore backup")
        compose.onNodeWithText(
            "Restores saved details and learning progress for matching entries. Other entries stay in the dictionary.",
        )
            .assertIsDisplayed()
        compose.onNodeWithText("Changes").assertIsDisplayed()
        compose.onNodeWithText("New entries").assertIsDisplayed()
        compose.onNodeWithText("5").assertIsDisplayed()
        compose.onNodeWithText("Translation updates").assertIsDisplayed()
        compose.onNodeWithText("Entries to restore").assertIsDisplayed()
        compose.onNodeWithText("6").assertIsDisplayed()
        compose.onNodeWithText("Conflicts kept local").assertIsDisplayed()
        compose.onNodeWithText("Unchanged").assertIsDisplayed()
        compose.onNodeWithText("Skipped").assertIsDisplayed()
        compose.onNodeWithText("Words from read texts").assertIsDisplayed()
        compose.onNodeWithText("New studied words").assertIsDisplayed()
        compose.onNodeWithText("Already studied").assertIsDisplayed()
        compose.onNodeWithText("Conflicting local translations and entry identities will be kept unchanged.")
            .assertIsDisplayed()
    }

    @Test fun translationsModeSkipsTheReadingWordsAndHidesRestoreRows() {
        show(
            DictionaryImportPreview(
                document = document(words = 7),
                mode = DictionaryImportMode.TRANSLATIONS,
                additions = 0,
                translationChanges = 2,
                unchanged = 0,
                conflicts = 0,
                skipped = 0,
            ),
        )
        compose.onNodeWithTag("dictionary.preview.mode").assertTextEquals("Update translations only")
        compose.onNodeWithText(
            "7 reading words will be skipped. This mode updates translations only.",
        ).assertIsDisplayed()
        compose.onNodeWithText("Entries to restore").assertDoesNotExist()
        compose.onNodeWithText("New studied words").assertDoesNotExist()
        compose.onNodeWithText("Conflicting local translations and entry identities will be kept unchanged.")
            .assertDoesNotExist()
    }

    /** iOS confirms a dictionary with "Apply" and a library backup with "Restore". */
    @Test fun aDictionaryIsAppliedNotRestored() {
        val plan = DictionaryImportPreview(document(words = 1), DictionaryImportMode.MERGE, 1, 0, 0, 0, 0)
        val preview = BackupImportPreview.Dictionary(
            DictionaryImportSummary(plan.mode, entries = 0, studiedWords = 1, issues = emptyList()),
            plan,
        )
        compose.setContent {
            ForeignLanguageLearnerTheme { BackupPreviewDialog(preview, null, true, {}, {}, {}) }
        }
        compose.onNodeWithTag("library.backup.restore").assertTextEquals("Apply")
    }

    private companion object {
        val WORDS = listOf("kot", "pies", "dom", "las", "ryba", "sok", "mak")
    }
}
