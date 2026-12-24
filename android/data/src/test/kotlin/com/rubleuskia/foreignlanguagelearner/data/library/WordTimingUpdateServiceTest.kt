package com.rubleuskia.foreignlanguagelearner.data.library

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.audio.WordAudioTimingFile
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifest
import com.rubleuskia.foreignlanguagelearner.core.book.BookTextNormalization
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.importing.guestPaths
import com.rubleuskia.foreignlanguagelearner.data.importing.zip
import com.rubleuskia.foreignlanguagelearner.data.translation.TestEntries
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** The archive half of the iOS `WordTimingUpdateTests` (PAR-09). */
@RunWith(RobolectricTestRunner::class)
class WordTimingUpdateServiceTest {
    @get:Rule val folder = TemporaryFolder()

    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val paths by lazy { guestPaths(folder.root) }
    private val service by lazy { WordTimingUpdateService(database, paths) }
    private val audio = ByteArray(2048) { 'a'.code.toByte() }
    private val item = TestEntries.item(language = "en").copy(
        mediaFilename = "",
        duration = 2.0,
        tracks = listOf(
            LearningTrack(
                id = "001",
                title = "One",
                mediaFilename = "001.wav",
                subtitleFilename = "001.srt",
                duration = 2.0,
                alignmentStatus = TrackAlignmentStatus.ALIGNED,
                lastPosition = 1.5,
                isCompleted = true,
            ),
        ),
    )
    private val entry = TestEntries.entry("two", item).copy(
        segmentIndex = 0,
        audioStart = 0.0,
        audioEnd = 2.0,
        sourceTrackID = "001",
        manualAudioStart = 0.45,
        manualAudioEnd = 1.1,
    )
    private val book get() = paths.bookDirectory(item.id)

    @Before
    fun setUp() = runBlocking {
        book.mkdirs()
        File(book, "001.wav").writeBytes(audio)
        File(book, "001.srt").writeText(SUBTITLES)
        database.learningItems().upsert(item)
        database.dictionaryEntries().upsert(entry)
    }

    @After
    fun tearDown() = database.close()

    private fun archive(trackID: String = "001", timings: Boolean = true): ImportSource {
        val file = WordAudioTimingFile(
            schemaVersion = 1,
            trackID = trackID,
            audioSHA256 = Sha256.hex(audio.inputStream()),
            textSHA256 = BookTextNormalization.sha256("one two three"),
            words = listOf(
                WordAudioTimingFile.Word("one", 0.1, 0.4),
                WordAudioTimingFile.Word("two", 0.6, 0.9),
                WordAudioTimingFile.Word("three", 1.0, 1.4),
            ),
        )
        val sidecar = if (timings) """, "wordTimings": "timings.json"""" else ""
        val manifest = """
            {"format": "${BookManifest.FORMAT_IDENTIFIER}", "schemaVersion": 1, "title": "Book", "sourceLanguage": "en",
             "transcript": "transcript.txt", "tracks": [{"id": "$trackID", "title": "One", "audio": "001.wav",
             "alignmentStatus": "aligned", "subtitle": "001.srt"$sidecar}]}
        """.trimIndent()
        // Only the manifest and the sidecar: the small archive the timing tool writes for an existing book.
        return ImportSource.of(
            zip(
                File(folder.root, "update.book.zip"),
                mapOf(
                    "manifest.json" to manifest.toByteArray(),
                    "timings.json" to SwiftJson.encodeToBytes(WordAudioTimingFile.serializer(), file),
                ),
            ),
        )
    }

    private fun refused(source: ImportSource): String = assertThrows(BookImportException::class.java) {
        runBlocking { service.update(item.id, source) }
    }.message.orEmpty()

    private fun assertNothingChanged() = runBlocking {
        assertNull(database.learningItems().get(item.id)!!.tracks.single().wordTimingsFilename)
        assertEquals(0.0, database.dictionaryEntries().get(entry.id)!!.audioStart!!, 0.0)
        assertTrue(File(book, "word-timing-updates").listFiles().orEmpty().isEmpty())
        assertTrue(paths.importStaging.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun updateMovesSavedPhrasesAndKeepsProgressAndManualRanges() = runBlocking {
        assertEquals(WordTimingUpdateService.Result(tracks = 1, phrases = 1), service.update(item.id, archive()))
        val track = database.learningItems().get(item.id)!!.tracks.single()
        assertTrue(File(book, track.wordTimingsFilename!!).isFile)
        assertEquals(1.5, track.lastPosition, 0.0)
        assertTrue(track.isCompleted)
        val saved = database.dictionaryEntries().get(entry.id)!!
        assertEquals(0.6, saved.audioStart!!, 0.0)
        assertEquals(0.9, saved.audioEnd!!, 0.0)
        assertEquals(0.45, saved.manualAudioStart!!, 0.0)
        assertEquals(1.1, saved.manualAudioEnd!!, 0.0)
        assertTrue(paths.importStaging.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun timingsOfAnotherRecordingAreRefused() {
        val source = archive()
        File(book, "001.wav").writeText("different recording")
        assertTrue(refused(source).contains("different audio"))
        assertNothingChanged()
    }

    @Test
    fun anArchiveWithOtherTracksIsRefused() {
        assertEquals("This archive has different tracks from the open book.", refused(archive(trackID = "002")))
        assertNothingChanged()
    }

    @Test
    fun anArchiveWithoutTimingsIsRefused() {
        assertEquals("This book archive has no word timings.", refused(archive(timings = false)))
        assertNothingChanged()
    }

    private companion object {
        const val SUBTITLES = "1\n00:00:00,000 --> 00:00:02,000\none two three\n"
    }
}
