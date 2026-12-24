package com.rubleuskia.foreignlanguagelearner.data.playback

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.playback.book.PlaybackPositionSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class RoomPlaybackPositionStoreTest {
    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val store = RoomPlaybackPositionStore { it(database) }
    private val progress = ReadingProgressStore { it(database) }
    private val book = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Book",
        mediaKind = "audio",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 30.0,
        tracks = listOf(
            LearningTrack(id = "t1", title = "One", mediaFilename = "01.mp3", duration = 10.0),
            LearningTrack(id = "t2", title = "Two", mediaFilename = "02.mp3", duration = 20.0, isCompleted = true),
        ),
        readingCharacterOffset = 7,
    )

    @After
    fun close() = database.close()

    @Test
    fun saveWritesTheActiveTrackTheGlobalPositionAndEveryTrackPosition() = runTest {
        database.learningItems().upsert(book)
        store.save(book.id, PlaybackPositionSnapshot("t2", 15.0, mapOf("t1" to 10.0, "t2" to 5.0)))
        val saved = database.learningItems().get(book.id)!!
        assertEquals("t2", saved.lastTrackID)
        assertEquals(15.0, saved.lastPosition, 0.0)
        assertEquals(listOf(10.0, 5.0), saved.tracks.map { it.lastPosition })
        // Completion and the reading offset are not the snapshot's business.
        assertEquals(listOf(false, true), saved.tracks.map { it.isCompleted })
        assertEquals(7, saved.readingCharacterOffset)
    }

    @Test
    fun positionsAreClampedAndUnknownTracksKeepTheStoredTrack() = runTest {
        database.learningItems().upsert(book.copy(lastTrackID = "t1"))
        store.save(book.id, PlaybackPositionSnapshot("gone", 3.0, mapOf("t1" to 99.0)))
        val saved = database.learningItems().get(book.id)!!
        assertEquals("t1", saved.lastTrackID)
        assertEquals(10.0, saved.tracks[0].lastPosition, 0.0)
        assertEquals(3.0, saved.lastPosition, 0.0)
    }

    @Test
    fun legacyItemsKeepOnlyTheGlobalPosition() = runTest {
        val legacy = book.copy(id = UUID.randomUUID(), tracks = emptyList(), mediaFilename = "media.mp3")
        database.learningItems().upsert(legacy)
        store.save(legacy.id, PlaybackPositionSnapshot("legacy", 12.5, mapOf("legacy" to 12.5)))
        val saved = database.learningItems().get(legacy.id)!!
        assertNull(saved.lastTrackID)
        assertEquals(12.5, saved.lastPosition, 0.0)
    }

    @Test
    fun missingItemsAreIgnored() = runTest {
        store.save(UUID.randomUUID(), PlaybackPositionSnapshot("t1", 1.0, emptyMap()))
        progress.saveReadingOffset(UUID.randomUUID(), 5)
        assertEquals(0, database.learningItems().all().size)
    }

    @Test
    fun readingOffsetIsStoredWithoutTouchingPlayback() = runTest {
        database.learningItems().upsert(book.copy(lastTrackID = "t2", lastPosition = 15.0))
        progress.saveReadingOffset(book.id, 1234)
        val saved = database.learningItems().get(book.id)!!
        assertEquals(1234, saved.readingCharacterOffset)
        assertEquals("t2", saved.lastTrackID)
        assertEquals(15.0, saved.lastPosition, 0.0)
    }

    @Test
    fun aChaptersPlaceIsStoredOnItsTrackAndRemovedWhenItFollowsTheAudio() = runTest {
        database.learningItems().upsert(book)
        progress.saveChapterOffset(book.id, "t2", 321)
        val saved = database.learningItems().get(book.id)!!
        assertEquals(listOf(null, 321), saved.tracks.map { it.readingCharacterOffset })
        assertEquals(7, saved.readingCharacterOffset)
        progress.saveChapterOffset(book.id, "t2", null)
        assertEquals(book.tracks, database.learningItems().get(book.id)!!.tracks)
    }
}
