package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationStatus
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/** PAR-16: a card whose contextual translation needs an account leads to "How to get translations", not to a retry. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class ContextTranslationHelpTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var services: PracticeTestServices
    private var opened = 0

    @Before
    fun setUp() {
        services = PracticeTestServices(kotlin.io.path.createTempDirectory("practice").toFile(), now = Instant::now)
    }

    @After
    fun tearDown() = services.close()

    private fun show(error: ContextAnalysisError) = compose.setContent {
        ForeignLanguageLearnerTheme {
            ContextTranslation(
                services.phrase("dzień dobry", "добрый день"),
                LearningSessionUiState("pl", contextStatus = ContextualTranslationStatus.Failed(error.userMessage)),
                LearningSessionActions(openTranslationHelp = { opened += 1 }),
            )
        }
    }

    @Test
    fun aMissingAccountOffersTheHelpInsteadOfAnotherAttempt() {
        show(ContextAnalysisError.MISSING_CONFIGURATION)
        compose.onNodeWithTag("learn.generate-context").assertDoesNotExist()
        compose.onNodeWithTag("learn.translation-help").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun aTransientFailureOffersAnotherAttempt() {
        show(ContextAnalysisError.TIMEOUT)
        compose.onNodeWithTag("learn.translation-help").assertDoesNotExist()
        compose.onNodeWithTag("learn.generate-context").assertIsDisplayed()
    }
}
