package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NoOpLevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextAnalysisGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.DictionaryTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageAvailability
import com.rubleuskia.foreignlanguagelearner.data.translation.LanguageModelDownloads
import com.rubleuskia.foreignlanguagelearner.data.translation.OnDeviceTranslator
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCache
import com.rubleuskia.foreignlanguagelearner.data.translation.SelectionTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.TranslationUnavailable
import com.rubleuskia.foreignlanguagelearner.data.translation.UnavailableWordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.reader.MissingTranslation
import com.rubleuskia.foreignlanguagelearner.reader.QuickTranslation
import com.rubleuskia.foreignlanguagelearner.ui.reader.ExplanationState
import com.rubleuskia.foreignlanguagelearner.ui.reader.awaitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

/** `SelectionDictionaryActions` over in-memory Room: saving, undoing, the quick translation and the Explain sheet. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SelectionDictionaryActionsTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(dispatcher)
    private lateinit var database: ProfileDatabase
    private lateinit var store: DictionaryStore
    private lateinit var actions: SelectionDictionaryActions
    private var gateway: ContextAnalysisGateway = ContextAnalysisGateway {
        ContextualPhraseResult("дом", "dom — dom — дом")
    }
    private val item = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Book",
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 0.0,
        sourceLanguageCode = "pl",
    )

    private var availability = LanguageAvailability.INSTALLED
    private var downloadFailure: TranslationUnavailable? = null
    private val arrived = ArrayList<String>()

    private val translator = object : OnDeviceTranslator {
        override suspend fun availability(
            sourceLanguage: String,
            targetLanguage: String,
        ) = availability

        override suspend fun translate(text: String, sourceLanguage: String, targetLanguage: String) = "$text (ru)"

        override suspend fun downloadModel(sourceLanguage: String, targetLanguage: String, allowCellular: Boolean) {
            downloadFailure?.let { throw it }
            availability = LanguageAvailability.INSTALLED
        }
    }

    @Before
    fun setUp() {
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        store = DictionaryStore(database, settings = null, NoOpLevelChangeSink, scope)
        val translation = DictionaryTranslationCoordinator(
            database.dictionaryEntries(),
            database.learningItems(),
            translator,
            scope,
        )
        val selections = SelectionTranslationCache { preview ->
            SelectionTranslationCoordinator(preview, store, { gateway.analyze(it) }, translation, translator, scope)
        }
        val services = object : SelectionDictionaryServices {
            override val store: DictionaryStore get() = this@SelectionDictionaryActionsTest.store
            override val selections: SelectionTranslationCache = selections
            override val downloads = LanguageModelDownloads(translator, scope)

            override suspend fun languagePackInstalled(sourceLanguage: String, targetLanguage: String) {
                arrived += "$sourceLanguage>$targetLanguage"
            }
        }
        actions = SelectionDictionaryActions(services, translator, UnavailableWordExplanationGateway, scope)
        kotlinx.coroutines.runBlocking { database.learningItems().upsert(item) }
    }

    @After
    fun tearDown() = database.close()

    private fun preview(text: String = "dom") = SelectionTranslationPreview(
        selectedText = text,
        sourceLanguageCode = "pl",
        context = SelectionContext("To jest $text.", Utf16Range(8, text.length)),
        sourceItemID = item.id,
        sourceTitle = item.title,
        audioRange = null,
    )

    @Test
    fun savingAnAnswerCreatesTheEntryAndAppendsToItsNote() = runTest(dispatcher) {
        actions.saveAnswer(preview(), "Why this form?", "Because the noun is in the nominative.")
        val entry = store.all().single()
        assertEquals("dom", entry.text)
        assertEquals("Q: Why this form?\nA: Because the noun is in the nominative.", entry.userNote)
        store.saveInterpretation(entry.id, "дом (здание)", entry.userNote)
        actions.saveAnswer(preview(), "Grammar", "A simple sentence.")
        val updated = store.all().single()
        assertEquals("дом (здание)", updated.selectedSenseText)
        assertEquals(
            "Q: Why this form?\nA: Because the noun is in the nominative.\n\nQ: Grammar\nA: A simple sentence.",
            updated.userNote,
        )
    }

    @Test
    fun addingSavesTheEntryAndUndoRemovesIt() = runTest(dispatcher) {
        assertFalse(actions.isInDictionary(preview()))
        val save = actions.addFromSelection(preview())
        assertFalse(save.needsSetup)
        assertTrue(actions.isInDictionary(preview()))
        val entry = store.all().single()
        assertEquals("dom", entry.text)
        assertEquals(item.id, entry.sourceItemID)
        assertEquals("To jest dom.", entry.contextText)

        assertTrue(actions.undoLastAdd())
        assertTrue(store.all().isEmpty())
        assertFalse(actions.undoLastAdd())
    }

    /** The on-device fallback itself is `SelectionTranslationCoordinatorTest`'s; here the toast learns why it was needed. */
    @Test
    fun aSaveWithoutCloudAnalysisStoresThePhraseAndAsksForSetup() = runTest(dispatcher) {
        gateway = ContextAnalysisGateway { throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION) }
        val save = actions.addFromSelection(preview())
        assertTrue(save.needsSetup)
        assertEquals("dom", store.all().single().text)
        gateway = ContextAnalysisGateway { throw ContextAnalysisException(ContextAnalysisError.TIMEOUT) }
        assertTrue(actions.undoLastAdd())
        assertFalse(actions.addFromSelection(preview("kot")).needsSetup)
    }

    @Test
    fun quickTranslationIsTheSavedOneThenTheDeviceThenTheCloud() = runTest(dispatcher) {
        assertEquals(QuickTranslation("dom (ru)"), actions.quickTranslation(preview()).first())
        actions.addFromSelection(preview())
        testScheduler.advanceUntilIdle()
        assertEquals(QuickTranslation("дом"), actions.quickTranslation(preview()).first())
    }

    /** The dock says why there is no translation, and shows it as soon as the languages arrive. */
    @Test
    fun aMissingQuickTranslationNamesItsReasonAndFollowsTheDownload() = runTest(dispatcher) {
        availability = LanguageAvailability.UNSUPPORTED
        assertEquals(
            QuickTranslation(missing = MissingTranslation.UNAVAILABLE),
            actions.quickTranslation(preview()).first(),
        )
        availability = LanguageAvailability.SUPPORTED
        val shown = ArrayList<QuickTranslation>()
        val watching = launch { actions.quickTranslation(preview()).toList(shown) }
        // The dictionary is read on Room's own thread, outside the virtual clock.
        awaitUntil(dispatcher) { shown.isNotEmpty() }
        assertEquals(listOf(QuickTranslation(missing = MissingTranslation.LANGUAGES)), shown)

        downloadFailure = TranslationUnavailable(TranslationUnavailable.Reason.NETWORK)
        actions.downloadLanguages(preview())
        awaitUntil(dispatcher) { shown.last() == QuickTranslation(missing = MissingTranslation.DOWNLOAD_FAILED) }
        assertEquals(emptyList<String>(), arrived)

        downloadFailure = null
        actions.downloadLanguages(preview())
        awaitUntil(dispatcher) { shown.last() == QuickTranslation("dom (ru)") }
        assertEquals(listOf("pl>ru"), arrived)
        watching.cancel()
    }

    @Test
    fun explainStartsTheRequestAndShowsTheResult() = runTest(dispatcher) {
        val explanation = actions.explanation(preview("agitacja"))
        assertEquals(ExplanationState.Status.IDLE, explanation.state.value.status)
        explanation.start()
        testScheduler.advanceUntilIdle()
        val state = explanation.state.first { it.status == ExplanationState.Status.READY }
        assertEquals("дом", state.translation)
        assertEquals("dom — dom — дом", state.explanation)
        assertEquals("To jest agitacja.", state.sourceSentence)
        assertFalse(state.saved)
        explanation.save()
        testScheduler.advanceUntilIdle()
        assertTrue(explanation.state.value.saved)
        assertEquals("дом", store.all().single().translationText)
    }

    /** LIVE-10: "Explain" stays available: the sheet says how to get translations, and what it is missing. */
    @Test
    fun explainWithoutAnAccountOrTheSettingLeadsToTheHelp() = runTest(dispatcher) {
        for (error in listOf(ContextAnalysisError.UNAUTHORIZED, ContextAnalysisError.MISSING_CONFIGURATION)) {
            gateway = ContextAnalysisGateway { throw ContextAnalysisException(error) }
            val explanation = actions.explanation(preview("kot ${error.rawValue}"))
            explanation.start()
            testScheduler.advanceUntilIdle()
            val state = explanation.state.first { it.status == ExplanationState.Status.FAILED }
            assertTrue(state.failureCode?.needsSetup == true)
            assertEquals(error.userMessage, state.failureMessage)
        }
    }
}
