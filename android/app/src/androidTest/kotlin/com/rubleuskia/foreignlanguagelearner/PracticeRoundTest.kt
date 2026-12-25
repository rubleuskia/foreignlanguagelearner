package com.rubleuskia.foreignlanguagelearner

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioEnvironment
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryEntryRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityHistoryRepository
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.toEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NoOpLevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.learning.LearningSessionStore
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningSessionStore
import com.rubleuskia.foreignlanguagelearner.data.learning.PracticeSettings
import com.rubleuskia.foreignlanguagelearner.data.learning.UnavailableListeningChoicesGateway
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.UnavailableWordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.di.PracticeEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.PracticeServices
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingController
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import com.rubleuskia.foreignlanguagelearner.ui.practice.LearningSessionActions
import com.rubleuskia.foreignlanguagelearner.ui.practice.LearningSessionContent
import com.rubleuskia.foreignlanguagelearner.ui.practice.LearningSessionViewModel
import com.rubleuskia.foreignlanguagelearner.ui.practice.RecordingPracticeAudio
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/** A two-card round on the device: the swipe gesture, the undo snackbar and the finish, over an in-memory profile. */
@RunWith(AndroidJUnit4::class)
class PracticeRoundTest {
    @get:Rule val compose = createComposeRule()

    private var now = Instant.parse("2026-10-28T12:00:00Z")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var database: ProfileDatabase
    private lateinit var services: PracticeServices

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        database = ProfileDatabase.inMemory(context)
        val folder = File(context.cacheDir, "practice-round-${UUID.randomUUID()}").apply { mkdirs() }
        val settings = ProfileSettings(
            PreferenceDataStoreFactory.create(scope = scope) { File(folder, "defaults.preferences_pb") },
        )
        val history = ActivityHistoryRepository(database)
        val dictionary = DictionaryStore(database, settings, NoOpLevelChangeSink, scope)
        val environment = object : PhraseAudioEnvironment {
            override fun mediaPath(itemID: UUID, filename: String): String = "Library/$itemID/$filename"
            override fun fileExists(path: String): Boolean = false
            override fun loadTrackDocument(itemID: UUID, track: LearningTrack): TranscriptDocument? = null
        }
        val item = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Book",
            mediaKind = "audio",
            mediaFilename = "media.mp3",
            transcriptFilename = "text.srt",
            duration = 60.0,
            sourceLanguageCode = "pl",
            resourceRevision = "r1",
        )
        val learning = LearningSessionStore(
            database,
            dictionary,
            settings,
            history,
            clock = { now },
            random = Random(1),
        )
        val listening = ListeningSessionStore(
            database,
            settings,
            environment,
            UnavailableListeningChoicesGateway,
            { false },
        )
        val contextual = ContextualTranslationCoordinator(
            dictionary,
            { throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION) },
            scope,
        )
        services = object : PracticeServices {
            override val entry = object : PracticeEntryPoint {
                override fun settings() = settings
                override fun dictionaryStore() = dictionary
                override fun learningSessions() = learning
                override fun listeningSessions() = listening
                override fun practiceSettings() = PracticeSettings(settings)
                override fun phraseAudioEnvironment() = environment
                override fun contextualTranslation() = contextual
                override fun wordExplanations() = UnavailableWordExplanationGateway
            }
        }
        runBlocking {
            database.learningItems().upsert(item)
            database.dictionaryEntries().upsert(
                listOf(phrase(item, "dzień dobry", "добрый день", 2), phrase(item, "do widzenia", "до свидания", 3)),
            )
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
    }

    private fun phrase(item: LearningItemEntity, text: String, translation: String, level: Int): DictionaryEntryEntity =
        DictionaryEntryRecord.new(
            text = text,
            sourceItemID = item.id,
            sourceTitle = item.title,
            sourceLanguageCode = item.sourceLanguageCode,
        ).toEntity().copy(
            translationText = translation,
            translationStatusRaw = TranslationStatus.READY.rawValue,
            learningLevel = level,
            levelChangedAt = now.minus(Duration.ofHours(200)),
        )

    private fun awaitTag(tag: String) {
        compose.waitUntil(TIMEOUT_MILLIS) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun awaitGone(tag: String) =
        compose.waitUntil(TIMEOUT_MILLIS) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }

    @Test
    fun swipesAnswerTheCardsAndUndoTakesTheLastOneBack() {
        val viewModel = LearningSessionViewModel(services, RecordingPracticeAudio(), null, now = { now })
        val actions = LearningSessionActions(
            start = viewModel::start,
            reveal = viewModel::reveal,
            toggleRevealed = viewModel::toggleRevealed,
            answer = viewModel::answer,
            commitAnswer = viewModel::commitAnswer,
            recordAnswer = viewModel::recordAnswer,
            undo = viewModel::undo,
            previewAction = viewModel::previewAction,
            requestLeave = viewModel::requestLeave,
            cancelLeave = viewModel::cancelLeave,
        )
        // The practice tip is already dismissed: the round itself is under test, not the onboarding.
        val onboarding = object : OnboardingController {
            override val state: StateFlow<OnboardingSettings?> =
                MutableStateFlow(OnboardingSettings(completed = setOf(OnboardingStep.PRACTICE.key)))

            override fun markCompleted(key: String) = Unit

            override fun skip() = Unit
        }
        compose.setContent {
            ForeignLanguageLearnerTheme {
                val state by viewModel.state.collectAsState()
                LearningSessionContent(state, actions, onboarding)
            }
        }

        awaitTag("learn.start")
        compose.onNodeWithTag("learn.start").performClick()
        awaitTag("learn.check")
        compose.onNodeWithTag("learn.completed").assertTextEquals("0 of 2")
        compose.onNodeWithTag("learn.check").performClick()
        awaitTag("learn.right")
        awaitTag("learn.swipe-hint")

        compose.onNodeWithTag("learn.card").performTouchInput { swipeRight() }
        awaitTag("learn.answer-status")
        compose.onNodeWithTag("learn.completed").assertTextEquals("1 of 2")
        compose.onNodeWithTag("learn.undo").performClick()
        awaitGone("learn.answer-status")
        compose.onNodeWithTag("learn.completed").assertTextEquals("0 of 2")

        awaitTag("learn.wrong")
        compose.onNodeWithTag("learn.card").performTouchInput { swipeLeft() }
        awaitTag("learn.answer-status")
        compose.onNodeWithTag("learn.answer-status").assertTextContains("2 → 1", substring = true)

        now = now.plusSeconds(4)
        repeat(2) {
            awaitTag("learn.check")
            compose.onNodeWithTag("learn.check").performClick()
            awaitTag("learn.right")
            compose.onNodeWithTag("learn.right").performClick()
            compose.waitForIdle()
        }
        awaitTag("learn.completion.summary")
        compose.onNodeWithTag("learn.finish").assertIsDisplayed()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 15_000L
    }
}
