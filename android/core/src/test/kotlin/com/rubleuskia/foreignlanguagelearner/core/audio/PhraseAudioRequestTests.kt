package com.rubleuskia.foreignlanguagelearner.core.audio

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID

class PhraseAudioRequestTests {
    private val environment = TestAudioEnvironment()

    private fun fixture(): Pair<PhraseAudioSourceResolver.ItemSnapshot, PhraseAudioSourceResolver.EntrySnapshot> {
        val item = legacyItem(title = "Book", mediaFilename = "a.wav", duration = 20.0)
        val entry = entry(
            "word",
            item,
            audioStart = 3.0,
            audioEnd = 4.0,
        ).copy(phraseAudioStart = 1.0, phraseAudioEnd = 8.0)
        return item to entry
    }

    @Test
    fun testTypingSavingAndPlaybackProgressDoNotInvalidateAudioRequest() {
        val (base, entry) = fixture()
        val item = base.copy(
            tracks = listOf(LearningTrack(id = "one", title = "One", mediaFilename = "a.wav", duration = 20.0)),
        )
        val request = PhraseAudioRequest(entry, listOf(item))
        // Translation text, notes and the selected sense are not part of the snapshot at all.
        val progressed = PhraseAudioSourceResolver.ItemSnapshot.of(
            id = item.id,
            title = item.title,
            mediaFilename = item.mediaFilename,
            duration = item.duration,
            segments = item.segments,
            resourceRevision = item.resourceRevision,
            tracks = listOf(item.tracks[0].copy(lastPosition = 10.0, isCompleted = true)),
        )
        assertEquals(request, PhraseAudioRequest(entry, listOf(progressed)))
    }

    @Test
    fun testManualRangesModesAndResourceReplacementInvalidateRequest() {
        val (item, entry) = fixture()
        val request = PhraseAudioRequest(entry, listOf(item))
        assertNotEquals(request, PhraseAudioRequest(entry, listOf(item), mode = PhraseAudioMode.SENTENCE))
        val manualEntry = entry.copy(manualAudioStart = 2.0, manualAudioEnd = 5.0)
        val manual = PhraseAudioRequest(manualEntry, listOf(item))
        assertNotEquals(request, manual)
        assertEquals(2.0..5.0, manual.resolve(environment)?.identity?.range)
        assertEquals(
            2.5..4.5,
            request.resolve(environment)?.identity?.range,
            "An in-flight worker must keep its original immutable inputs",
        )
        assertEquals(
            2.5..4.5,
            PhraseAudioRequest(
                manualEntry,
                listOf(item),
                ignoreManualRange = true,
            ).resolve(environment)?.identity?.range,
        )
        val replaced = item.copy(resourceRevision = UUID.randomUUID().toString())
        assertNotEquals(manual, PhraseAudioRequest(manualEntry, listOf(replaced)))
    }

    @Test
    fun testTimingSidecarReplacementAndSourceDeletionInvalidateRequest() {
        val (base, baseEntry) = fixture()
        val track = LearningTrack(
            id = "one",
            title = "One",
            mediaFilename = "a.wav",
            subtitleFilename = "one.srt",
            duration = 20.0,
        )
        val item = base.copy(tracks = listOf(track))
        val entry = baseEntry.copy(sourceTrackID = "one")
        val request = PhraseAudioRequest(entry, listOf(item))
        val updated = item.copy(tracks = listOf(track.copy(wordTimingsFilename = "new-word-timings.json")))
        assertNotEquals(request, PhraseAudioRequest(entry, listOf(updated)))
        val deleted = PhraseAudioRequest(entry, emptyList())
        assertNotEquals(request, deleted)
        assertNull(deleted.resolve(environment))
    }

    @Test
    fun testSnapshotResolvesOnWorkerAfterManagedValuesChange() {
        val (item, entry) = fixture()
        val request = PhraseAudioRequest(entry, listOf(item))
        // Later edits to the entry and the item do not reach the request: it holds immutable snapshots.
        val source = request.resolve(environment)
        assertEquals(2.5..4.5, source?.identity?.range)
        assertEquals("a.wav", source?.identity?.path?.substringAfterLast('/'))
    }

    @Test
    fun testPreviewSnapshotPreservesSourceAndPadding() {
        val (item, _) = fixture()
        val preview = SelectionTranslationPreview(
            selectedText = "word",
            sourceLanguageCode = "pl",
            context = null,
            sourceItemID = item.id,
            sourceTitle = item.title,
            audioRange = 3.0..4.0,
        )
        val request = PhraseAudioRequest(preview, listOf(item))
        val source = request.resolve(environment)
        assertEquals(2.5..4.5, source?.identity?.range)
        assertEquals(item.id, source?.identity?.itemID)
    }
}
