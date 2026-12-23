package com.rubleuskia.foreignlanguagelearner.data.cloud

import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.importing.zip
import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

/** `CloudAlignmentTests`: the staging checks and the layout of the prepared ZIP. */
class CloudAlignmentFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val root: File by lazy { folder.newFolder("alignment") }

    private suspend fun failure(block: suspend () -> Unit): String {
        val error = runCatching { block() }.exceptionOrNull()
        assertTrue("expected a CloudAlignmentFilesException, got $error", error is CloudAlignmentFilesException)
        return error!!.message!!
    }

    @Test fun unsupportedFormatAndOversizeAreRejectedBeforeCopy() = runTest {
        val unsupported = folder.newFile("text.pdf").apply { writeText("text") }
        assertEquals(
            "Choose UTF-8 TXT or EPUB.",
            failure {
                CloudAlignmentFiles.stage(ImportSource.of(unsupported), false, root)
            },
        )
        val audio = folder.newFile("large.mp3")
        RandomAccessFile(audio, "rw").use { it.setLength(CloudAlignmentFiles.MAXIMUM_BYTES + 1) }
        assertEquals(
            "Audio or ZIP must be between 1 byte and 100 MB.",
            failure { CloudAlignmentFiles.stage(ImportSource.of(audio), true, root) },
        )
        // A source of unknown size is copied with the same limit.
        val unknown = ImportSource("large.mp3", null) { audio.inputStream() }
        assertEquals("File exceeds the size limit.", failure { CloudAlignmentFiles.stage(unknown, true, root) })
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test fun stagedTextMustBeNonemptyUtf8AndAnEpubMustDeclareItsMimetype() = runTest {
        val blank = folder.newFile("blank.txt").apply { writeText("  \n") }
        assertEquals(
            "Choose a nonempty UTF-8 TXT file.",
            failure {
                CloudAlignmentFiles.stage(ImportSource.of(blank), false, root)
            },
        )
        val fake = zip(File(folder.root, "fake.epub"), mapOf("mimetype" to "text/plain".toByteArray()))
        assertEquals("Invalid EPUB file.", failure { CloudAlignmentFiles.stage(ImportSource.of(fake), false, root) })
        val epub = zip(File(folder.root, "book.epub"), mapOf("mimetype" to "application/epub+zip".toByteArray()))
        val staged = CloudAlignmentFiles.stage(ImportSource.of(epub), false, root)
        assertTrue(staged.endsWith(".epub"))
        assertTrue(File(root, staged).isFile)
        val text = folder.newFile("book.txt").apply { writeText("A long book") }
        assertTrue(CloudAlignmentFiles.stage(ImportSource.of(text), false, root).endsWith(".txt"))
    }

    @Test fun audioZipMustHoldOnlyAudioTracks() = runTest {
        val mixed = zip(File(folder.root, "mixed.zip"), mapOf("1.mp3" to ByteArray(3), "notes.pdf" to ByteArray(3)))
        assertEquals(
            "Audio ZIP must contain only MP3, M4A or WAV tracks.",
            failure { CloudAlignmentFiles.stage(ImportSource.of(mixed), true, root) },
        )
        val empty = zip(File(folder.root, "empty.zip"), mapOf("__MACOSX/._1.mp3" to ByteArray(3)))
        assertEquals(
            "Choose a ZIP with 1–500 audio tracks.",
            failure {
                CloudAlignmentFiles.stage(ImportSource.of(empty), true, root)
            },
        )
    }

    @Test fun packagePreservesNaturalTrackOrderAndTextFormat() = runTest {
        zip(
            File(root, "tracks.zip"),
            mapOf(
                "10.mp3" to "10.mp3".toByteArray(),
                "2.mp3" to "2.mp3".toByteArray(),
                "1.mp3" to "1.mp3".toByteArray(),
            ),
        )
        File(root, "book.txt").writeText("A long book")
        val result = CloudAlignmentFiles.buildPackage("tracks.zip", "book.txt", root)
        assertTrue(result.bytes > 0)
        assertEquals(64, result.sha256.length)
        assertEquals(CloudAlignmentFiles.inspect(File(root, "input.zip")), result)
        ZipFile.builder().setFile(File(root, "input.zip")).get().use { output ->
            assertEquals(
                listOf("audio-0000.mp3", "audio-0001.mp3", "audio-0002.mp3", "text.txt", "input.json"),
                output.entries.toList().map { it.name },
            )
            assertEquals(
                "2.mp3",
                output.getInputStream(output.getEntry("audio-0001.mp3")).use { it.readBytes() }.decodeToString(),
            )
            val manifest = SwiftJson.decode(
                CloudAlignmentFiles.Manifest.serializer(),
                output.getInputStream(output.getEntry("input.json")).use { it.readBytes() }.decodeToString(),
            )
            assertEquals(
                CloudAlignmentFiles.Manifest(
                    1,
                    listOf("audio-0000.mp3", "audio-0001.mp3", "audio-0002.mp3"),
                    "text.txt",
                ),
                manifest,
            )
        }
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith("building-") })
    }

    @Test fun singleTrackAndEpubAreNamedByFormat() = runTest {
        File(root, "chapter.m4a").writeBytes(ByteArray(10) { 1 })
        zip(File(root, "book.epub"), mapOf("mimetype" to "application/epub+zip".toByteArray()))
        CloudAlignmentFiles.buildPackage("chapter.m4a", "book.epub", root)
        ZipFile.builder().setFile(File(root, "input.zip")).get().use { output ->
            assertEquals(listOf("audio.m4a", "text.epub", "input.json"), output.entries.toList().map { it.name })
        }
    }

    @Test fun packageOverTheLimitIsRefused() = runTest {
        // A random megabyte repeated is beyond deflate's 32 KB window, so the ZIP is about as large as the track.
        val bytes = ByteArray(1024 * 1024).also { java.util.Random(7).nextBytes(it) }
        File(root, "noise.wav").outputStream().use { output -> repeat(101) { output.write(bytes) } }
        File(root, "book.txt").writeText("text")
        assertEquals(
            "The prepared ZIP exceeds 100 MB. Choose smaller files.",
            failure { CloudAlignmentFiles.buildPackage("noise.wav", "book.txt", root) },
        )
        assertFalse(File(root, "input.zip").exists())
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith("building-") })
    }
}
