package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant

/** LIVE-01: the collapsed passage of a card is the sentence of the phrase, not the first lines of the passage. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en")
class ContextQuoteTest {
    @get:Rule val compose = createComposeRule()

    private val services = PracticeTestServices(
        kotlin.io.path.createTempDirectory("practice").toFile(),
        now = Instant::now,
    )

    @After
    fun tearDown() = services.close()

    @Test
    fun theCollapsedPassageShowsTheSentenceOfThePhrase() {
        val before = "Leonowi Werthowi\n\nProszę dzieci, aby mi wybaczyły, że dedykuję tę książkę dorosłemu."
        val sentence = "Mam niebagatelne usprawiedliwienie: ten dorosły to mój najlepszy przyjaciel na świecie."
        val text = "$before $sentence Mam też drugie."
        val phrase = "niebagatelne"
        val entry = services.phrase(phrase, "весомое").copy(
            contextText = text,
            contextSelectionLocation = text.indexOf(phrase),
            contextSelectionLength = phrase.length,
        )
        var expanded by mutableStateOf(false)
        compose.setContent {
            ForeignLanguageLearnerTheme {
                ContextQuote(entry, text, expanded, LearningSessionActions(expandContext = { expanded = true }))
            }
        }
        compose.onNodeWithTag("learn.source-context").assertTextEquals(sentence)
        compose.onNodeWithTag("learn.context-more").performClick()
        compose.onNodeWithTag("learn.source-context").assertTextEquals(text)
        compose.onNodeWithTag("learn.context-more").assertDoesNotExist()
    }
}
