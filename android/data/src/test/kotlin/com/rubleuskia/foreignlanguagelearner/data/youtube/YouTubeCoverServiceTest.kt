package com.rubleuskia.foreignlanguagelearner.data.youtube

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.Base64

/** The thumbnail fallback of `YouTubeImportTests` on iOS; native graphics decode the PNG and encode the JPEG. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class YouTubeCoverServiceTest {
    private val png: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
    )

    private class Downloads(private val firstStatus: Int, private val validImage: Boolean = true) {
        val requests = mutableListOf<String>()

        fun download(png: ByteArray): suspend (String) -> YouTubeCoverService.Download = { url ->
            requests += url
            val status = if (requests.size == 1) firstStatus else 200
            YouTubeCoverService.Download(status, if (validImage) png else "invalid image".toByteArray())
        }
    }

    @Test fun thumbnailFallbackProducesJpeg() = runBlocking {
        val downloads = Downloads(firstStatus = 404)
        val cover = YouTubeCoverService(downloads.download(png)).fetch("lmaZWix9h6M")
        assertNotNull(cover)
        assertEquals(0xFF.toByte(), cover!![0])
        assertEquals(0xD8.toByte(), cover[1])
        assertEquals(
            listOf(
                "https://i.ytimg.com/vi/lmaZWix9h6M/maxresdefault.jpg",
                "https://i.ytimg.com/vi/lmaZWix9h6M/hqdefault.jpg",
            ),
            downloads.requests,
        )
    }

    @Test fun unavailableAndInvalidThumbnailsAreOptional() = runBlocking {
        val downloads = Downloads(firstStatus = 200, validImage = false)
        assertNull(YouTubeCoverService(downloads.download(png)).fetch("lmaZWix9h6M"))
        assertEquals(2, downloads.requests.size)
        val offline = YouTubeCoverService { throw IOException("not connected") }.fetch("lmaZWix9h6M")
        assertNull(offline)
    }

    @Test fun invalidIdentifiersAreNeverRequested() = runBlocking {
        val downloads = Downloads(firstStatus = 200)
        assertNull(YouTubeCoverService(downloads.download(png)).fetch("../etc"))
        assertTrue(downloads.requests.isEmpty())
    }
}
