package com.rubleuskia.foreignlanguagelearner.catalog

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/** `CatalogLoadingTests`: the cache file and its freshness window. */
class CatalogCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val date = Instant.ofEpochSecond(1_800_000_000)

    @Test fun cacheRoundTripAndIsolationFromDifferentApi() = runTest {
        val cache = CatalogCache(folder.root)
        cache.save(CatalogSnapshot(catalog = listOf(catalogBook("saved")), catalogDate = date))
        val restored = CatalogCache(folder.root).load()
        assertEquals(listOf("saved"), restored?.catalog?.map { it.id })
        assertEquals(date, restored?.catalogDate)
        assertNull(restored?.readyDate)
        assertNull(CatalogCache(folder.root, api = "https://other.test").load())
        File(folder.root, CatalogCache.FILE_NAME).writeText("broken")
        assertNull(cache.load())
    }

    @Test fun cacheFileKeepsTheIosNamesAndDateEncoding() = runTest {
        CatalogCache(folder.root).save(CatalogSnapshot(catalog = listOf(catalogBook("saved")), catalogDate = date))
        val text = File(folder.root, "metadata.json").readText()
        assertTrue(text, text.contains("\"version\":1"))
        assertTrue(text, text.contains("\"api\":\"https://5h6q49tdi4.execute-api.eu-north-1.amazonaws.com\""))
        val date = Regex("\"catalogDate\":([0-9.E]+)").find(text)?.groupValues?.get(1)?.toDouble()
        assertEquals("seconds since 2001, as iOS JSONEncoder writes dates", 821_692_800.0, date)
        assertFalse(text, text.contains("readyDate"))
        assertFalse(text, text.contains("prepared"))
    }

    @Test fun freshnessRejectsExpiredAndFutureDates() {
        assertFalse(CatalogSnapshot.isFresh(null, date))
        assertTrue(CatalogSnapshot.isFresh(date.minusSeconds(3599), date))
        assertFalse(CatalogSnapshot.isFresh(date.minusSeconds(3600), date))
        assertFalse(CatalogSnapshot.isFresh(date.plusSeconds(1), date))
    }
}
