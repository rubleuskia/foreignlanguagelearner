package com.rubleuskia.foreignlanguagelearner.core.book

import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The listing checks of the iOS supplement tests; extraction itself belongs to the phase 2 import service. */
class BookPackageSupplementTests {
    private val manifest = BookManifest(
        format = BookManifest.FORMAT_IDENTIFIER,
        schemaVersion = 1,
        title = "Antek",
        sourceLanguage = "pl",
        transcript = "transcript.txt",
        tracks = listOf(
            BookManifest.Track(
                id = "one",
                title = "One",
                audio = "chapter.wav",
                alignmentStatus = TrackAlignmentStatus.UNTIMED,
            ),
        ),
    )

    private fun entries(vararg extra: Pair<String, Long>): List<BookArchiveEntry> =
        (listOf("manifest.json" to 300L, "transcript.txt" to 14L, "chapter.wav" to 16_000L) + extra)
            .map { BookArchiveEntry(it.first, BookArchiveEntry.Type.FILE, it.second) }

    @Test
    fun testCatalogResourcesSurvivePrepareRetryAndLibraryMove() {
        for (includeEPUB in listOf(false, true)) {
            val listing = if (includeEPUB) {
                entries(
                    "provenance.json" to 120L,
                    "source.epub" to 50L,
                )
            } else {
                entries("provenance.json" to 120L)
            }
            BookArchiveValidation.validateEntries(listing)
            BookArchiveValidation.validateSupplements(listing)
            assertNull(BookArchiveValidation.unreferencedFile(listing, manifest))
            assertEquals(0, listing.count { BookArchiveValidation.isSystemMetadata(it.path) })
        }
    }

    @Test
    fun testUnknownFilesAndNestedSupplementNamesAreStillRejected() {
        for (path in listOf("notes.json", "nested/provenance.json", "nested/source.epub")) {
            val listing = entries(path to 20L)
            assertEquals(
                path,
                BookArchiveValidation.unreferencedFile(listing, manifest),
                "Unreferenced file accepted: $path",
            )
        }
        assertNull(
            BookArchiveValidation.unreferencedFile(
                entries("cover.jpg" to 10L, "__MACOSX/x" to 1L, ".DS_Store" to 1L),
                manifest,
            ),
        )
    }

    @Test
    fun testOversizedSupplementsAreRejectedBeforeAudioProcessing() {
        for ((path, maximum) in listOf("provenance.json" to 2_000_000L, "source.epub" to 10_000_000L)) {
            val error = assertThrows(BookImportException::class.java) {
                BookArchiveValidation.validateSupplements(entries(path to maximum + 1))
            }
            assertTrue(
                error.message!!.contains("Package resource $path exceeds its $maximum-byte limit"),
                error.message,
            )
            BookArchiveValidation.validateSupplements(entries(path to maximum))
        }
    }

    @Test
    fun testArchiveListingRejectsSymlinksCollisionsAndOversizedTotals() {
        val symlink = entries() + BookArchiveEntry("link", BookArchiveEntry.Type.SYMLINK, 0)
        assertThrows(BookImportException::class.java) { BookArchiveValidation.validateEntries(symlink) }
        assertThrows(
            BookImportException::class.java,
        ) { BookArchiveValidation.validateEntries(entries("CHAPTER.WAV" to 1L)) }
        assertThrows(
            BookImportException::class.java,
        ) { BookArchiveValidation.validateEntries(entries("chapter.wav/x" to 1L)) }
        val directory = entries() + BookArchiveEntry("chapter.wav/", BookArchiveEntry.Type.DIRECTORY, 0)
        assertThrows(BookImportException::class.java) { BookArchiveValidation.validateEntries(directory) }
        assertThrows(BookImportException::class.java) { BookArchiveValidation.validateEntries(entries("../x" to 1L)) }
        assertThrows(BookImportException::class.java) {
            BookArchiveValidation.validateEntries(entries("big" to 8L * 1_024 * 1_024 * 1_024))
        }
        BookArchiveValidation.validateEntries(
            entries() + BookArchiveEntry("audio/", BookArchiveEntry.Type.DIRECTORY, 0),
        )
    }

    @Test
    fun testCoverPathsAndCandidateNames() {
        assertTrue(BookArchiveValidation.isCoverPath("Cover.JPG"))
        assertTrue(BookArchiveValidation.isCoverPath("images/cover.webp"))
        assertFalse(BookArchiveValidation.isCoverPath("cover.txt"))
        assertFalse(BookArchiveValidation.isCoverPath("covers.jpg"))
        assertEquals("dHJhbnNjcmlwdC50eHQ=.txt", BookArchiveValidation.candidateName("transcript.txt"))
        assertEquals("YS9iLnR4dA==.txt", BookArchiveValidation.candidateName("a/b.txt"))
    }
}

/** The checks the import wizard repeats for titles and languages typed by the user. */
class BookManifestValidatorHelperTests {
    @Test
    fun languageTagsAreAsciiSubtags() {
        assertTrue(BookManifestValidator.isLanguageTag("pl"))
        assertTrue(BookManifestValidator.isLanguageTag("en-GB"))
        assertFalse(BookManifestValidator.isLanguageTag(""))
        assertFalse(BookManifestValidator.isLanguageTag("pl_PL"))
        assertFalse(BookManifestValidator.isLanguageTag("pł"))
        assertEquals("manifest.json", BookManifest.FILE_NAME)
        assertTrue(BookArchiveValidation.allowedPaths(manifest).contains(BookManifest.FILE_NAME))
    }

    private val manifest = BookManifest(
        format = BookManifest.FORMAT_IDENTIFIER,
        schemaVersion = 1,
        title = "Antek",
        sourceLanguage = "pl",
        transcript = "transcript.txt",
        tracks = listOf(
            BookManifest.Track(
                id = "one",
                title = "One",
                audio = "chapter.wav",
                alignmentStatus = TrackAlignmentStatus.UNTIMED,
            ),
        ),
    )
}
