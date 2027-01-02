package com.rubleuskia.foreignlanguagelearner.data.translation

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.premium.ModelRequests
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyIndex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private val pages = FakePageGateway()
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

    private fun TestScope.coordinator() = BookAutoTranslationCoordinator(
        database,
        vocabulary,
        BookTranslationGateways(pages, gateway),
        settings(),
        { unmetered },
        this,
    )

    /** With what the account backend says: its flow never ends, so the coordinator lives in the background scope. */
    private fun TestScope.coordinator(allowance: Flow<PremiumSnapshot?>) = BookAutoTranslationCoordinator(
        database,
        vocabulary,
        BookTranslationGateways(pages, gateway),
        settings(),
        { unmetered },
        backgroundScope,
        allowance,
    )

    private fun answer(checkedAt: Long, remaining: Int) = PremiumSnapshot(
        premium = false,
        freeCatalogBooks = emptyList(),
        checkedAt = checkedAt,
        clock = checkedAt,
        modelRequests = ModelRequests(limit = 100, used = 100 - remaining, remaining = remaining),
    )

    private val firstPage get() = Utf16Range(0, document.text.indexOf("Dom"))

    private val secondPage get() = Utf16Range(
        document.text.indexOf("Dom"),
        document.text.length - document.text.indexOf("Dom"),
    )

    @Test fun translatesVisibleSentencesWithUnknownWordsAndCachesThem() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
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
        // The two sentences of the page went to the model together, and none alone.
        assertEquals(listOf(listOf("Kot śpi.", "Pies biega.")), pages.pages)
        assertEquals(0, gateway.requests.size)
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
        assertEquals(1, pages.pages.size)
    }

    @Test fun pendingJobsBlockManualTurnUntilDone() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        val gate = CompletableDeferred<Unit>()
        pages.gate = gate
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
        assertEquals(0, pages.pages.size)
        pages.failure = ContextAnalysisException(ContextAnalysisError.NETWORK_UNAVAILABLE)
        coordinator.setMode(ParallelTextMode.TAP)
        advanceUntilIdle()
        assertEquals(1, pages.pages.size)
        assertEquals(ContextAnalysisError.NETWORK_UNAVAILABLE.userMessage, coordinator.state.value.errorMessage)
        assertNull(coordinator.state.value.limit)
        pages.failure = null
        coordinator.retry()
        advanceUntilIdle()
        assertEquals(2, pages.pages.size)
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
        val gate = CompletableDeferred<Unit>()
        pages.gate = gate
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
        // The page on screen in one request, the page ahead in another.
        assertEquals(listOf(listOf("Kot śpi.", "Pies biega."), listOf("Dom stoi.")), pages.pages)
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
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.TAP)
        val page = Utf16Range(0, document.text.indexOf("Dom"))
        coordinator.pageVisible(page, document, item, "book", lookahead = listOf(secondPage))
        advanceUntilIdle()
        // "Dom stoi." has no new words: not a candidate on screen, but still translated ahead (`queuePrefetch` on iOS).
        assertEquals(listOf("Kot śpi.", "Pies biega.", "Dom stoi."), pages.sentences)
        assertEquals(3, coordinator.state.value.translations.size)
        // Turning to the second page asks for nothing more.
        coordinator.pageVisible(secondPage, document, item, "book")
        advanceUntilIdle()
        assertEquals(2, pages.pages.size)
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
        assertEquals(listOf("Kot śpi.", "Pies biega."), pages.sentences)
        // Back on Wi‑Fi: a failing prefetch of the next page shows no error.
        unmetered = true
        pages.failure = ContextAnalysisException(ContextAnalysisError.NETWORK_UNAVAILABLE)
        coordinator.pageVisible(
            Utf16Range(0, 8),
            document,
            item,
            "book",
            newVisit = true,
            lookahead = listOf(secondPage),
        )
        advanceUntilIdle()
        assertEquals(listOf("Kot śpi.", "Pies biega.", "Dom stoi."), pages.sentences)
        assertEquals(null, coordinator.state.value.errorMessage)
    }

    @Test fun layoutRevisionBumpsOnceWhenTheVisiblePageIsDone() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        val gate = CompletableDeferred<Unit>()
        pages.gate = gate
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
        assertEquals(listOf(listOf("Mój najlepszy przyjaciel na świecie.")), pages.pages)
        assertEquals(Utf16Range(0, document.text.length), coordinator.state.value.translations.single().range)
    }

    // One request per page (`docs/PARALLEL_TEXT.md` §6)

    private fun book(sentences: List<String>) = TranscriptDocument(
        listOf(TranscriptSegment(0.0, 5.0, sentences.joinToString(" "))),
    )

    @Test fun aPageOfMoreThan24SentencesGoesInSeveralRequests() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        settings().setParallelTextOnlyNewWords(false)
        val sentences = List(30) { "Zdanie ${WORDS[it]}." }
        val document = book(sentences)
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(Utf16Range(0, document.text.length), document, item, "book")
        advanceUntilIdle()
        assertEquals(listOf(sentences.take(24), sentences.drop(24)), pages.pages)
        assertEquals(sentences, coordinator.state.value.translations.map { it.text })
        assertEquals("перевод: ${sentences[29]}", coordinator.state.value.translations.last().translation)
        assertEquals(30, database.sentenceTranslations().countBookSentences())
        assertEquals(0, gateway.requests.size)
    }

    @Test fun aPageOfMoreThan2000UnitsGoesInSeveralRequests() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        settings().setParallelTextOnlyNewWords(false)
        // Four sentences of 600 units: three are 1800, the fourth would make 2400.
        val sentences = List(4) { index -> List(100) { "${WORDS[index]}a" }.joinToString(" ").take(599) + "." }
        val document = book(sentences)
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(Utf16Range(0, document.text.length), document, item, "book")
        advanceUntilIdle()
        assertEquals(listOf(3, 1), pages.pages.map { it.size })
        assertTrue(pages.pages.all { page -> page.sumOf { it.length } <= 2_000 })
        assertEquals(4, coordinator.state.value.translations.size)
    }

    /** A sentence of more than 1400 units cannot be one of a page: it is taken alone, and the others still go together. */
    @Test fun aSentenceThatCannotGoIntoAPageRequestIsAskedAlone() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        settings().setParallelTextOnlyNewWords(false)
        val long = List(300) { "słowo" }.joinToString(" ") + "."
        val document = book(listOf("Kot śpi.", long, "Pies biega."))
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(Utf16Range(0, document.text.length), document, item, "book")
        advanceUntilIdle()
        assertEquals(listOf(listOf("Kot śpi."), listOf("Pies biega.")), pages.pages)
        // Alone it is what it was before the page requests: too long to be asked for at all.
        assertEquals(0, gateway.requests.size)
        assertEquals(listOf("Kot śpi.", "Pies biega."), coordinator.state.value.translations.map { it.text })
        assertEquals(
            "This sentence is too long for automatic translation.",
            coordinator.state.value.errorMessage,
        )
    }

    /** A sentence translated before, in this book or another, costs nothing: only the others are sent. */
    @Test fun aSentenceWithACachedTranslationIsNotSentAgain() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        settings().setParallelTextOnlyNewWords(false)
        val first = coordinator()
        first.open(item.id)
        first.setMode(ParallelTextMode.UNDER)
        first.pageVisible(Utf16Range(0, 8), document, item, "book")
        advanceUntilIdle()
        assertEquals(listOf(listOf("Kot śpi.")), pages.pages)
        first.close()

        val other = TestEntries.item(title = "Other")
        database.learningItems().upsert(other)
        val document = book(listOf("Dom stoi.", "Kot śpi.", "Pies biega."))
        val second = coordinator()
        second.open(other.id)
        second.setMode(ParallelTextMode.UNDER)
        second.pageVisible(Utf16Range(0, document.text.length), document, other, "book")
        advanceUntilIdle()
        assertEquals(listOf(listOf("Kot śpi."), listOf("Dom stoi.", "Pies biega.")), pages.pages)
        assertEquals(
            listOf("перевод: Dom stoi.", "перевод: Kot śpi.", "перевод: Pies biega."),
            second.state.value.translations.map { it.translation },
        )
        assertEquals(3, database.sentenceTranslations().count())
    }

    /** One sentence of the answer may be unusable; the others of the page are kept. */
    @Test fun anEmptyTranslationFailsItsSentenceOnly() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        pages.result = { if (it == "Kot śpi.") " " else "перевод: $it" }
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(firstPage, document, item, "book")
        advanceUntilIdle()
        assertEquals(listOf("Pies biega."), coordinator.state.value.translations.map { it.text })
        assertEquals(ContextAnalysisError.INVALID_OUTPUT.userMessage, coordinator.state.value.errorMessage)
    }

    // When the requests run out (`docs/PARALLEL_TEXT.md`)

    @Test fun theUsedUpFreeRequestsStopTheQueueOfTheBook() = stops(ContextAnalysisError.TRIAL_EXHAUSTED)

    @Test fun theUsedUpMonthStopsTheQueueOfTheBook() = stops(ContextAnalysisError.MONTHLY_LIMIT_REACHED)

    @Test fun theUsedUpAttemptsOfTheDayStopTheQueueOfTheBook() = stops(ContextAnalysisError.DAILY_ATTEMPTS_REACHED)

    @Test fun aRefusedVersionStopsTheQueueOfTheBook() = stops(ContextAnalysisError.UPDATE_REQUIRED)

    private fun stops(error: ContextAnalysisError) = runTest {
        pages.failure = ContextAnalysisException(error)
        database.learningItems().upsert(item)
        vocabulary.start()
        settings().setParallelTextPrefetch(true)
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(firstPage, document, item, "book", lookahead = listOf(secondPage))
        advanceUntilIdle()
        var state = coordinator.state.value
        assertEquals("The page ahead is not asked for", 1, pages.pages.size)
        assertEquals(error, state.limit)
        assertNull("No failure to retry", state.errorMessage)
        assertEquals(0, state.pendingCount)
        assertFalse(coordinator.blocksManualTurn)
        // Neither "Retry" nor the next page asks again.
        coordinator.retry()
        coordinator.pageVisible(secondPage, document, item, "book", newVisit = true)
        advanceUntilIdle()
        state = coordinator.state.value
        assertEquals(1, pages.pages.size)
        assertEquals(error, state.limit)
        // Opening the book again is another try.
        pages.failure = null
        coordinator.close()
        coordinator.open(item.id)
        coordinator.pageVisible(secondPage, document, item, "book")
        advanceUntilIdle()
        assertEquals(listOf("Dom stoi."), pages.pages.last())
        assertNull(coordinator.state.value.limit)
        assertEquals(listOf("Dom stoi."), coordinator.state.value.translations.map { it.text })
    }

    @Test fun pagesAheadStopSilentlyAndTheNextPageSaysWhy() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        settings().setParallelTextPrefetch(true)
        pages.failure = ContextAnalysisException(ContextAnalysisError.MONTHLY_LIMIT_REACHED)
        pages.answeredFirst = 1
        val coordinator = coordinator()
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(firstPage, document, item, "book", lookahead = listOf(secondPage))
        advanceUntilIdle()
        assertEquals(2, pages.pages.size)
        assertEquals(2, coordinator.state.value.translations.size)
        assertNull("The page on screen has its translations", coordinator.state.value.limit)
        assertNull(coordinator.state.value.errorMessage)
        coordinator.pageVisible(secondPage, document, item, "book", newVisit = true)
        advanceUntilIdle()
        assertEquals(ContextAnalysisError.MONTHLY_LIMIT_REACHED, coordinator.state.value.limit)
        assertEquals("Nothing more was asked", 2, pages.pages.size)
        // A page that is translated already shows no limit.
        coordinator.pageVisible(firstPage, document, item, "book", newVisit = true)
        advanceUntilIdle()
        assertNull(coordinator.state.value.limit)
    }

    /** The coordinator works in the background scope here, whose tasks `runCurrent` runs and `advanceUntilIdle` does not. */
    @Test fun aNewerAnswerWithRequestsLeftStartsTheQueueAgain() = runTest {
        database.learningItems().upsert(item)
        vocabulary.start()
        val allowance = MutableStateFlow<PremiumSnapshot?>(answer(checkedAt = 100, remaining = 2))
        pages.failure = ContextAnalysisException(ContextAnalysisError.TRIAL_EXHAUSTED)
        val coordinator = coordinator(allowance)
        coordinator.open(item.id)
        coordinator.setMode(ParallelTextMode.UNDER)
        coordinator.pageVisible(firstPage, document, item, "book")
        runCurrent()
        assertEquals(ContextAnalysisError.TRIAL_EXHAUSTED, coordinator.state.value.limit)
        pages.failure = null
        // The same answer read again (only the clock moved) and a newer one without requests change nothing.
        allowance.value = answer(checkedAt = 100, remaining = 2).seenAt(150)
        runCurrent()
        allowance.value = answer(checkedAt = 200, remaining = 0)
        runCurrent()
        assertEquals(1, pages.pages.size)
        assertEquals(ContextAnalysisError.TRIAL_EXHAUSTED, coordinator.state.value.limit)
        // Premium was bought, or a new month began.
        allowance.value = answer(checkedAt = 300, remaining = 5000)
        runCurrent()
        assertEquals(2, pages.pages.size)
        assertNull(coordinator.state.value.limit)
        assertEquals(listOf("Kot śpi.", "Pies biega."), coordinator.state.value.translations.map { it.text })
    }

    private companion object {
        /** Thirty different words, so that every sentence is another one. */
        val WORDS = listOf(
            "pierwsze", "drugie", "trzecie", "czwarte", "piąte", "szóste", "siódme", "ósme", "dziewiąte", "dziesiąte",
            "jedenaste", "dwunaste", "trzynaste", "czternaste", "piętnaste", "szesnaste", "siedemnaste", "osiemnaste",
            "dziewiętnaste", "dwudzieste", "białe", "czarne", "zielone", "czerwone", "żółte", "niebieskie", "szare",
            "brązowe", "różowe", "złote",
        )
    }
}
