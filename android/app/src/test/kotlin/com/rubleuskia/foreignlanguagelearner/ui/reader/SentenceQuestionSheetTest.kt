package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.rubleuskia.foreignlanguagelearner.core.context.QuestionQuota
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionAnswer
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.translation.SentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSentenceTranslation
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

/** LIVE-08: the sheet stays at its height, with the field, "Send" and the answer on the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w360dp-h640dp")
class SentenceQuestionSheetTest {
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val text = "Stary listonosz szedł powoli przez cały park i długo patrzył na wysokie drzewa. ".repeat(
        3,
    ).trim()
    private val range = Utf16Range(0, text.length)
    private val source = SelectionSource(
        LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Book",
            mediaKind = "text",
            mediaFilename = "",
            transcriptFilename = "text.txt",
            duration = 0.0,
            sourceLanguageCode = "pl",
            resourceRevision = "r1",
        ),
        TranscriptDocument(listOf(TranscriptSegment(text = text))),
        track = null,
        timed = false,
    )

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun theFieldAndTheAnswerAreOnTheScreen() {
        val selection = ReaderSelectionActions(
            scope,
            NoDictionary(),
            phrasePlayer = { error("not used") },
            bookDirectory = { File("missing") },
            source = { source },
            onMessage = {},
        )
        val gateway = SentenceQuestionGateway {
            SentenceQuestionAnswer(
                "Винительный падеж. ".repeat(12).trim(),
                QuestionQuota(limit = 30, used = 3, remaining = 27),
            )
        }
        val questions = SentenceQuestionActions(scope, gateway, NoDictionary(), selection, { source })
        questions.open(
            ReaderTextSelection(
                "Stary",
                Utf16Range(0, 5),
                null,
                null,
                ReaderSentenceTranslation(text, range, null, null, null),
            ),
        )
        compose.setContent { ForeignLanguageLearnerTheme { SentenceQuestionSheet(questions) {} } }
        compose.waitForIdle()
        compose.onNodeWithTag("ask.send").assertIsDisplayed()
        compose.onNodeWithTag("ask.question").performTextInput("Dlaczego?")
        compose.onNodeWithTag("ask.send").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("ask.answer").assertIsDisplayed()
        // LIVE-04: the caption is one text.
        compose.onNodeWithTag("ask.footer").performScrollTo()
            .assertTextEquals("Answered by the app server · 27 of 30 questions left today")
    }
}
