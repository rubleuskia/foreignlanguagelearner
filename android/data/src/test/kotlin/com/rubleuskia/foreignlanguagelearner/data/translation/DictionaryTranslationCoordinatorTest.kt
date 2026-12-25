package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DictionaryTranslationCoordinatorTest {
    private val database = TestDatabases.inline()
    private val translator = FakeTranslator()
    private val item = TestEntries.item()

    @After fun close() = database.close()

    private fun kotlinx.coroutines.test.TestScope.coordinator() =
        DictionaryTranslationCoordinator(database.dictionaryEntries(), database.learningItems(), translator, this)

    @Test fun translatesQueuedEntriesInOrderOneAtATime() = runTest {
        translator.install()
        database.learningItems().upsert(item)
        val first = TestEntries.entry("dzień dobry", item)
        val second = TestEntries.entry("do widzenia", item)
        database.dictionaryEntries().upsert(listOf(first, second))
        val gate = CompletableDeferred<Unit>()
        translator.gate = gate
        val coordinator = coordinator()
        coordinator.enqueue(first)
        coordinator.enqueue(second)
        coordinator.enqueue(second)
        runCurrent()
        assertEquals(first.id, coordinator.currentJob.value?.id)
        assertEquals(listOf(second.id), coordinator.queuedIDs())
        assertEquals(TranslationStatus.TRANSLATING, database.dictionaryEntries().get(first.id)?.translationStatus)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("dzień dobry", "do widzenia"), translator.translated)
        val stored = database.dictionaryEntries().get(first.id)!!
        assertEquals("dzień dobry (ru)", stored.translationText)
        assertEquals(TranslationStatus.READY, stored.translationStatus)
        assertEquals(TranslationOrigin.APPLE, stored.translationOrigin)
        assertNull(coordinator.currentJob.value)
    }

    @Test fun missingPackMarksNeedsDownloadWithoutDownloading() = runTest {
        database.learningItems().upsert(item)
        val entry = TestEntries.entry("kot", item)
        database.dictionaryEntries().upsert(entry)
        coordinator().enqueue(entry)
        advanceUntilIdle()
        assertEquals(TranslationStatus.NEEDS_DOWNLOAD, database.dictionaryEntries().get(entry.id)?.translationStatus)
        assertEquals(emptyList<String>(), translator.translated)
    }

    @Test fun installedPackRetriesEveryEntryOfThePairWaitingForIt() = runTest {
        database.learningItems().upsert(item)
        val first = TestEntries.entry("kot", item)
        val second = TestEntries.entry("pies", item)
        val other = TestEntries.entry("Hund", TestEntries.item(language = "de"))
        val typed = TestEntries.entry("dom", item).copy(
            translationText = "дом",
            translationOriginRaw = TranslationOrigin.MANUAL.rawValue,
            translationStatusRaw = TranslationStatus.READY.rawValue,
        )
        database.dictionaryEntries().upsert(listOf(first, second, other, typed))
        val coordinator = coordinator()
        coordinator.enqueue(first)
        coordinator.enqueue(second)
        coordinator.enqueue(other)
        advanceUntilIdle()
        assertEquals(TranslationStatus.NEEDS_DOWNLOAD, database.dictionaryEntries().get(first.id)?.translationStatus)
        assertEquals(TranslationStatus.NEEDS_DOWNLOAD, database.dictionaryEntries().get(second.id)?.translationStatus)

        translator.install()
        coordinator.languagePackInstalled("pl-PL", "ru")
        advanceUntilIdle()
        assertEquals(setOf("kot", "pies"), translator.translated.toSet())
        assertEquals(TranslationStatus.READY, database.dictionaryEntries().get(first.id)?.translationStatus)
        assertEquals(TranslationStatus.READY, database.dictionaryEntries().get(second.id)?.translationStatus)
        assertEquals(first.translationRevision + 1, database.dictionaryEntries().get(first.id)?.translationRevision)
        assertEquals(TranslationStatus.NEEDS_DOWNLOAD, database.dictionaryEntries().get(other.id)?.translationStatus)
        assertEquals("дом", database.dictionaryEntries().get(typed.id)?.translationText)
    }

    @Test fun failureStoresCodeAndRetryRequeues() = runTest {
        translator.install()
        database.learningItems().upsert(item)
        val entry = TestEntries.entry("kot", item)
        database.dictionaryEntries().upsert(entry)
        translator.failure = TranslationUnavailable(TranslationUnavailable.Reason.FAILED)
        val coordinator = coordinator()
        coordinator.enqueue(entry)
        advanceUntilIdle()
        val failed = database.dictionaryEntries().get(entry.id)!!
        assertEquals(TranslationStatus.FAILED, failed.translationStatus)
        assertEquals("translationFailed", failed.translationErrorCode)
        translator.failure = null
        coordinator.retry(failed)
        advanceUntilIdle()
        val ready = database.dictionaryEntries().get(entry.id)!!
        assertEquals(TranslationStatus.READY, ready.translationStatus)
        assertEquals(failed.translationRevision + 1, ready.translationRevision)
        assertNull(ready.translationErrorCode)
    }

    @Test fun manualTranslationTypedDuringJobIsNeverOverwritten() = runTest {
        translator.install()
        database.learningItems().upsert(item)
        val entry = TestEntries.entry("kot", item)
        database.dictionaryEntries().upsert(entry)
        val gate = CompletableDeferred<Unit>()
        translator.gate = gate
        coordinator().enqueue(entry)
        runCurrent()
        val typed = database.dictionaryEntries().get(entry.id)!!.copy(
            translationText = "кошка",
            translationOriginRaw = TranslationOrigin.MANUAL.rawValue,
            translationStatusRaw = TranslationStatus.READY.rawValue,
        )
        database.dictionaryEntries().upsert(typed)
        gate.complete(Unit)
        advanceUntilIdle()
        val stored = database.dictionaryEntries().get(entry.id)!!
        assertEquals("кошка", stored.translationText)
        assertEquals(TranslationOrigin.MANUAL, stored.translationOrigin)
    }

    @Test fun recoverRequeuesPendingAndInterruptedEntriesAndSkipsUserOwnedOnes() = runTest {
        translator.install()
        translator.unsupported.add("xx>ru")
        database.learningItems().upsert(item)
        val pending = TestEntries.entry("pies", item)
        val interrupted = TestEntries.entry(
            "kot",
            item,
        ).copy(translationStatusRaw = TranslationStatus.TRANSLATING.rawValue)
        val imported = TestEntries.entry("dom", item).copy(
            translationText = "дом",
            translationOriginRaw = TranslationOrigin.IMPORTED.rawValue,
            translationStatusRaw = TranslationStatus.READY.rawValue,
        )
        val foreign = TestEntries.entry("zz", TestEntries.item(language = "xx"))
        database.dictionaryEntries().upsert(listOf(pending, interrupted, imported, foreign))
        val coordinator = coordinator()
        coordinator.recover()
        coordinator.recover()
        advanceUntilIdle()
        assertEquals(setOf("pies", "kot"), translator.translated.toSet())
        assertEquals(TranslationStatus.READY, database.dictionaryEntries().get(interrupted.id)?.translationStatus)
        assertEquals(item.id, database.dictionaryEntries().get(pending.id)?.localSourceItemID)
        assertEquals("дом", database.dictionaryEntries().get(imported.id)?.translationText)
        assertEquals(TranslationStatus.UNSUPPORTED, database.dictionaryEntries().get(foreign.id)?.translationStatus)
    }

    /** R4-AND1-01: the profile may come from another device, and a later version of the engine may know more pairs. */
    @Test fun recoverAsksThisDeviceAgainAboutPhrasesItCouldNotTranslate() = runTest {
        translator.install()
        translator.unsupported.add("xx>ru")
        database.learningItems().upsert(item)
        val unsupported = TestEntries.entry("pies", item).copy(
            translationStatusRaw = TranslationStatus.UNSUPPORTED.rawValue,
            translationErrorCode = TranslationUnavailable.Reason.UNSUPPORTED_PAIR.code,
        )
        val waiting = TestEntries.entry("kot", item).copy(
            translationStatusRaw = TranslationStatus.NEEDS_DOWNLOAD.rawValue,
        )
        val foreign = TestEntries.entry("zz", TestEntries.item(language = "xx")).copy(
            translationStatusRaw = TranslationStatus.UNSUPPORTED.rawValue,
        )
        val german = TestEntries.entry("Hund", TestEntries.item(language = "de")).copy(
            translationStatusRaw = TranslationStatus.UNSUPPORTED.rawValue,
        )
        val failed = TestEntries.entry("dom", item).copy(translationStatusRaw = TranslationStatus.FAILED.rawValue)
        database.dictionaryEntries().upsert(listOf(unsupported, waiting, foreign, german, failed))

        coordinator().recover()
        advanceUntilIdle()

        suspend fun stored(entry: DictionaryEntryEntity) = database.dictionaryEntries().get(entry.id)!!
        assertEquals("pies (ru)", stored(unsupported).translationText)
        assertNull(stored(unsupported).translationErrorCode)
        assertEquals("kot (ru)", stored(waiting).translationText)
        assertEquals(TranslationStatus.UNSUPPORTED, stored(foreign).translationStatus)
        assertEquals(TranslationStatus.NEEDS_DOWNLOAD, stored(german).translationStatus)
        // A failed phrase has its own "Retry translation" button.
        assertEquals(TranslationStatus.FAILED, stored(failed).translationStatus)
    }

    /** R4-AND1-01: a downloaded pack leaves no phrase of its pair behind, whatever happened to it before. */
    @Test fun installedPackTranslatesPhrasesThatWereUnsupportedOrFailed() = runTest {
        database.learningItems().upsert(item)
        val statuses = listOf("pies" to TranslationStatus.UNSUPPORTED, "kot" to TranslationStatus.FAILED)
        val entries = statuses.map { (text, status) ->
            TestEntries.entry(text, item).copy(translationStatusRaw = status.rawValue)
        }
        database.dictionaryEntries().upsert(entries)

        translator.install()
        coordinator().languagePackInstalled("pl", "ru")
        advanceUntilIdle()

        assertEquals(setOf("pies", "kot"), translator.translated.toSet())
        for (entry in entries) {
            assertEquals(TranslationStatus.READY, database.dictionaryEntries().get(entry.id)?.translationStatus)
        }
    }

    private fun translated(origin: TranslationOrigin) = TestEntries.entry("kot", item).copy(
        translationText = "старый",
        translationOriginRaw = origin.rawValue,
        translationStatusRaw = TranslationStatus.READY.rawValue,
    )

    @Test fun forceReplacesATranslationWhenTheNewOneIsThere() = runTest {
        translator.install()
        database.learningItems().upsert(item)
        for (origin in listOf(TranslationOrigin.APPLE, TranslationOrigin.MANUAL, TranslationOrigin.IMPORTED)) {
            val ready = translated(origin)
            database.dictionaryEntries().upsert(ready)
            val gate = CompletableDeferred<Unit>()
            translator.gate = gate
            val coordinator = coordinator()
            coordinator.force(ready)
            runCurrent()
            val kept = database.dictionaryEntries().get(ready.id)!!
            assertEquals("старый", kept.translationText)
            assertEquals("The phrase stays in practice", TranslationStatus.READY, kept.translationStatus)
            assertEquals(TranslationStatus.TRANSLATING, coordinator.replacements.value[ready.id])
            gate.complete(Unit)
            advanceUntilIdle()
            val stored = database.dictionaryEntries().get(ready.id)!!
            assertEquals("kot (ru)", stored.translationText)
            assertEquals(TranslationOrigin.APPLE, stored.translationOrigin)
            assertEquals(ready.translationRevision + 1, stored.translationRevision)
            assertEquals(emptyMap<Any, Any>(), coordinator.replacements.value)
        }
    }

    /** R5-IOS2-02: without a pack the old translation was gone and no new one could come. */
    @Test fun forceKeepsTheTranslationWithoutANewOne() = runTest {
        database.learningItems().upsert(item)
        val entry = translated(TranslationOrigin.MANUAL)
        database.dictionaryEntries().upsert(entry)
        val ready = database.dictionaryEntries().get(entry.id)!!
        val coordinator = coordinator()
        coordinator.force(ready)
        advanceUntilIdle()
        val kept = ready.copy(translationRevision = ready.translationRevision + 1)
        assertEquals(kept, database.dictionaryEntries().get(ready.id))
        assertEquals(TranslationStatus.NEEDS_DOWNLOAD, coordinator.replacements.value[ready.id])

        // The pack arrives: the learner asked for a new translation, so this entry gets one too.
        translator.install()
        coordinator.languagePackInstalled("pl", "ru")
        advanceUntilIdle()
        assertEquals("kot (ru)", database.dictionaryEntries().get(ready.id)?.translationText)
    }

    @Test fun theReasonOfAFailedReplacementIsForgottenOnTheNextVisitAndAfterAnEdit() = runTest {
        database.learningItems().upsert(item)
        val ready = translated(TranslationOrigin.MANUAL)
        database.dictionaryEntries().upsert(ready)
        val coordinator = coordinator()
        val ways = listOf<suspend () -> Unit>(
            { coordinator.forgetFailedReplacement(ready.id) },
            { coordinator.cancel(ready.id) },
        )
        for (forget in ways) {
            coordinator.force(database.dictionaryEntries().get(ready.id)!!)
            advanceUntilIdle()
            assertEquals(setOf(ready.id), coordinator.replacements.value.keys)
            forget()
            assertEquals(emptyMap<Any, Any>(), coordinator.replacements.value)
        }
    }
}
