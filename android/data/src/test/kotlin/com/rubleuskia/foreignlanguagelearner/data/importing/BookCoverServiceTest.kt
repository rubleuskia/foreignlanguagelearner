package com.rubleuskia.foreignlanguagelearner.data.importing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.rubleuskia.foreignlanguagelearner.data.library.BookImportException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** Native graphics: real PNG decoding and JPEG encoding, as on a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BookCoverServiceTest {
    private fun png(width: Int, height: Int): ByteArray {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.rgb(255, 165, 0))
        return ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test fun largeImagesAreFittedInto1200PixelsAsJpeg() {
        val jpeg = BookCoverService.jpeg(png(2400, 1600))
        assertEquals(0xFF.toByte(), jpeg[0])
        assertEquals(0xD8.toByte(), jpeg[1])
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        assertEquals(1200, bounds.outWidth)
        assertEquals(800, bounds.outHeight)
    }

    @Test fun smallImagesKeepTheirSize() {
        val jpeg = BookCoverService.jpeg(png(300, 450))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        assertEquals(300, bounds.outWidth)
        assertEquals(450, bounds.outHeight)
    }

    @Test fun garbageAndOversizedInputsAreRejected() {
        assertTrue(
            runCatching { BookCoverService.jpeg("not an image".toByteArray()) }.exceptionOrNull() is BookImportException,
        )
        assertTrue(runCatching { BookCoverService.jpeg(ByteArray(0)) }.exceptionOrNull() is BookImportException)
        val tooLarge = ByteArray(BookCoverService.MAXIMUM_BYTES + 1)
        assertTrue(runCatching { BookCoverService.jpeg(tooLarge) }.exceptionOrNull() is BookImportException)
    }

    @Test fun coverPathsAreRecognizedByNameAndExtension() {
        assertTrue(BookCoverService.isCoverPath("cover.jpg"))
        assertTrue(BookCoverService.isCoverPath("nested/Cover.PNG"))
        assertFalse(BookCoverService.isCoverPath("cover.txt"))
        assertFalse(BookCoverService.isCoverPath("covers.jpg"))
    }
}
