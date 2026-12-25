package com.rubleuskia.foreignlanguagelearner.ui.common

import android.content.Context
import android.content.res.Configuration
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorageException
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadException
import com.rubleuskia.foreignlanguagelearner.network.account.CognitoLoginException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLHandshakeException

/** R4-IOS1-04: the text of a system failure is English or in the language of the phone, not of the interface. */
@RunWith(RobolectricTestRunner::class)
class InterfaceErrorTest {
    private fun shown(error: Throwable, language: String = "ru"): String {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(application.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        }
        return Localize.message(application.createConfigurationContext(configuration), error.localizableMessage)
    }

    @Test
    fun systemFailuresAreExplainedInTheInterfaceLanguage() {
        val network = "Нет подключения к сети. Проверьте соединение и попробуйте снова."
        val space = "Не удалось сохранить файл. Проверьте свободное место на устройстве и попробуйте снова."
        val expected = listOf(
            UnknownHostException("Unable to resolve host \"api.example\"") to network,
            ConnectException("Failed to connect") to network,
            SSLHandshakeException("Chain validation failed") to network,
            SocketTimeoutException("timeout") to "Время ожидания ответа истекло. Попробуйте снова.",
            IOException("write failed: ENOSPC (No space left on device)") to space,
            IOException("copy", IOException("write failed: ENOSPC (No space left on device)")) to space,
            SQLiteFullException("database or disk is full") to space,
            FileNotFoundException("/storage/book.zip: open failed") to "Не удалось прочитать файл. Выберите его ещё раз.",
        )
        for ((error, russian) in expected) assertEquals("$error", russian, shown(error))
    }

    @Test
    fun anUnknownFailureKeepsItsNameForSupport() {
        assertEquals("Что-то пошло не так. Попробуйте ещё раз. (SQLiteException)", shown(SQLiteException("near \"x\"")))
        assertEquals(
            "Coś poszło nie tak. Spróbuj ponownie. (AlreadyTransferred)",
            shown(ProfileStorageException.AlreadyTransferred(), "pl"),
        )
        assertEquals(
            "Что-то пошло не так. Попробуйте ещё раз. (access_denied)",
            shown(CognitoLoginException.Provider("access_denied")),
        )
    }

    @Test
    fun theFailuresOfTheAppKeepTheirText() {
        assertEquals("Файл повреждён. Скачайте книгу ещё раз.", shown(BookDownloadException.DamagedFile()))
        val busy = ContextAnalysisException(ContextAnalysisError.BUSY)
        assertEquals(ContextAnalysisError.BUSY.userMessage, shown(busy, "en"))
    }

    @Test
    fun aDamagedManifestNamesItsField() {
        fun refused(manifest: String) = shown(
            assertThrows(BookManifestException::class.java) { BookManifestValidator.decode(manifest.toByteArray()) },
        )
        assertEquals(
            "Манифест не соответствует схеме v1: schemaVersion",
            refused("""{"format": "x", "schemaVersion": "one"}"""),
        )
        assertEquals("Манифест не соответствует схеме v1: extra", refused("""{"extra": 1}"""))
        val missing = refused("""{"format": "x"}""")
        assertTrue(missing, "schemaVersion" in missing && "required" !in missing)
        assertEquals("Манифест не соответствует схеме v1: manifest.json", refused("oops"))
    }

    /** Every failure class of the app that a screen may show carries its text; the others are named here. */
    @Test
    fun theFailureClassesOfTheAppAreLocalizable() {
        val declared = Regex("""(?:sealed |open )?class (\w+(?:Exception))\b[\s\S]*?(?=\n\n|\n\}|\n?\z)""")
        val plain = listOf("../core", "../data", "../network", ".").flatMap { module ->
            File("$module/src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
                declared.findAll(file.readText()).map { it.groupValues }
                    .filterNot { (code) -> "LocalizableFailure" in code || "FeedbackException(" in code }
                    .map { (_, name) -> name }
            }
        }
        assertEquals(INTERNAL, plain.toSet())
    }

    private companion object {
        val INTERNAL = setOf(
            "DictionaryUnavailableException",
            "ProfileClosedException",
            "ProfileStorageException",
            "PurchaseProblemException",
            "StoreUnavailableException",
        )
    }
}
