package com.rubleuskia.foreignlanguagelearner.data.dictionary

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.translation.TestDatabases
import com.rubleuskia.foreignlanguagelearner.data.translation.TestEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DictionaryStoreTest {
    private val database = TestDatabases.inline()
    private val item = TestEntries.item()
    private val levelChanges = ArrayList<Triple<DictionaryEntryEntity, Int, String>>()

    @After fun close() = database.close()

    private fun TestScope.store() = DictionaryStore(
        database,
        null,
        { entry, from, origin -> levelChanges.add(Triple(entry, from, origin)) },
        this,
    )

    @Test fun addFromSelectionStoresSelectionContextAudioAndDetectsDuplicates() = runTest {
        database.learningItems().upsert(item)
        val store = store()
        val preview = SelectionTranslationPreview(
            selectedText = "  Dzień   dobry ",
            sourceLanguageCode = "pl",
            context = SelectionContext("Powiedział dzień dobry.", Utf16Range(11, 11)),
            sourceItemID = item.id,
            sourceTitle = item.title,
            audioRange = 1.0..2.0,
            phraseAudioRange = 0.5..3.0,
            sourceTrackID = "track-1",
            segmentIndex = 3,
        )
        val entry = store.addFromSelection(preview)
        assertEquals("Dzień dobry", entry.text)
        assertEquals(TranslationStatus.PENDING, entry.translationStatus)
        assertEquals(11, entry.contextSelectionLocation)
        assertEquals(11, entry.contextSelectionLength)
        assertEquals(1.0, entry.audioStart)
        assertEquals(2.0, entry.audioEnd)
        assertEquals(0.5, entry.phraseAudioStart)
        assertEquals("track-1", entry.sourceTrackID)
        assertEquals(3, entry.segmentIndex)
        assertEquals(item.id, entry.localSourceItemID)
        assertEquals(entry.id, store.existing(" Dzień  dobry", "pl-PL")?.id)
        assertNull(store.existing("Dzień dobry", "en"))
    }

    @Test fun scheduledDeletionCommitsAfterWindowUnlessUndone() = runTest {
        database.learningItems().upsert(item)
        val store = store()
        val entry = TestEntries.entry("kot", item)
        database.dictionaryEntries().upsert(entry)
        store.scheduleDeletion(entry)
        assertEquals(setOf(entry.id), store.pendingDeletion.value?.ids)
        store.undoDeletion()
        advanceTimeBy(DictionaryStore.UNDO_WINDOW_MILLIS + 1)
        runCurrent()
        assertNotNull(database.dictionaryEntries().get(entry.id))
        assertNull(store.pendingDeletion.value)
        store.scheduleDeletion(entry)
        advanceTimeBy(DictionaryStore.UNDO_WINDOW_MILLIS + 1)
        runCurrent()
        assertNull(database.dictionaryEntries().get(entry.id))
        assertNull(store.pendingDeletion.value)
    }

    /** R4-PAR-02: the account changes within the undo window, and the profile closes as soon as the screen has gone. */
    @Test fun aProfileThatClosesWaitsForTheDeletionTheScreenLeftBehind() = runTest {
        database.learningItems().upsert(item)
        val profile = CoroutineScope(coroutineContext + SupervisorJob())
        val store = DictionaryStore(database, null, { _, _, _ -> }, profile)
        val entry = TestEntries.entry("kot", item)
        database.dictionaryEntries().upsert(entry)
        store.scheduleDeletion(entry)

        store.commitPendingDeletionLater()
        profile.coroutineContext.job.cancelAndJoin()

        assertNull(database.dictionaryEntries().get(entry.id))
    }

    @Test fun levelChangesStampTimeAndReachTheSink() = runTest {
        database.learningItems().upsert(item)
        val store = store()
        val entry = TestEntries.entry("kot", item)
        database.dictionaryEntries().upsert(entry)
        val promoted = store.promote(entry.id)!!
        assertEquals(2, promoted.learningLevel)
        assertNotNull(promoted.levelChangedAt)
        assertEquals(4, store.setLevel(entry.id, 4)?.learningLevel)
        assertEquals(4, store.setLevel(entry.id, 9)?.learningLevel)
        assertEquals(3, store.demote(entry.id)?.learningLevel)
        assertEquals(listOf(1, 2, 4), levelChanges.map { it.second })
        assertEquals(listOf(2, 4, 3), levelChanges.map { it.first.learningLevel })
    }

    @Test fun manualTranslationNotesAndAudioBoundsAreStored() = runTest {
        database.learningItems().upsert(item)
        val store = store()
        val entry = TestEntries.entry("kot", item)
        database.dictionaryEntries().upsert(entry)
        val translated = store.saveTranslation(entry.id, " кошка ")!!
        assertEquals("кошка", translated.translationText)
        assertEquals(TranslationOrigin.MANUAL, translated.translationOrigin)
        assertEquals(TranslationStatus.READY, translated.translationStatus)
        assertEquals(entry.translationRevision + 1, translated.translationRevision)
        assertEquals("кошка", store.saveTranslation(entry.id, "   ")?.translationText)
        val noted = store.saveInterpretation(entry.id, sense = " домашний кот ", note = "")!!
        assertEquals("домашний кот", noted.selectedSenseText)
        assertNull(noted.userNote)
        val bounded = store.saveManualAudioBounds(
            entry.id,
            PhraseAudioMode.SENTENCE,
            PhraseAudioBoundaryRules.Bounds(1.5, 4.0),
        )!!
        assertEquals(1.5, bounded.manualPhraseAudioStart)
        assertEquals(4.0, bounded.manualPhraseAudioEnd)
        assertNull(bounded.manualAudioStart)
        val reset = store.saveManualAudioBounds(entry.id, PhraseAudioMode.SENTENCE, null)!!
        assertNull(reset.manualPhraseAudioStart)
    }
}
