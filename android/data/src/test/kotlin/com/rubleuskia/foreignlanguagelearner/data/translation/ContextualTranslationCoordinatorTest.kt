package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NoOpLevelChangeSink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ContextualTranslationCoordinatorTest {
    private val database = TestDatabases.inline()
    private val gateway = FakeContextGateway()
    private val item = TestEntries.item()

    @After fun close() = database.close()

    @Test fun storesContextResultAndReportsSetupFailures() = runTest {
        database.learningItems().upsert(item)
        val entry = TestEntries.entry("dzień dobry", item, "Powiedział dzień dobry.")
        database.dictionaryEntries().upsert(entry)
        val store = DictionaryStore(database, null, NoOpLevelChangeSink, this)
        val coordinator = ContextualTranslationCoordinator(store, gateway, this)
        coordinator.translateContext(entry)
        advanceUntilIdle()
        val stored = database.dictionaryEntries().get(entry.id)!!
        assertEquals("перевод", stored.contextSelectedTranslationText)
        assertEquals("объяснение", stored.contextTranslationText)
        assertEquals(entry.contextAnalysisRevision + 1, stored.contextAnalysisRevision)
        assertEquals(ContextualTranslationStatus.Idle, coordinator.status.value)
        gateway.failure = ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
        coordinator.translateContext(stored)
        advanceUntilIdle()
        assertTrue(coordinator.status.value is ContextualTranslationStatus.Failed)
        assertTrue(coordinator.needsSetup)
        coordinator.clearError()
        assertEquals(ContextualTranslationStatus.Idle, coordinator.status.value)
    }

    @Test fun entryWithoutContextFailsUnlessPhraseFallbackAllowed() = runTest {
        database.learningItems().upsert(item)
        val entry = TestEntries.entry("kot", item)
        database.dictionaryEntries().upsert(entry)
        val store = DictionaryStore(database, null, NoOpLevelChangeSink, this)
        val coordinator = ContextualTranslationCoordinator(store, gateway, this)
        coordinator.translateContext(entry)
        assertEquals(
            ContextualTranslationStatus.Failed(ContextualTranslationCoordinator.NO_SENTENCE_MESSAGE),
            coordinator.status.value,
        )
        coordinator.translateContext(entry, allowPhraseFallback = true)
        advanceUntilIdle()
        assertEquals("перевод", database.dictionaryEntries().get(entry.id)?.contextSelectedTranslationText)
    }
}
