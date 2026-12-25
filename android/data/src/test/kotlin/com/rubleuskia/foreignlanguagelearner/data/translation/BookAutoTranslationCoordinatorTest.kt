package com.rubleuskia.foreignlanguagelearner.data.translation

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyIndex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BookAutoTranslationCoordinatorTest {
    @get:Rule val folder = TemporaryFolder()
    private val database = TestDatabases.inline()
    private val vocabulary =
        ReadingVocabularyStore(database, { File(folder.root, it.toString()) }, VocabularyIndex(null))
    private val gateway = FakeContextGateway()
    private val item = TestEntries.item()
    private val document =
        TranscriptDocument(
            listOf(TranscriptSegment(0.0, 5.0, "Kot śpi. Pies biega."), TranscriptSegment(5.0, 9.0, "Dom stoi.")),
        )

    private var settings: DeviceSettings? = null
    private var unmetered = true

    @After fun close() = database.close()

    private fun TestScope.settings(): DeviceSettings = settings ?: DeviceSettings(
        PreferenceDataStoreFactory.create(scope = this) { File(folder.root, "settings.preferences_pb") },
    ).also { settings = it }

    private fun TestScope.coordinator() =
        BookAutoTranslationCoordinator(database, vocabulary, gateway, settings(), { unmetered }, this)

    private val secondPage get() = Utf16Range(
        document.text.indexOf("Dom"),
        document.text.length - document.text.indexOf("Dom"),
    )

    @Test fun translatesVisibleSentencesWithUnknownWordsAndCachesThem() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        gateway.result = { ContextualPhraseResult("перевод: ${it.selectedText}", "") }
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.TAP)
        val page = Utf16Range(0, document.text.indexOf("Dom"))
        coordinator.pageVisible(page, document, item, "book")
        advanceUntilIdle()
        val state = coordinator.state.value
        assertEquals(listOf("Kot śpi.", "Pies biega."), state.translations.map { it.text })
        assertEquals("перевод: Kot śpi.", state.translations.first().translation)
        assertEquals(0, state.pendingCount)
        assertTrue(gateway.requests.all { it.translationOnly })
        assertEquals(setOf("kot", "śpi", "pies", "biega"), vocabulary.forms("pl"))
        assertEquals(2, database.sentenceTranslations().count())
        assertEquals(2, database.sentenceTranslations().countBookSentences())
        // A fresh coordinator restores the page from the cache without new requests.
        val restored = coordinator()
        restored.open(item.id)
        restored.setMode(ParallelTextMode.TAP)
        restored.pageVisible(page, document, item, "book")
        advanceUntilIdle()
        assertEquals(2, restored.state.value.translations.size)
        assertEquals(2, gateway.requests.size)
    }

    @Test fun pendingJobsBlockManualTurnUntilDone() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        val gate = CompletableDeferred<Unit>()
        gateway.gate = gate
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.TAP)
        coordinator.pageVisible(Utf16Range(0, 8), document, item, "book")
        runCurrent()
        assertTrue(coordinator.blocksManualTurn)
        assertFalse(coordinator.requestManualTurn())
        assertTrue(coordinator.state.value.showBlockedPopup)
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(coordinator.blocksManualTurn)
        assertTrue(coordinator.requestManualTurn())
    }

    @Test fun disabledCoordinatorDoesNothingAndRetryRequeuesFailures() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.pageVisible(Utf16Range(0, 8), document, item, "book")
        advanceUntilIdle()
        assertEquals(0, gateway.requests.size)
        gateway.failure = ContextAnalysisException(ContextAnalysisError.NETWORK_UNAVAILABLE)
        coordinator.setMode(ParallelTextMode.TAP)
        advanceUntilIdle()
        assertEquals(1, gateway.requests.size)
        assertEquals(ContextAnalysisError.NETWORK_UNAVAILABLE.userMessage, coordinator.state.value.errorMessage)
        gateway.failure = null
        coordinator.retry()
        advanceUntilIdle()
        assertEquals(2, gateway.requests.size)
        assertEquals(1, coordinator.state.value.translations.size)
    }

    @Test fun theModeIsRememberedPerBookAndEveryModeButOffTranslates() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        val coordinator = coordinator()
        coordinator.open(item.id)
        assertEquals(ParallelTextMode.OFF, coordinator.mode)
        coordinator.setMode(ParallelTextMode.UNDER)
        assertEquals(ParallelTextMode.UNDER, settings().parallelTextMode(item.id).first())
        assertTrue(coordinator.enabled)
        coordinator.pageVisible(Utf16Range(0, 8), document, item, "book")
        advanceUntilIdle()
        assertEquals(1, coordinator.state.value.translations.size)
        val reopened = coordinator()
        reopened.open(item.id)
        assertEquals(ParallelTextMode.UNDER, reopened.mode)
        reopened.setMode(ParallelTextMode.OFF)
        assertFalse(reopened.enabled)
        assertEquals(ParallelTextMode.OFF, settings().parallelTextMode(item.id).first())
    }

    @Test fun withoutOnlyNewWordsEverySentenceIsACandidateAndKnownOnesChangeNoVocabulary() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        vocabulary.learnTranslated(setOf("kot", "śpi"), "pl") {}
        settings().setParallelTextOnlyNewWords(false)
        gateway.result = { ContextualPhraseResult("перевод: ${it.selectedText}", "") }
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.TAP)
        coordinator.pageVisible(Utf16Range(0, document.text.indexOf("Dom")), document, item, "book")
        advanceUntilIdle()
        assertEquals(listOf("Kot śpi.", "Pies biega."), coordinator.state.value.translations.map { it.text })
        assertEquals(setOf("kot", "śpi", "pies", "biega"), vocabulary.forms("pl"))
        // The words of the sentence that had new words stay marked on this page.
        assertEquals(setOf("pies", "biega"), coordinator.state.value.retainedNewForms)
        assertEquals(setOf("pies", "biega"), coordinator.retainedForms(Utf16Range(0, document.text.indexOf("Dom"))))
        assertEquals(emptySet<String>(), coordinator.retainedForms(secondPage))
    }

    @Test fun onlyNewWordsSkipsSentencesTheReaderKnows() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        vocabulary.learnTranslated(setOf("kot", "śpi"), "pl") {}
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.TAP)
        coordinator.pageVisible(Utf16Range(0, document.text.indexOf("Dom")), document, item, "book")
        advanceUntilIdle()
        assertEquals(listOf("Pies biega."), coordinator.state.value.translations.map { it.text })
    }

    @Test fun prefetchQueuesTheNextPagesAfterTheVisibleOnesWithoutBlockingOrLearning() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        settings().setParallelTextPrefetch(true)
        gateway.result = { ContextualPhraseResult("перевод: ${it.selectedText}", "") }
        val gate = CompletableDeferred<Unit>()
        gateway.gate = gate
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        val page = Utf16Range(0, document.text.indexOf("Dom"))
        coordinator.pageVisible(page, document, item, "book", lookahead = listOf(secondPage))
        runCurrent()
        assertEquals("Prefetch jobs are not pending", 2, coordinator.pendingCount)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(
            listOf("Kot śpi.", "Pies biega.", "Dom stoi."),
            coordinator.state.value.translations.map { it.text },
        )
        assertEquals(listOf("Kot śpi.", "Pies biega.", "Dom stoi."), gateway.requests.map { it.selectedText })
        assertEquals(
            "A prefetched sentence learns nothing",
            setOf("kot", "śpi", "pies", "biega"),
            vocabulary.forms("pl"),
        )
        assertEquals(3, database.sentenceTranslations().countBookSentences())
        assertEquals(0, coordinator.pendingCount)
        assertFalse(coordinator.blocksManualTurn)
    }

    @Test fun prefetchTakesEverySentenceAheadEvenWhenOnlyNewWordsFiltersTheVisiblePage() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        vocabulary.learnTranslated(setOf("dom", "stoi"), "pl") {}
        settings().setParallelTextPrefetch(true)
        gateway.result = { ContextualPhraseResult("перевод: ${it.selectedText}", "") }
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.TAP)
        val page = Utf16Range(0, document.text.indexOf("Dom"))
        coordinator.pageVisible(page, document, item, "book", lookahead = listOf(secondPage))
        advanceUntilIdle()
        // "Dom stoi." has no new words: not a candidate on screen, but still translated ahead (`queuePrefetch` on iOS).
        assertEquals(listOf("Kot śpi.", "Pies biega.", "Dom stoi."), gateway.requests.map { it.selectedText })
        assertEquals(3, coordinator.state.value.translations.size)
        // Turning to the second page asks for nothing more.
        coordinator.pageVisible(secondPage, document, item, "book")
        advanceUntilIdle()
        assertEquals(3, gateway.requests.size)
    }

    @Test fun prefetchWaitsForAnUnmeteredNetworkAndHidesItsFailures() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        settings().setParallelTextPrefetch(true)
        unmetered = false
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        val page = Utf16Range(0, document.text.indexOf("Dom"))
        coordinator.pageVisible(page, document, item, "book", lookahead = listOf(secondPage))
        advanceUntilIdle()
        assertEquals(2, gateway.requests.size)
        // Back on Wi‑Fi: a failing prefetch of the next page shows no error.
        unmetered = true
        gateway.failure = ContextAnalysisException(ContextAnalysisError.NETWORK_UNAVAILABLE)
        coordinator.pageVisible(
            Utf16Range(0, 8),
            document,
            item,
            "book",
            newVisit = true,
            lookahead = listOf(secondPage),
        )
        advanceUntilIdle()
        assertEquals(3, gateway.requests.size)
        assertEquals("Dom stoi.", gateway.requests.last().selectedText)
        assertEquals(null, coordinator.state.value.errorMessage)
    }

    @Test fun layoutRevisionBumpsOnceWhenTheVisiblePageIsDone() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        gateway.result = { ContextualPhraseResult("перевод: ${it.selectedText}", "") }
        val gate = CompletableDeferred<Unit>()
        gateway.gate = gate
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(Utf16Range(0, document.text.indexOf("Dom")), document, item, "book")
        runCurrent()
        val before = coordinator.state.value.layoutRevision
        assertEquals(2, coordinator.pendingCount)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, coordinator.state.value.translations.size)
        assertEquals("One re-layout for two sentences", before + 1, coordinator.state.value.layoutRevision)
        // A fresh coordinator restores the cache with one bump.
        val restored = coordinator()
        restored.open(item.id)
        restored.pageVisible(Utf16Range(0, document.text.indexOf("Dom")), document, item, "book")
        advanceUntilIdle()
        assertEquals(1, restored.state.value.layoutRevision)
    }

    /** LIVE-01: the model gets the sentence as it is read, not as the subtitles wrap it. */
    @Test fun aSentenceOfTwoCuesIsAskedForWithoutTheirLineBreaks() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        val document = TranscriptDocument(
            listOf(
                TranscriptSegment(0.0, 5.0, "Mój najlepszy\nprzyjaciel na"),
                TranscriptSegment(5.0, 9.0, "świecie."),
            ),
        )
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(Utf16Range(0, document.text.length), document, item, "book")
        advanceUntilIdle()
        val request = gateway.requests.single()
        assertEquals("Mój najlepszy przyjaciel na świecie.", request.selectedText)
        assertEquals(request.selectedText, request.contextFragment)
        assertEquals(Utf16Range(0, document.text.length), coordinator.state.value.translations.single().range)
    }
}
