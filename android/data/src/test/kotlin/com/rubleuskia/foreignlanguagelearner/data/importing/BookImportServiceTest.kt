package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifest
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.data.library.ImportJournal
import com.rubleuskia.foreignlanguagelearner.data.library.JournalFiles
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BookImportServiceTest {
    @get:Rule val folder = TemporaryFolder()
    private val paths by lazy { guestPaths(folder.root) }
    private val service by lazy { BookImportService(paths, FakeMediaProbe(), availableBytes = { Long.MAX_VALUE / 2 }) }
    private val audio = ByteArray(2048) { 'a'.code.toByte() }

    private fun archive(name: String, entries: Map<String, ByteArray>): ImportSource =
        ImportSource.of(zip(File(folder.root, name), entries))

    @Test fun rawZipOrdersTracksNaturallyAndCommitsThroughTheJournal() = runTest {
        val preview = service.previewArchive(
            archive(
                "My Book.zip",
                mapOf(
                    "Chapter 10.mp3" to audio,
                    "chapter 2.mp3" to audio,
                    "Chapter 1.mp3" to audio,
                    "text.txt" to "Ala ma kota.".toByteArray(),
                    "notes.pdf" to ByteArray(3),
                    "__MACOSX/._x" to ByteArray(1),
                ),
            ),
        )
        assertEquals("My Book", preview.title)
        assertEquals(listOf("Chapter 1", "chapter 2", "Chapter 10"), preview.tracks.map { it.title })
        assertEquals(listOf("text.txt"), preview.transcriptCandidates)
        assertEquals("text.txt", preview.selectedTranscript)
        assertEquals(1, preview.ignoredFileCount)
        assertFalse(preview.isManifestPackage)
        assertNull(preview.coverFilename)
        assertEquals(setOf("ala", "ma", "kota"), service.vocabularyPreview(preview, null, null).words)

        val reordered = listOf(preview.tracks[2], preview.tracks[0], preview.tracks[1])
        val prepared = service.prepare(preview, "  Kot  ", null, reordered, null, null)
        assertEquals("Kot", prepared.title)
        assertEquals("pl", prepared.sourceLanguage)
        assertEquals(listOf("Chapter 10", "Chapter 1", "chapter 2"), prepared.tracks.map { it.title })
        assertEquals(3 * 3.0, prepared.duration, 0.0001)
        assertEquals(BookImportService.TRANSCRIPT_NAME, prepared.transcriptFilename)
        val manifest = BookManifestValidator.decode(
            File(prepared.stagedBookDirectory, BookManifest.FILE_NAME).readBytes(),
        )
        assertEquals("Kot", manifest.title)
        assertEquals(prepared.tracks.map { it.id }, manifest.tracks.map { it.id })

        service.movePreparedToLibrary(prepared)
        val final = paths.bookDirectory(prepared.itemID)
        assertTrue(File(final, prepared.tracks[0].mediaFilename).exists())
        assertEquals(
            ImportJournal.State.PREPARED,
            JournalFiles.read<ImportJournal>(paths.importJournal(prepared.transactionID))?.state,
        )
        service.complete(prepared)
        assertFalse(paths.staging(prepared.transactionID).exists())
        assertFalse(paths.importJournal(prepared.transactionID).exists())
        assertTrue(final.exists())
    }

    @Test fun rollbackRemovesTheMovedBook() = runTest {
        val preview = service.previewFiles(
            null,
            ImportSource.of(folder.newFile("story.txt").apply { writeText("Raz dwa trzy") }),
        )
        assertEquals("story", preview.title)
        assertTrue(preview.tracks.isEmpty())
        val prepared = service.prepare(preview, "Story", "en", emptyList(), null, null)
        assertEquals("", prepared.tracks.joinToString())
        assertFalse(File(prepared.stagedBookDirectory, BookManifest.FILE_NAME).exists())
        service.movePreparedToLibrary(prepared)
        assertTrue(paths.bookDirectory(prepared.itemID).exists())
        service.rollback(prepared)
        assertFalse(paths.bookDirectory(prepared.itemID).exists())
        assertFalse(paths.importJournal(prepared.transactionID).exists())
    }

    @Test fun aTextWithTheLongestFileNameIsImported() = runTest {
        val name = "ż".repeat(125) + ".txt"
        assertEquals(254, name.toByteArray().size)
        val preview = service.previewFiles(null, ImportSource.of(folder.newFile(name).apply { writeText("Raz dwa") }))
        val prepared = service.prepare(preview, "Raz", null, emptyList(), preview.selectedTranscript, null)
        assertEquals("Raz dwa", File(prepared.stagedBookDirectory, prepared.transcriptFilename).readText())
    }

    @Test fun audioOnlyFilesImportWithoutATranscript() = runTest {
        val media = folder.newFile("lecture.m4a").apply { writeBytes(audio) }
        val preview = service.previewFiles(ImportSource.of(media), null)
        assertEquals("lecture", preview.title)
        assertEquals(1, preview.tracks.size)
        assertEquals(TrackAlignmentStatus.UNTIMED, preview.tracks[0].alignmentStatus)
        val prepared = service.prepare(preview, "Lecture", null, preview.tracks, null, null)
        assertEquals("", prepared.transcriptFilename)
        assertEquals(3.0, prepared.duration, 0.0001)
        service.cancel(preview)
        assertFalse(paths.staging(preview.id).exists())
    }

    @Test fun manifestPackageKeepsTrackOrderAndValidatesSubtitles() = runTest {
        val srt = "1\n00:00:00,000 --> 00:00:02,000\nAla ma kota.\n\n2\n00:00:02,000 --> 00:00:02,900\nKot ma Alę.\n"
        val manifest = """
            {"format":"foreign-language-learner.book","schemaVersion":1,"title":" Pan Tadeusz ","sourceLanguage":"pl",
             "transcript":"book.txt","tracks":[
               {"id":"one","title":"Księga I","audio":"audio/1.mp3","alignmentStatus":"aligned","subtitle":"subs/1.srt"},
               {"id":"two","title":"Księga II","audio":"audio/2.mp3","alignmentStatus":"untimed"}]}
        """.trimIndent()
        val entries = mapOf(
            "manifest.json" to manifest.toByteArray(),
            "book.txt" to "Ala ma kota. Kot ma Alę.".toByteArray(),
            "audio/1.mp3" to audio,
            "audio/2.mp3" to audio,
            "subs/1.srt" to srt.toByteArray(),
            "provenance.json" to "{}".toByteArray(),
        )
        val preview = service.previewArchive(archive("pan.zip", entries))
        assertTrue(preview.isManifestPackage)
        assertEquals("Pan Tadeusz", preview.title)
        assertEquals(listOf("one", "two"), preview.tracks.map { it.id })
        assertEquals("subtitles/one.srt", preview.tracks[0].subtitleFilename)
        assertEquals(TrackAlignmentStatus.ALIGNED, preview.tracks[0].alignmentStatus)
        val error = runCatching {
            service.prepare(
                preview,
                "Pan",
                null,
                preview.tracks.reversed(),
                null,
                null,
            )
        }.exceptionOrNull()
        assertTrue(error is BookImportException && error.message!!.startsWith("Manifest track order"))
        val prepared = service.prepare(preview, "Pan Tadeusz", null, preview.tracks, null, null)
        assertTrue(File(prepared.stagedBookDirectory, "provenance.json").exists())
        assertEquals(
            "Pan Tadeusz",
            BookManifestValidator.decode(File(prepared.stagedBookDirectory, "manifest.json").readBytes()).title,
        )

        val late = entries + ("subs/1.srt" to "1\n00:00:00,000 --> 00:00:09,000\nZa długo.\n".toByteArray())
        val cueError = runCatching { service.previewArchive(archive("late.zip", late)) }.exceptionOrNull()
        assertTrue(cueError is BookImportException && cueError.message!!.startsWith("Subtitle cue exceeds"))
        val unreferenced = entries + ("extra.bin" to ByteArray(1))
        val extraError = runCatching { service.previewArchive(archive("extra.zip", unreferenced)) }.exceptionOrNull()
        assertTrue(
            extraError is BookImportException && extraError.message!!.startsWith("Strict package contains unreferenced"),
        )
        assertTrue(
            paths.importStaging.listFiles().orEmpty().none { it.name != prepared.transactionID.toString().uppercase() },
        )
    }

    @Test fun unsafeArchivesAreRejectedBeforeExtraction() = runTest {
        fun message(name: String, entries: Map<String, ByteArray>): String? =
            runCatching {
                kotlinx.coroutines.runBlocking {
                    service.previewArchive(
                        archive(name, entries),
                    )
                }
            }.exceptionOrNull()?.message
        assertEquals("Unsafe archive path: ../x.mp3", message("dots.zip", mapOf("../x.mp3" to audio)))
        assertEquals(
            "Archive contains duplicate or case/NFC-colliding paths.",
            message("case.zip", mapOf("A.mp3" to audio, "a.mp3" to audio)),
        )
        assertEquals(
            "Raw ZIP must contain 1–100 supported audio files.",
            message("none.zip", mapOf("text.txt" to audio)),
        )
        val symlink = zip(File(folder.root, "link.zip"), mapOf("a.mp3" to audio), symlinks = mapOf("b.mp3" to "a.mp3"))
        assertEquals(
            "Symbolic links are not allowed in book archives.",
            runCatching { service.previewArchive(ImportSource.of(symlink)) }.exceptionOrNull()?.message,
        )
        assertEquals(
            "The file is not a ZIP archive.",
            runCatching {
                service.previewArchive(ImportSource.of(folder.newFile("plain.zip").apply { writeText("hello") }))
            }.exceptionOrNull()?.message,
        )
        assertTrue(paths.importStaging.listFiles().orEmpty().isEmpty())
    }

    @Test fun naturalOrderMatchesFinder() {
        val names = listOf("b10", "B2", "a", "b1", "10", "9", "é", "e")
        assertEquals(
            listOf("9", "10", "a", "b1", "B2", "b10", "e", "é"),
            names.sortedWith { l, r -> BookImportService.naturalCompare(l, r) },
        )
    }

    /** R3-AND1-09: the staged copy is named by its identifier, which the user has never seen. */
    @Test fun aDamagedRecordingIsNamedAsTheUserKnowsIt() = runTest {
        val damaged = "not-media".toByteArray()
        suspend fun failure(action: suspend () -> Unit) = runCatching { action() }.exceptionOrNull()?.message
        val file = File(folder.root, "badaudio.mp3").apply { writeBytes(damaged) }
        assertEquals(
            "Audio cannot be played: badaudio.mp3",
            failure { service.previewFiles(ImportSource.of(file), null) },
        )
        assertEquals(
            "Audio cannot be played: Chapter 1.mp3",
            failure { service.previewArchive(archive("raw.zip", mapOf("Chapter 1.mp3" to damaged))) },
        )
        val media = MediaImportService(paths, FakeMediaProbe())
        val subtitles = File(folder.root, "text.srt").apply { writeText("1\n00:00:00,000 --> 00:00:01,000\nKot.\n") }
        assertEquals(
            "Audio cannot be played: badaudio.mp3",
            failure { media.importFiles(ImportSource.of(file), ImportSource.of(subtitles)) },
        )
    }
}
