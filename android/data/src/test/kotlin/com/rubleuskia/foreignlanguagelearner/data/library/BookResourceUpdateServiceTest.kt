package com.rubleuskia.foreignlanguagelearner.data.library

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileClosedException
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.FakeMediaProbe
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportDecision
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.importing.LibraryBookImporter
import com.rubleuskia.foreignlanguagelearner.data.importing.MediaImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.guestPaths
import com.rubleuskia.foreignlanguagelearner.data.translation.TestEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

/** What an update of an existing book may touch, and what a refused update leaves for the next attempt. */
@RunWith(RobolectricTestRunner::class)
class BookResourceUpdateServiceTest {
    @get:Rule val folder = TemporaryFolder()

    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val paths by lazy { guestPaths(folder.root) }
    private val probe = FakeMediaProbe()
    private val profile = CoroutineScope(SupervisorJob())
    private val service by lazy { BookImportService(paths, probe, availableBytes = { Long.MAX_VALUE / 2 }) }
    private val importer by lazy {
        LibraryBookImporter(
            database,
            paths,
            service,
            MediaImportService(paths, probe),
            BookResourceUpdateService(database, paths),
            profile,
        )
    }

    @After fun close() = database.close()

    private fun source(name: String, content: String): ImportSource =
        ImportSource.of(folder.newFile(name).apply { writeText(content) })

    private suspend fun add(item: LearningItemEntity, text: String): LearningItemEntity {
        paths.bookDirectory(item.id).mkdirs()
        File(paths.bookDirectory(item.id), item.transcriptFilename).writeText(text)
        database.learningItems().upsert(item)
        return checkNotNull(database.learningItems().get(item.id))
    }

    private suspend fun decision(preview: BookImportService.Preview) = ImportDecision(
        preview = preview,
        title = preview.title,
        language = "en",
        orderedTracks = preview.tracks,
        transcriptPath = preview.selectedTranscript,
        coverSelection = "cover-books",
        coverData = null,
        reviewedFingerprint = importer.wizardPreview(preview, preview.selectedTranscript).fingerprint,
    )

    @Test fun aYouTubeVideoKeepsItsSubtitlesAndNeverBecomesAnAudiobook() = runBlocking<Unit> {
        val video = add(
            TestEntries.item(language = "en").copy(
                mediaKind = "video",
                mediaFilename = "",
                transcriptFilename = "captions.srt",
                youtubeVideoID = "abc",
            ),
            "1\n00:00:00,000 --> 00:00:01,000\nHello\n",
        )
        val text = service.previewFiles(null, source("story.txt", "Another text."))
        val audio = service.previewFiles(source("voice.mp3", "a".repeat(2048)), null)
        for ((preview, action) in listOf(
            text to BookResourceAction.TEXT,
            audio to BookResourceAction.AUDIO,
            audio to BookResourceAction.SYNCHRONIZATION,
        )) {
            val decision = decision(preview)
            assertThrows(action.name, BookImportException::class.java) {
                runBlocking {
                    importer.commitUpdate(
                        decision,
                        video.id,
                        action,
                        video.resourceRevision,
                        hasText = preview.selectedTranscript != null,
                    )
                }
            }
        }
        assertEquals(video, database.learningItems().get(video.id))
        assertTrue(File(paths.bookDirectory(video.id), "captions.srt").exists())
    }

    @Test fun aRefusedUpdateCanBeRepeatedFromTheSameCheckedFiles() = runBlocking<Unit> {
        val book = add(
            TestEntries.item(
                language = "en",
            ).copy(mediaKind = "text", mediaFilename = "", transcriptFilename = "text.txt"),
            "A new day begins.",
        )
        val decision = decision(service.previewFiles(null, source("story.txt", "Another text.")))
        runCatching {
            importer.commitUpdate(decision, book.id, BookResourceAction.TEXT, "another revision", hasText = true)
        }
        val updated = importer.commitUpdate(
            decision,
            book.id,
            BookResourceAction.TEXT,
            book.resourceRevision,
            hasText = true,
        )
        assertEquals("Another text.", File(paths.bookDirectory(book.id), updated.transcriptFilename).readText())
        assertTrue(paths.importStaging.listFiles().orEmpty().isEmpty())
    }

    /** R4-PAR-02: files that move into a library that has just moved to another account would belong to nobody. */
    @Test fun nothingIsImportedIntoAProfileThatHasClosed() = runBlocking<Unit> {
        val decision = decision(service.previewFiles(null, source("story.txt", "Another text.")))
        profile.cancel()

        val error = runCatching { importer.commitNew(decision, hasText = true) }.exceptionOrNull()

        assertTrue("$error", error is ProfileClosedException)
        assertTrue(paths.library.listFiles().orEmpty().isEmpty())
        assertTrue(database.learningItems().all().isEmpty())
    }

    @Test fun aNewBookThatCouldNotBeSavedCanBeAddedAgain() = runBlocking<Unit> {
        val decision = decision(service.previewFiles(null, source("story.txt", "Another text.")))
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE INSERT ON learning_items BEGIN SELECT RAISE(ABORT, 'disk'); END",
        )
        assertTrue(runCatching { importer.commitNew(decision, hasText = true) }.isFailure)
        assertTrue(paths.library.listFiles().orEmpty().isEmpty())
        assertTrue(paths.importJournals.listFiles().orEmpty().isEmpty())
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse")
        val outcome = importer.commitNew(decision, hasText = true)
        assertTrue(paths.bookDirectory(outcome.item.id).exists())
        assertTrue(paths.importStaging.listFiles().orEmpty().isEmpty())
    }

    /** The reason of the system names an internal path; the user gets a sentence with a translation instead. */
    @Test fun aFailureOfTheFileSystemIsReportedWithoutPaths() = runBlocking {
        val decision = decision(service.previewFiles(null, source("story.txt", "Another text.")))
        paths.importJournals.deleteRecursively()
        paths.importJournals.writeText("a file where the folder belongs")
        val failure = runCatching { importer.commitNew(decision, hasText = true) }.exceptionOrNull()
        assertEquals(
            LocalizableMessage(
                "The files could not be read or saved. Check the free space on the device and choose the files again.",
            ),
            failure?.localizableMessage,
        )
        assertTrue(failure?.cause is IOException)
    }
}
