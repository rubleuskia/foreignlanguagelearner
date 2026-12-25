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
import java.io.FilterInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
        // The size the provider names is checked before a byte is read.
        val oversize = ImportSource("large.mp3", CloudAlignmentFiles.MAXIMUM_BYTES + 1) { error("opened") }
        assertEquals(
            "Audio or ZIP must be between 1 byte and 2 GB.",
            failure { CloudAlignmentFiles.stage(oversize, true, root) },
        )
        val empty = ImportSource("empty.mp3", 0) { error("opened") }
        assertEquals(
            "Audio or ZIP must be between 1 byte and 2 GB.",
            failure { CloudAlignmentFiles.stage(empty, true, root) },
        )
        // A source of unknown size is copied with the same limit.
        val audio = folder.newFile("large.mp3")
        RandomAccessFile(audio, "rw").use { it.setLength(SMALL_LIMIT + 1) }
        val unknown = ImportSource("large.mp3", null) { audio.inputStream() }
        assertEquals(
            "File exceeds the size limit.",
            failure { CloudAlignmentFiles.stage(unknown, true, root, maximumBytes = SMALL_LIMIT) },
        )
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    /** The only bound is the backend's `BookRepository.ArchiveLimit`: 100 MB of audio is no longer too much. */
    @Test fun audioUpToTheTechnicalBoundIsAccepted() = runTest {
        assertEquals(2_000_000_000L, CloudAlignmentFiles.MAXIMUM_BYTES)
        val track = folder.newFile("track.mp3").apply { writeBytes(ByteArray(10) { 1 }) }
        // The size a provider reports, at the bound and beyond the capacity of Int.
        val atTheBound = ImportSource("long.mp3", CloudAlignmentFiles.MAXIMUM_BYTES) { track.inputStream() }
        assertTrue(CloudAlignmentFiles.stage(atTheBound, true, root).endsWith(".mp3"))
        val beyondInt = ImportSource("huge.mp3", 3_000_000_000L) { error("opened") }
        assertEquals(
            "Audio or ZIP must be between 1 byte and 2 GB.",
            failure { CloudAlignmentFiles.stage(beyondInt, true, root) },
        )
        // The text keeps its own bound.
        val text = ImportSource("book.txt", CloudAlignmentFiles.MAXIMUM_TEXT_BYTES + 1) { error("opened") }
        assertEquals(
            "Book text must be between 1 byte and 10 MB.",
            failure { CloudAlignmentFiles.stage(text, false, root) },
        )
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
        // Random bytes do not compress, so the ZIP is about as large as the track.
        val bytes = ByteArray(1024 * 1024).also { java.util.Random(7).nextBytes(it) }
        File(root, "noise.wav").outputStream().use { output -> repeat(3) { output.write(bytes) } }
        File(root, "book.txt").writeText("text")
        assertEquals(
            "The prepared ZIP exceeds 2 GB. Choose smaller files.",
            failure { CloudAlignmentFiles.buildPackage("noise.wav", "book.txt", root, maximumBytes = SMALL_LIMIT) },
        )
        assertFalse(File(root, "input.zip").exists())
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith("building-") })
        // The same files fit the real bound, and the staged track is packed where it is.
        val result = CloudAlignmentFiles.buildPackage("noise.wav", "book.txt", root)
        assertTrue(result.bytes > 3 * bytes.size)
        assertEquals(setOf("noise.wav", "book.txt", "input.zip"), root.list().orEmpty().toSet())
    }

    @Test fun aTrackThatDoesNotMatchItsChecksumIsRefused() = runTest {
        // A stored entry keeps its bytes as they are: one changed byte no longer matches the entry's CRC-32.
        val track = ByteArray(64) { 'Z'.code.toByte() }
        val archive = File(root, "tracks.zip")
        ZipOutputStream(archive.outputStream()).use { output ->
            val entry = ZipEntry("1.mp3").apply {
                method = ZipEntry.STORED
                size = track.size.toLong()
                crc = CRC32().apply { update(track) }.value
            }
            output.putNextEntry(entry)
            output.write(track)
        }
        val bytes = archive.readBytes()
        val at = (0..bytes.size - track.size).first { start -> track.indices.all { bytes[start + it] == track[it] } }
        bytes[at] = 'A'.code.toByte()
        archive.writeBytes(bytes)
        File(root, "book.txt").writeText("text")
        assertEquals(
            "Audio ZIP is damaged.",
            failure { CloudAlignmentFiles.buildPackage("tracks.zip", "book.txt", root) },
        )
        assertFalse(File(root, "input.zip").exists())
    }

    @Test fun theDigestOfAStreamIsItsLowerCaseSha256() = runTest {
        assertEquals(ABC_SHA256, CloudAlignmentFiles.sha256("abc".byteInputStream()))
        // Longer than the buffer, and from a source that gives a few bytes at a time: every chunk is counted once.
        val bytes = ByteArray(2 * 1024 * 1024 + 4321).also { java.util.Random(7).nextBytes(it) }
        val whole = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(whole, CloudAlignmentFiles.sha256(bytes.inputStream()))
        val trickling = object : FilterInputStream(bytes.inputStream()) {
            override fun read(buffer: ByteArray, offset: Int, length: Int) =
                super.read(buffer, offset, minOf(length, 4099))
        }
        assertEquals(whole, CloudAlignmentFiles.sha256(trickling))
    }

    /** What the backend compares with the provider's files: the chosen track, or every track of a chosen ZIP. */
    @Test fun audioIsHashedAsItWasChosen() = runTest {
        val track = File(root, "chapter.mp3").apply { writeText("abc") }
        assertEquals(listOf(ABC_SHA256), CloudAlignmentFiles.audioHashes(track))
        val tracks = zip(
            File(root, "tracks.zip"),
            mapOf("10.mp3" to "ten".toByteArray(), "2.mp3" to "abc".toByteArray(), "__MACOSX/._2.mp3" to ByteArray(3)),
        )
        // In playing order, without the files a Mac adds.
        assertEquals(
            listOf(ABC_SHA256, CloudAlignmentFiles.sha256("ten".byteInputStream())),
            CloudAlignmentFiles.audioHashes(tracks),
        )
    }

    private companion object {
        const val SMALL_LIMIT = 1024L * 1024
        const val ABC_SHA256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
