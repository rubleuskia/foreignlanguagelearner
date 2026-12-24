package com.rubleuskia.foreignlanguagelearner.ui.library

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupSummary
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.Locale

/** What the backup says to the user is in the interface language, which can differ from the language of the phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackupMessagesTest {
    @get:Rule val compose = createComposeRule()

    private fun shown(message: LocalizableMessage, language: String): String {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(
            context.resources.configuration,
        ).apply { setLocale(Locale.forLanguageTag(language)) }
        return Localize.message(context.createConfigurationContext(configuration), message)
    }

    @Test fun errorsAndIssuesAreTranslated() {
        val conflict = LocalizableMessage("Conflicting activity identity.")
        assertEquals("История занятий в копии противоречит истории на этом устройстве.", shown(conflict, "ru"))
        assertEquals("Historia aktywności w kopii jest sprzeczna z historią na tym urządzeniu.", shown(conflict, "pl"))
        assertEquals("Conflicting activity identity.", shown(conflict, "en"))
        // A title with a percent sign is data, not a format.
        val edition = LocalizableMessage("%@: saved positions do not match this edition", "100% Lalka")
        assertEquals("100% Lalka: сохранённые позиции не подходят к этому изданию", shown(edition, "ru"))
        assertEquals("100% Lalka: zapisane pozycje nie pasują do tego wydania", shown(edition, "pl"))
        assertEquals("100% Lalka: saved positions do not match this edition", shown(edition, "en"))
        assertEquals("No key for 100% Lalka", shown(LocalizableMessage("No key for %@", "100% Lalka"), "ru"))
        val unreadable = assertThrows(DictionaryTransferException::class.java) {
            DictionaryTransferService.decode("{}".toByteArray())
        }
        assertEquals("Не удалось прочитать файл словаря.", shown(unreadable.error.message, "ru"))
    }

    private fun showPreview() = compose.setContent {
        val summary = LibraryBackupSummary(
            exportedAt = Instant.parse("2026-12-24T12:00:00Z"),
            bookCount = 1,
            matchedBooks = 1,
            dictionaryEntries = 0,
            studiedWords = 0,
            wordExplanations = 0,
            hasRound = false,
            issues = emptyList(),
        )
        ForeignLanguageLearnerTheme { Column { LibraryPreviewRows(summary) } }
    }

    private fun previewShows(month: String) {
        val phone = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            showPreview()
            compose.onNodeWithText(month, substring = true).assertExists()
        } finally {
            Locale.setDefault(phone)
        }
    }

    @Test
    @Config(qualifiers = "ru")
    fun theBackupDateIsRussianInARussianInterface() = previewShows("дек.")

    @Test
    @Config(qualifiers = "pl")
    fun theBackupDateIsPolishInAPolishInterface() = previewShows("gru")
}
