package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyIndex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    @After fun close() = database.close()

    private fun TestScope.coordinator() =
        BookAutoTranslationCoordinator(database, vocabulary, gateway, BookAutoTranslationSession(), this)

    @Test fun translatesVisibleSentencesWithUnknownWordsAndCachesThem() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        gateway.result = { ContextualPhraseResult("перевод: ${it.selectedText}", "") }
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setEnabled(true)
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
        restored.setEnabled(true)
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
        coordinator.setEnabled(true)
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
        gateway.failure = com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException(
            com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError.NETWORK_UNAVAILABLE,
        )
        coordinator.setEnabled(true)
        advanceUntilIdle()
        assertEquals(1, gateway.requests.size)
        assertEquals(
            com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError.NETWORK_UNAVAILABLE.userMessage,
            coordinator.state.value.errorMessage,
        )
        gateway.failure = null
        coordinator.retry()
        advanceUntilIdle()
        assertEquals(2, gateway.requests.size)
        assertEquals(1, coordinator.state.value.translations.size)
    }
}
