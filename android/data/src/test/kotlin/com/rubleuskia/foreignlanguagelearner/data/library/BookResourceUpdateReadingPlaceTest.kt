package com.rubleuskia.foreignlanguagelearner.data.library

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.guestPaths
import com.rubleuskia.foreignlanguagelearner.data.translation.TestEntries
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class BookResourceUpdateReadingPlaceTest {
    @get:Rule val folder = TemporaryFolder()

    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val paths by lazy { guestPaths(folder.root) }
    private val track = LearningTrack(
        id = "001",
        title = "One",
        mediaFilename = "001.wav",
        subtitleFilename = "001.srt",
        duration = 2.0,
        alignmentStatus = TrackAlignmentStatus.ALIGNED,
        lastPosition = 1.5,
        readingCharacterOffset = 40,
    )

    @After
    fun tearDown() = database.close()

    /** The offset of a place counts the characters of the old text of the chapter. */
    @Test
    fun aNewTextOrSynchronizationForgetsThePlaceInAChapterButNotItsAudio() = runBlocking {
        for (action in listOf(BookResourceAction.TEXT, BookResourceAction.SYNCHRONIZATION)) {
            val item = TestEntries.item(language = "en").copy(
                id = UUID.randomUUID(),
                mediaFilename = "",
                transcriptFilename = "text.txt",
                tracks = listOf(track),
            )
            paths.bookDirectory(item.id).mkdirs()
            database.learningItems().upsert(item)
            val transaction = UUID.randomUUID()
            val staged = File(paths.staging(transaction), "book").apply { mkdirs() }
            File(staged, "new.txt").writeText("Another text.")
            val prepared = BookImportService.Prepared(
                transactionID = transaction,
                itemID = item.id,
                title = item.title,
                sourceLanguage = "en",
                tracks = listOf(track.copy(readingCharacterOffset = null)),
                transcriptFilename = "new.txt",
                duration = 2.0,
                stagedBookDirectory = staged,
            )
            val updated = BookResourceUpdateService(database, paths)
                .apply(prepared, item.id, action, item.resourceRevision)
                .tracks.single()
            assertNull("$action", updated.readingCharacterOffset)
            assertEquals("$action", 1.5, updated.lastPosition, 0.0)
        }
    }
}
