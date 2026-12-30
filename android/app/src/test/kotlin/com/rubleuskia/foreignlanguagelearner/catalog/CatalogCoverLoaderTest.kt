package com.rubleuskia.foreignlanguagelearner.catalog

import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** `CatalogCoverLoaderTests` on iOS: a cover is asked for again after a failure and kept although the site forbids it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CatalogCoverLoaderTest {
    @get:Rule val folder = TemporaryFolder()

    private val url = "https://wolnelektury.pl/media/cover.jpg"
    private val directory by lazy { File(folder.root, "covers") }
    private val picture = ByteArrayOutputStream().also {
        Bitmap.createBitmap(36, 51, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()
    private var asked = 0

    private fun loader(fetch: suspend (Int) -> ByteArray) = CatalogCoverLoader(directory, pauseMillis = 0) {
        asked += 1
        fetch(asked)
    }

    @Test
    fun aFailureIsRepeatedAndTheCoverIsKeptOnDisk() = runBlocking {
        val loader = loader { if (it < CatalogCoverLoader.ATTEMPTS) throw IOException("offline") else picture }
        assertNull(loader.cached(url))
        assertEquals(36, loader.bitmap(url)?.width)
        assertEquals(CatalogCoverLoader.ATTEMPTS, asked)
        assertNotNull(loader.cached(url))
        assertEquals("no unfinished files", 1, directory.list()?.size)

        val restarted = loader { error("the file is on disk") }
        assertArrayEquals(picture, restarted.data(url))
        assertNotNull(restarted.bitmap(url))
        assertEquals(CatalogCoverLoader.ATTEMPTS, asked)
    }

    @Test
    fun aCancelledRequestLeavesNothingAndTheNextOneAsksAgain() = runBlocking {
        val loader = loader { if (it == 1) awaitCancellation() else picture }
        val scrolledAway = launch { loader.bitmap(url) }
        while (asked == 0) kotlinx.coroutines.yield()
        scrolledAway.cancelAndJoin()
        assertTrue(scrolledAway.isCancelled)
        assertNotNull(loader.bitmap(url))
        assertEquals(2, asked)
        val cancelled = loader { throw CancellationException("gone") }
        assertTrue(runCatching { cancelled.data("$url?2") }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun aPageInsteadOfAPictureIsNotKept() = runBlocking {
        assertNull(loader { "<html>Try later</html>".toByteArray() }.bitmap(url))
        assertEquals(CatalogCoverLoader.ATTEMPTS, asked)
        assertTrue(directory.list().isNullOrEmpty())
    }

    @Test
    fun onlyTheSiteOfTheCatalogIsAsked() = runBlocking {
        val loader = loader { picture }
        for (other in listOf(
            "http://wolnelektury.pl/a.jpg",
            "https://example.com/a.jpg",
            "https://wolnelektury.pl.example.com/a.jpg",
            "a",
        )) {
            assertFalse(CatalogCoverLoader.isCover(other))
            assertNull(loader.data(other))
        }
        assertEquals(0, asked)
    }
}
