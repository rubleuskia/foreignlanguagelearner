package com.rubleuskia.foreignlanguagelearner.data.youtube

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParseException
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.guestPaths
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Base64
import java.util.UUID

/** Adding a captured video and replacing its subtitles, the data half of `YouTubeImportTests` on iOS. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class YouTubeLibraryServicesTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var database: ProfileDatabase
    private val png: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
    )
    private val payload = YouTubeImport(
        videoID = "lmaZWix9h6M",
        title = "Video",
        language = "pl",
        duration = 100.0,
        cues = listOf(YouTubeImport.Cue(0.0, 10.0, "Polski")),
    )

    @Before fun setUp() {
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    }

    @After fun tearDown() = database.close()

    @Test fun addingCreatesAYouTubeItemWithTheThumbnailAsCoverAndIsIdempotent() = runBlocking {
        val paths = guestPaths(folder.root)
        val service = YouTubeImportService(
            database,
            paths,
            YouTubeCoverService { YouTubeCoverService.Download(200, png) },
        )
        val item = service.add(payload, "pl")
        assertEquals(payload.id, item.id)
        assertEquals("youtube", item.mediaKind)
        assertEquals("", item.mediaFilename)
        assertEquals("", item.transcriptFilename)
        assertEquals("lmaZWix9h6M", item.youtubeVideoID)
        assertEquals("https://www.youtube.com/watch?v=lmaZWix9h6M", item.youtubeSourceURL)
        assertEquals(listOf(TranscriptSegment(0.0, 10.0, "Polski")), item.segments)
        assertEquals("cover.jpg", item.coverFilename)
        assertEquals(1, item.readingVocabularyMigrationVersion)
        assertEquals("YouTube · Synchronized", item.resourceStatus)
        assertTrue(File(paths.bookDirectory(item.id), "cover.jpg").length() > 0)
        assertEquals(item.id, service.add(payload, "pl").id)
        assertEquals(1, database.learningItems().all().size)
    }

    @Test fun addingWithoutAThumbnailKeepsTheBundledCover() = runBlocking {
        val paths = guestPaths(folder.root)
        val service = YouTubeImportService(
            database,
            paths,
            YouTubeCoverService { YouTubeCoverService.Download(404, null) },
        )
        val item = service.add(payload, "pl")
        assertEquals("", item.coverFilename)
        assertTrue(paths.bookDirectory(item.id).isDirectory)
        assertFalse(File(paths.bookDirectory(item.id), "cover.jpg").exists())
    }

    @Test fun subtitleReplacementKeepsIdentityPositionCoverAndDictionaryLanguage() = runBlocking {
        val item = LearningItemEntity(
            id = UUID.randomUUID(),
            title = "Video",
            mediaKind = "youtube",
            mediaFilename = "",
            transcriptFilename = "",
            duration = 100.0,
            segments = listOf(TranscriptSegment(0.0, 10.0, "English")),
            sourceLanguageCode = "en",
            youtubeVideoID = "lmaZWix9h6M",
            lastPosition = 45.0,
            coverFilename = "cover.jpg",
            readingCharacterOffset = 20,
            isBookCompleted = true,
        )
        database.learningItems().upsert(item)
        val entry = DictionaryEntryEntity(
            text = "English",
            sourceItemID = item.id,
            sourceTitle = item.title,
            segmentIndex = 0,
            sourceLanguageCode = "en",
            localSourceItemID = item.id,
        )
        database.dictionaryEntries().upsert(listOf(entry))
        val service = YouTubeTranscriptUpdateService(database)

        val updated = service.replace(payload, "pl", item.id)
        assertEquals(1, database.learningItems().all().size)
        assertEquals(item.id, updated.id)
        assertEquals("Polski", updated.segments.single().text)
        assertEquals("pl", updated.sourceLanguageCode)
        assertEquals(45.0, updated.lastPosition, 0.0)
        assertEquals("cover.jpg", updated.coverFilename)
        assertEquals(0, updated.readingCharacterOffset)
        assertFalse(updated.isBookCompleted)
        assertTrue(updated.resourceRevision.isNotEmpty())
        assertEquals("https://www.youtube.com/watch?v=lmaZWix9h6M", updated.youtubeSourceURL)
        val stored = database.dictionaryEntries().all().single()
        assertNull(stored.segmentIndex)
        assertEquals("en", stored.sourceLanguageCode)

        assertThrows(TranscriptParseException::class.java) {
            runBlocking { service.replace(payload.copy(videoID = "jNQXAC9IVRw"), "pl", item.id) }
        }
        assertThrows(TranscriptParseException::class.java) {
            runBlocking { service.replace(payload, "en", item.id) }
        }
        assertThrows(ReadingVocabularyException::class.java) {
            runBlocking { service.replace(payload, "pl", item.id, expectedRevision = "stale") }
        }
        assertThrows(TranscriptParseException::class.java) {
            runBlocking { service.replace(payload, "pl", UUID.randomUUID()) }
        }
        assertEquals(updated, database.learningItems().get(item.id))
    }
}
