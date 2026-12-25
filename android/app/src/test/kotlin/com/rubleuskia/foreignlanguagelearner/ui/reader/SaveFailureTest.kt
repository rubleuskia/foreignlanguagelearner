package com.rubleuskia.foreignlanguagelearner.ui.reader

import android.database.sqlite.SQLiteFullException
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionAnswer
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.translation.SentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSentenceTranslation
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.dictionary.DictionaryUnavailableException
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/** R4-IOS1-04: why a phrase or an answer was not saved is said in the interface language. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ru")
class SaveFailureTest {
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val full = SQLiteFullException("database or disk is full (code 13)")
    private val space = "Не удалось сохранить файл. Проверьте свободное место на устройстве и попробуйте снова."
    private val item = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Book",
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 0.0,
        sourceLanguageCode = "pl",
        resourceRevision = "r1",
    )
    private val source = SelectionSource(
        item,
        TranscriptDocument(listOf(TranscriptSegment(text = "Kot śpi."))),
        track = null,
        timed = false,
    )
    private val selection = ReaderTextSelection(
        "Kot",
        Utf16Range(0, 3),
        null,
        null,
        ReaderSentenceTranslation("Kot śpi.", Utf16Range(0, 8), null, null, null),
    )

    @After
    fun tearDown() = scope.cancel()

    private fun actions(failure: Throwable) = ReaderSelectionActions(
        scope = scope,
        dictionary = NoDictionary(failure),
        phrasePlayer = { error("not used") },
        bookDirectory = { File("missing") },
        source = { source },
        onMessage = {},
    )

    private fun assertShown(message: LocalizableMessage?, text: String) {
        compose.setContent { ForeignLanguageLearnerTheme { Text(localizedMessage(message).orEmpty()) } }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    @Test
    fun theToastSaysWhyThePhraseWasNotSaved() {
        val actions = actions(full)
        actions.update(selection)
        actions.add()
        assertEquals(false, actions.model.toast?.canUndo)
        assertShown(actions.model.toast?.failure, space)
    }

    @Test
    fun theToastTranslatesTheRefusalOfTheDictionary() {
        val actions = actions(
            DictionaryUnavailableException("The analysis could not be saved. Your previous result is unchanged."),
        )
        actions.update(selection)
        actions.add()
        assertShown(actions.model.toast?.failure, "Не удалось сохранить анализ. Предыдущий результат не изменился.")
    }

    @Test
    fun theQuestionSheetSaysWhyNothingWasSaved() {
        val gateway = SentenceQuestionGateway {
            SentenceQuestionAnswer("Да", null)
        }
        val questions = SentenceQuestionActions(scope, gateway, NoDictionary(full), actions(full), { source })
        questions.open(selection)
        questions.addToDictionary()
        val refused = questions.state.value?.errorMessage
        questions.setQuestion("Почему?")
        questions.askCustom("Почему?")
        questions.saveAnswer()
        assertEquals(refused, questions.state.value?.errorMessage)
        assertShown(refused, space)
    }
}
