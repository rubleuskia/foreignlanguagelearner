package com.rubleuskia.foreignlanguagelearner.ui.common

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale

/** The failures of an import, a synchronization and an update of a book reach the user in the interface language. */
@RunWith(RobolectricTestRunner::class)
class ImportMessagesTest {
    private fun context(language: String): Context {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(application.resources.configuration).apply { setLocale(Locale(language)) }
        return application.createConfigurationContext(configuration)
    }

    @Test
    fun aMessageWithValuesIsTranslated() {
        val failure = BookImportException(LocalizableMessage("Missing audio for track %@.", "ch-01"))
        assertEquals("Missing audio for track ch-01.", failure.message)
        assertEquals("Нет аудио для дорожки ch-01.", Localize.message(context("ru"), failure.localizableMessage))
        assertEquals("Brak audio dla ścieżki ch-01.", Localize.message(context("pl"), failure.localizableMessage))
    }

    @Test
    fun aChapterThatDoesNotOpenIsNamedInTheInterfaceLanguage() {
        val failure = LocalizableMessage("Could not open %@.", "Rozdział I")
        assertEquals("Не удалось открыть «Rozdział I».", Localize.message(context("ru"), failure))
        assertEquals("Nie udało się otworzyć „Rozdział I”.", Localize.message(context("pl"), failure))
    }

    @Test
    fun everyMessageOfAnImportHasATranslation() {
        val keys = listOf("../core/src/main/kotlin", "../data/src/main/kotlin").flatMap { root ->
            File(root).walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
                THROWN.findAll(file.readText()).map { it.groupValues[1] }
            }
        }.toSet()
        assertTrue("the messages were found: ${keys.size}", keys.size > MESSAGES)
        for (language in listOf("ru", "pl")) {
            val context = context(language)
            val missing = keys.filter { key ->
                val message = LocalizableMessage(key, List(PLACEHOLDER.findAll(key).count()) { "x" })
                Localize.message(context, message) == message.toString()
            }
            assertEquals(language, emptyList<String>(), missing)
        }
    }

    @Test
    fun countsUseThePluralFormOfTheInterfaceLanguage() {
        val russian = context("ru").resources
        val polish = context("pl").resources
        assertEquals("5 уникальных слов", russian.getQuantityString(R.plurals.d_unique_words, 5, 5))
        assertEquals("21 уникальное слово", russian.getQuantityString(R.plurals.d_unique_words, 21, 21))
        assertEquals("3 unikalne słowa", polish.getQuantityString(R.plurals.d_unique_words, 3, 3))
        assertEquals("5 unikalnych słów", polish.getQuantityString(R.plurals.d_unique_words, 5, 5))
    }

    private companion object {
        /** The key of a failure thrown directly or inside a message with values. */
        val THROWN = Regex(
            """(?:BookImportException|BookManifestException|TranscriptParseException|LibraryRecoveryException)\(\s*""" +
                """(?:LocalizableMessage\(\s*)?"([^"]+)"""",
        )
        val PLACEHOLDER = Regex("%@")
        const val MESSAGES = 80
    }
}
