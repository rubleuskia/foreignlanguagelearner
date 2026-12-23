package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NoOpLevelChangeSink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SelectionTranslationCoordinatorTest {
    private val database = TestDatabases.inline()
    private val gateway = FakeContextGateway()
    private val translator = FakeTranslator()
    private val item = TestEntries.item()
    private val context = "Powiedział dzień dobry."
    private val preview = SelectionTranslationPreview(
        selectedText = "dzień dobry",
        sourceLanguageCode = "pl",
        context = SelectionContext(context, Utf16Range(11, 11)),
        sourceItemID = item.id,
        sourceTitle = item.title,
        audioRange = 1.0..2.0,
    )

    @After fun close() = database.close()

    private fun TestScope.store() = DictionaryStore(database, null, NoOpLevelChangeSink, this)

    private fun TestScope.coordinator(store: DictionaryStore, queue: DictionaryTranslationCoordinator? = null) =
        SelectionTranslationCoordinator(preview, store, gateway, queue, translator, this)

    @Test fun saveStoresEntryBeforeTranslationAndLateResultFillsIt() = runTest {
        database.learningItems().upsert(item)
        val gate = CompletableDeferred<Unit>()
        gateway.gate = gate
        val coordinator = coordinator(store())
        coordinator.start()
        runCurrent()
        assertEquals(SelectionTranslationStatus.Translating, coordinator.state.value.status)
        coordinator.saveToDictionary()
        val id = coordinator.savedEntryID!!
        val saved = database.dictionaryEntries().get(id)!!
        assertEquals("dzień dobry", saved.text)
        assertEquals(TranslationStatus.PENDING, saved.translationStatus)
        assertEquals(context, saved.contextText)
        assertEquals(11, saved.contextSelectionLocation)
        assertEquals(1.0, saved.audioStart)
        gate.complete(Unit)
        advanceUntilIdle()
        val filled = database.dictionaryEntries().get(id)!!
        assertEquals("перевод", filled.translationText)
        assertEquals(TranslationOrigin.OPEN_AI, filled.translationOrigin)
        assertEquals("объяснение", filled.contextTranslationText)
        assertEquals(SelectionTranslationStatus.Ready, coordinator.state.value.status)
    }

    @Test fun lateResultDoesNotOverwriteTranslationTypedMeanwhile() = runTest {
        database.learningItems().upsert(item)
        val gate = CompletableDeferred<Unit>()
        gateway.gate = gate
        val store = store()
        val coordinator = coordinator(store)
        coordinator.saveToDictionary()
        runCurrent()
        val id = coordinator.savedEntryID!!
        store.saveTranslation(id, "добрый день")
        gate.complete(Unit)
        advanceUntilIdle()
        val stored = database.dictionaryEntries().get(id)!!
        assertEquals("добрый день", stored.translationText)
        assertEquals(TranslationOrigin.MANUAL, stored.translationOrigin)
    }

    @Test fun undoRemovesSavedEntryAndLateResultIsIgnored() = runTest {
        database.learningItems().upsert(item)
        val gate = CompletableDeferred<Unit>()
        gateway.gate = gate
        val coordinator = coordinator(store())
        coordinator.saveToDictionary()
        runCurrent()
        val id = coordinator.savedEntryID!!
        coordinator.undoSave()
        assertNull(coordinator.savedEntryID)
        assertNull(database.dictionaryEntries().get(id))
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(database.dictionaryEntries().get(id))
        assertEquals(0, database.dictionaryEntries().all().size)
    }

    @Test fun contextFailureFallsBackToOnDeviceQueueWhenPackInstalled() = runTest {
        database.learningItems().upsert(item)
        translator.install()
        gateway.failure = ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
        val queue =
            DictionaryTranslationCoordinator(database.dictionaryEntries(), database.learningItems(), translator, this)
        val coordinator = coordinator(store(), queue)
        coordinator.saveToDictionary()
        advanceUntilIdle()
        val stored = database.dictionaryEntries().get(coordinator.savedEntryID!!)!!
        assertEquals("dzień dobry (ru)", stored.translationText)
        assertEquals(TranslationOrigin.APPLE, stored.translationOrigin)
        assertTrue(coordinator.state.value.status is SelectionTranslationStatus.Failed)
        assertEquals(ContextAnalysisError.MISSING_CONFIGURATION, coordinator.state.value.failureCode)
    }

    @Test fun contextFailureWithoutPackMarksNeedsDownload() = runTest {
        database.learningItems().upsert(item)
        gateway.failure = ContextAnalysisException(ContextAnalysisError.NETWORK_UNAVAILABLE)
        val coordinator = coordinator(store())
        coordinator.saveToDictionary()
        advanceUntilIdle()
        assertEquals(
            TranslationStatus.NEEDS_DOWNLOAD,
            database.dictionaryEntries().get(coordinator.savedEntryID!!)?.translationStatus,
        )
    }

    @Test fun emptyDirectTranslationIsRejectedAsInvalidOutput() = runTest {
        database.learningItems().upsert(item)
        gateway.result = { ContextualPhraseResult("", "") }
        val coordinator = coordinator(store())
        coordinator.start()
        advanceUntilIdle()
        assertEquals(ContextAnalysisError.INVALID_OUTPUT, coordinator.state.value.failureCode)
    }
}
