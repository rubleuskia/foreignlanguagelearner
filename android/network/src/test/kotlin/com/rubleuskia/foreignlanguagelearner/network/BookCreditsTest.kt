package com.rubleuskia.foreignlanguagelearner.network

import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wolne Lektury asks to name the source, the narrator, the director and the licence of every book. */
class BookCreditsTest {
    @Test fun everyBundledBookNamesItsSourceAndLicences() {
        assertEquals(10, LibraryBookMetadata.bundled.size)
        for ((id, metadata) in LibraryBookMetadata.bundled) {
            val credits = checkNotNull(metadata.credits) { id }
            assertEquals("https://wolnelektury.pl/katalog/lektura/$id/", credits.url)
            assertTrue(id, credits.narrator.isNotEmpty() && credits.director.isNotEmpty())
            assertTrue(id, credits.recordingLicenses.isNotEmpty())
            val licenses = credits.recordingLicenses + listOfNotNull(credits.textLicense)
            assertTrue(id, licenses.all { it.url.startsWith("https://") })
        }
    }

    @Test fun preparedCatalogBookLinksToItsOwnPage() {
        val book = CatalogBook.ready(LibraryBook("lalka", "Lalka", "pl", 1, "a"))
        assertEquals("https://wolnelektury.pl/katalog/lektura/lalka/", book.sourceURL)
        assertEquals("Albert Osik", book.prepared?.metadata?.credits?.narrator)
    }

    @Test fun catalogImportDoesNotAskToChooseSmallerFiles() {
        val ownFiles = CloudAlignmentClient.message("INPUT_TOO_LARGE")
        assertNotEquals(ownFiles, CloudAlignmentClient.catalogMessage("INPUT_TOO_LARGE"))
        assertEquals(CloudAlignmentClient.message("INVALID_TEXT"), CloudAlignmentClient.catalogMessage("INVALID_TEXT"))
    }
}
